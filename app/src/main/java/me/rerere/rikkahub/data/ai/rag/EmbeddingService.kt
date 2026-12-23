package me.rerere.rikkahub.data.ai.rag

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.AIRequestLogManager
import me.rerere.rikkahub.data.ai.AIRequestSource
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getEmbeddingRetrievalTimeoutMillis

enum class EmbeddingTimeoutPolicy {
    DEFAULT,
    RETRIEVAL,
}

data class EmbeddingResult(
    val embeddings: List<List<Float>>,
    val modelId: String
)

open class EmbeddingService private constructor(
    private val providerManager: ProviderManager?,
    private val settingsStore: SettingsStore?,
    private val requestLogManager: AIRequestLogManager?,
    private val appScope: AppScope,
    @Suppress("UNUSED_PARAMETER") marker: Unit,
) {
    constructor(
        providerManager: ProviderManager,
        settingsStore: SettingsStore,
        requestLogManager: AIRequestLogManager,
        appScope: AppScope,
    ) : this(
        providerManager = providerManager,
        settingsStore = settingsStore,
        requestLogManager = requestLogManager,
        appScope = appScope,
        marker = Unit,
    )

    internal constructor(appScope: AppScope) : this(
        providerManager = null,
        settingsStore = null,
        requestLogManager = null,
        appScope = appScope,
        marker = Unit,
    )

    open fun getRetrievalTimeoutMillis(): Long {
        return checkNotNull(settingsStore).settingsFlow.value.getEmbeddingRetrievalTimeoutMillis()
    }

    /**
     * Get the current embedding model ID for an assistant (or global if not set)
     */
    open fun getEmbeddingModelId(assistantId: String? = null): String {
        val settings = checkNotNull(settingsStore).settingsFlow.value
        val modelId = if (assistantId != null) {
            val assistant = settings.assistants.find { it.id.toString() == assistantId }
            assistant?.embeddingModelId ?: settings.embeddingModelId
        } else {
            settings.embeddingModelId
        }
        return modelId.toString()
    }

    open suspend fun embed(
        text: String,
        assistantId: String? = null,
        source: AIRequestSource = AIRequestSource.OTHER,
        timeoutPolicy: EmbeddingTimeoutPolicy = EmbeddingTimeoutPolicy.DEFAULT,
    ): List<Float> {
        return embedBatch(listOf(text), assistantId, source, timeoutPolicy).embeddings.first()
    }

    open suspend fun embedWithModelId(
        text: String,
        assistantId: String? = null,
        source: AIRequestSource = AIRequestSource.OTHER,
        timeoutPolicy: EmbeddingTimeoutPolicy = EmbeddingTimeoutPolicy.DEFAULT,
    ): EmbeddingResult {
        val result = embedBatch(listOf(text), assistantId, source, timeoutPolicy)
        return EmbeddingResult(result.embeddings, result.modelId)
    }

    open suspend fun embedBatch(
        texts: List<String>,
        assistantId: String? = null,
        source: AIRequestSource = AIRequestSource.OTHER,
        timeoutPolicy: EmbeddingTimeoutPolicy = EmbeddingTimeoutPolicy.DEFAULT,
    ): EmbeddingResult {
        val settings = checkNotNull(settingsStore).settingsFlow.value
        
        // Use assistant embedding model if available, otherwise use global
        val modelId = if (assistantId != null) {
            val assistant = settings.assistants.find { it.id.toString() == assistantId }
            assistant?.embeddingModelId ?: settings.embeddingModelId
        } else {
            settings.embeddingModelId
        }
        
        val model = settings.findModelById(modelId) ?: error("Embedding model not found: $modelId")
        
        // Check if provider supports embeddings
        val providerSetting = model.findProvider(settings.providers) ?: error("Provider not found for embedding model")
        val provider = checkNotNull(providerManager).getProviderByType(providerSetting)
        val callTimeoutMillis = when (timeoutPolicy) {
            EmbeddingTimeoutPolicy.DEFAULT -> null
            EmbeddingTimeoutPolicy.RETRIEVAL -> settings.getEmbeddingRetrievalTimeoutMillis()
        }
        val requestBodyJson = provider.buildEmbeddingRequestBodyForLog(
            providerSetting = providerSetting,
            input = texts,
            model = model,
        )
        
        val startAt = System.currentTimeMillis()
        var failure: Throwable? = null
        var embeddingResult: List<List<Float>> = emptyList()
        try {
            // Check if provider supports embeddings (OpenAI does, others may not)
            embeddingResult = provider.createEmbedding(providerSetting, texts, model, callTimeoutMillis)
            if (embeddingResult.isEmpty() && texts.isNotEmpty()) {
                error("Provider ${providerSetting::class.simpleName} does not support embeddings or returned empty result")
            }
            return EmbeddingResult(embeddingResult, modelId.toString())
        } catch (t: Throwable) {
            failure = t
            throw t
        } finally {
            val logInputs = texts.toList()
            suspend fun writeLog() {
                checkNotNull(requestLogManager).logEmbedding(
                    source = source,
                    providerSetting = providerSetting,
                    model = model,
                    inputs = logInputs,
                    requestBodyJson = requestBodyJson,
                    embeddingCount = embeddingResult.size.takeIf { it > 0 },
                    dimensions = embeddingResult.firstOrNull()?.size,
                    durationMs = System.currentTimeMillis() - startAt,
                    error = failure,
                )
            }
            if (currentCoroutineContext().isActive) {
                try {
                    writeLog()
                } catch (error: CancellationException) {
                    appScope.launch(Dispatchers.IO) { writeLog() }
                    throw error
                }
            } else {
                appScope.launch(Dispatchers.IO) { writeLog() }
            }
        }
    }
}
