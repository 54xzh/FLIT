package me.rerere.rikkahub.data.repository

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelCapabilitySource
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.withDetectedDecisionType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.openai.OpenRouterModelCapabilityProvider
import me.rerere.ai.registry.ModelsDevCapabilityParser
import me.rerere.ai.registry.RemoteModelCapability
import me.rerere.ai.registry.RemoteModelCapabilityCache
import me.rerere.ai.registry.RemoteModelNameResolver
import me.rerere.ai.registry.RemoteModelCapabilityResolver
import me.rerere.ai.provider.withAutomaticCapabilities
import me.rerere.common.http.await
import me.rerere.rikkahub.data.datastore.ModelCapabilityStore
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.time.Clock

private const val TAG = "ModelCapabilityRepo"
private const val OPENROUTER_PROVIDER_ID = "openrouter"
private const val MODELS_DEV_API_URL = "https://models.dev/api.json"
private const val REFRESH_INTERVAL_MILLIS = 24L * 60L * 60L * 1000L

internal fun Model.explicitDisplayNameOrNull(): String? =
    displayName.trim().takeIf { it.isNotEmpty() && it != modelId.trim() }

internal fun Model.withFetchedMetadata(fetched: Model): Model {
    if (modelId != fetched.modelId) return this
    fun String?.fillMissing(value: String?) =
        if (isNullOrBlank() && !value.isNullOrBlank()) value else this

    val syncCapabilities = capabilitySource == ModelCapabilitySource.AUTO &&
        (gatewayCapabilities != null || fetched.gatewayCapabilities != null)
    val updated = when {
        !syncCapabilities -> this
        fetched.capabilitySource == ModelCapabilitySource.AUTO -> copy(
            gatewayCapabilities = fetched.gatewayCapabilities,
            inputModalities = fetched.inputModalities,
            outputModalities = fetched.outputModalities,
            abilities = fetched.abilities,
        )
        else -> copy(gatewayCapabilities = null).withAutomaticCapabilities()
    }
    return updated.copy(
        ownedBy = fetched.ownedBy,
        channelLabel = fetched.channelLabel,
        displayName = if (explicitDisplayNameOrNull() != null) displayName
            else fetched.explicitDisplayNameOrNull() ?: displayName,
        iconUrl = iconUrl.fillMissing(fetched.iconUrl),
        providerSlug = providerSlug.fillMissing(fetched.providerSlug),
    )
}

class ModelCapabilityRepository(
    private val client: OkHttpClient,
    private val store: ModelCapabilityStore,
    private val json: Json = JsonInstant,
) {
    private val refreshMutex = Mutex()

    suspend fun refreshOpenRouterIfStale(force: Boolean = false): Result<RemoteModelCapabilityCache> =
        refreshMutex.withLock {
            val current = store.getOpenRouterCache()
            if (!force && current != null && !current.isStale()) {
                return@withLock Result.success(current)
            }

            runCatching {
                fetchOpenRouterCache()
            }.onSuccess { cache ->
                store.saveOpenRouterCache(cache)
            }.onFailure {
                Log.w(TAG, "Failed to refresh OpenRouter capabilities", it)
            }.recoverCatching {
                if (force) {
                    throw it
                }
                current ?: throw it
            }
        }

    suspend fun getOpenRouterCache(): RemoteModelCapabilityCache? = store.getOpenRouterCache()

    suspend fun getOpenRouterResolver(): RemoteModelCapabilityResolver? =
        getOpenRouterCache()?.resolver()

    suspend fun getOpenRouterNameResolver(): RemoteModelNameResolver? =
        getOpenRouterCache()?.nameResolver()

    suspend fun resolveOpenRouterCapability(modelId: String): RemoteModelCapability? =
        getOpenRouterResolver()?.resolve(modelId)?.capabilityOrNull

    suspend fun resolveOpenRouterDisplayName(modelId: String): String? =
        getOpenRouterNameResolver()?.resolveDisplayName(modelId)

    suspend fun resolveDisplayNameForProvider(modelId: String, provider: ProviderSetting): String? {
        return if (provider.canUseRemoteModelCapabilityDefaults()) {
            resolveOpenRouterDisplayName(modelId)
        } else {
            null
        }
    }

    suspend fun applyOpenRouterCapability(model: Model): Model =
        model.withAutomaticCapabilities(resolveOpenRouterCapability(model.modelId))

    suspend fun applyCapabilitiesForProvider(model: Model, provider: ProviderSetting): Model {
        return if (provider.canUseRemoteModelCapabilityDefaults()) {
            applyOpenRouterCapability(model)
        } else {
            model.withRegistryCapabilities()
        }
    }

    suspend fun applyNewModelDefaultsForProvider(model: Model, provider: ProviderSetting): Model {
        val withCapabilities = applyCapabilitiesForProvider(model.withDetectedDecisionType(), provider)
        if (!provider.canUseRemoteModelCapabilityDefaults()) {
            return withCapabilities
        }
        val displayName = withCapabilities.explicitDisplayNameOrNull()
            ?: resolveDisplayNameForProvider(withCapabilities.modelId, provider)
            ?: withCapabilities.modelId
        return withCapabilities.copy(displayName = displayName)
    }

    suspend fun applyOpenRouterCapabilitiesToProvider(provider: ProviderSetting): ProviderSetting {
        if (!provider.canUseRemoteModelCapabilityDefaults()) return provider

        val resolver = getOpenRouterResolver() ?: return provider
        val updatedModels = provider.models.map { model ->
            if (model.capabilitySource != ModelCapabilitySource.AUTO) {
                model
            } else {
                resolver.resolve(model.modelId).capabilityOrNull
                    ?.let { model.withAutomaticCapabilities(it) }
                    ?: model
            }
        }

        return provider.copyProvider(models = updatedModels)
    }

    private suspend fun fetchOpenRouterCache(): RemoteModelCapabilityCache = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(MODELS_DEV_API_URL)
            .get()
            .build()
        val response = client.newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to fetch models.dev: ${response.code}")
        }

        val body = response.body?.string().orEmpty()
        val root = json.parseToJsonElement(body)
        val capabilities = ModelsDevCapabilityParser.parseOpenRouterCapabilities(root)
        if (capabilities.isEmpty()) {
            error("models.dev OpenRouter capabilities are empty")
        }

        RemoteModelCapabilityCache(
            providerId = OPENROUTER_PROVIDER_ID,
            sourceUrl = MODELS_DEV_API_URL,
            updatedAtMillis = Clock.System.now().toEpochMilliseconds(),
            sourceModelCount = capabilities.size,
            capabilities = capabilities,
        )
    }

    private fun RemoteModelCapabilityCache.isStale(): Boolean {
        val age = Clock.System.now().toEpochMilliseconds() - updatedAtMillis
        return age >= REFRESH_INTERVAL_MILLIS
    }
}

class CachedOpenRouterModelCapabilityProvider(
    private val repository: ModelCapabilityRepository,
) : OpenRouterModelCapabilityProvider {
    override suspend fun resolve(modelId: String): RemoteModelCapability? {
        return repository.resolveOpenRouterCapability(modelId)
    }
}

fun ProviderSetting.canUseRemoteModelCapabilityDefaults(): Boolean {
    return this is ProviderSetting.OpenAI
}

fun Model.withRegistryCapabilities(): Model = withAutomaticCapabilities()

fun Model.markCapabilitiesManual(): Model {
    return copy(capabilitySource = ModelCapabilitySource.MANUAL, gatewayCapabilities = null)
}

fun Model.withSafeChatDefaults(): Model {
    return when (type) {
        ModelType.CHAT, ModelType.IMAGE, ModelType.DECISION -> copy(
            inputModalities = inputModalities.ifEmpty { listOf(Modality.TEXT) },
            outputModalities = outputModalities.ifEmpty { listOf(Modality.TEXT) },
        )

        ModelType.LIVE -> copy(
            inputModalities = inputModalities.ifEmpty { listOf(Modality.AUDIO) },
            outputModalities = outputModalities.ifEmpty { listOf(Modality.AUDIO) },
        )

        ModelType.EMBEDDING -> this
    }
}
