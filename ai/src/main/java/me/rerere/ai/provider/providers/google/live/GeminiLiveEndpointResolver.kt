package me.rerere.ai.provider.providers.google.live

import kotlinx.coroutines.CancellationException
import me.rerere.ai.provider.AgentPlatformMode
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.GooglePlatform
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.util.KeyRoulette
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.apache.commons.text.StringEscapeUtils

/**
 * Resolves WebSocket URL, authentication headers, and model resource name for
 * Gemini Live API across Gemini Developer API and Agent Platform (Vertex AI).
 */
object GeminiLiveEndpointResolver {
    const val GEMINI_INTERACTIONS_PATH = "/v1beta/interactions/live"
    const val GEMINI_BIDI_PATH =
        "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val AGENT_PLATFORM_BIDI_PATH =
        "/ws/google.cloud.aiplatform.v1beta1.LlmBidiService/BidiGenerateContent"

    private val VERSION_PATH_SEGMENTS = setOf("v1", "v1beta", "v1beta1", "v1alpha")

    suspend fun resolve(
        providerSetting: ProviderSetting.Google,
        modelId: String,
        customHeaders: List<CustomHeader> = emptyList(),
        keyRoulette: KeyRoulette = KeyRoulette.default(),
        fetchAccessToken: suspend (serviceAccountEmail: String, privateKeyPem: String) -> String = { _, _ ->
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.AUTH_FAILED,
                message = "No OAuth2 access token provider configured for Agent Platform",
            )
        },
    ): GeminiLiveEndpoint {
        val trimmedModelId = modelId.trim()
        if (trimmedModelId.isBlank()) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.INVALID_ENDPOINT,
                message = "Gemini Live modelId must not be blank",
            )
        }

        val headers = linkedMapOf<String, String>()
        customHeaders
            .filter { it.name.isNotBlank() }
            .forEach { header ->
                headers[header.name.trim()] = header.value
            }

        return when (providerSetting.platform) {
            GooglePlatform.GEMINI -> resolveGeminiDeveloperEndpoint(
                providerSetting = providerSetting,
                modelId = trimmedModelId,
                headers = headers,
                keyRoulette = keyRoulette,
            )

            GooglePlatform.AGENT_PLATFORM -> resolveAgentPlatformEndpoint(
                providerSetting = providerSetting,
                modelId = trimmedModelId,
                headers = headers,
                fetchAccessToken = fetchAccessToken,
            )
        }
    }

    private fun resolveGeminiDeveloperEndpoint(
        providerSetting: ProviderSetting.Google,
        modelId: String,
        headers: Map<String, String>,
        keyRoulette: KeyRoulette,
    ): GeminiLiveEndpoint {
        val apiKey = keyRoulette.next(providerSetting).trim()
        if (apiKey.isBlank()) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.MISSING_API_KEY,
                message = "Gemini API key is required for Gemini Live",
            )
        }

        val rawBaseUrl = providerSetting.baseUrl.trim()
        if (rawBaseUrl.isBlank()) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.INVALID_ENDPOINT,
                message = "Gemini baseUrl must not be blank",
            )
        }

        val lowerBase = rawBaseUrl.lowercase()
        val (wsScheme, httpNormalizedBase) = when {
            lowerBase.startsWith("https://") -> "wss" to rawBaseUrl
            lowerBase.startsWith("http://") -> "ws" to rawBaseUrl
            lowerBase.startsWith("wss://") -> "wss" to ("https://" + rawBaseUrl.substring(6))
            lowerBase.startsWith("ws://") -> "ws" to ("http://" + rawBaseUrl.substring(5))
            else -> throw GeminiLiveException(
                code = GeminiLiveErrorCode.INVALID_ENDPOINT,
                message = "Unsupported Gemini baseUrl scheme: $rawBaseUrl",
            )
        }

        val parsedHttpUrl = httpNormalizedBase.toHttpUrlOrNull()
            ?: throw GeminiLiveException(
                code = GeminiLiveErrorCode.INVALID_ENDPOINT,
                message = "Invalid Gemini baseUrl: $rawBaseUrl",
            )

        val rawSegments = parsedHttpUrl.pathSegments.filter { it.isNotBlank() }
        val urlBuilder = parsedHttpUrl.newBuilder()
            .encodedPath("/")
            .query(null)
            .fragment(null)

        val alreadyTargetsBidi = rawSegments.lastOrNull()?.equals(
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent",
            ignoreCase = true,
        ) == true || rawSegments.lastOrNull()?.endsWith("BidiGenerateContent") == true

        val interactionModel = LiveInteractionModel.resolve(modelId)
        val targetsInteractions = rawSegments.takeLast(2) == listOf("interactions", "live")
        val prefix = when {
            targetsInteractions -> rawSegments.dropLast(2)
            alreadyTargetsBidi -> rawSegments.dropLast(1).dropLastWhile { it == "ws" }
            else -> rawSegments
        }.let { if (it.lastOrNull()?.lowercase() in VERSION_PATH_SEGMENTS) it.dropLast(1) else it }

        if (interactionModel == null && alreadyTargetsBidi) {
            rawSegments.forEach(urlBuilder::addPathSegment)
        } else {
            prefix.forEach(urlBuilder::addPathSegment)
            val path = if (interactionModel != null) GEMINI_INTERACTIONS_PATH else GEMINI_BIDI_PATH
            urlBuilder.addPathSegments(path.trimStart('/'))
        }

        val authHeaders = if (interactionModel != null) {
            headers.filterKeys { !it.equals("x-goog-api-key", ignoreCase = true) } + ("x-goog-api-key" to apiKey)
        } else {
            urlBuilder.addQueryParameter("key", apiKey)
            headers
        }
        val finalHttpUrl = urlBuilder.build().toString()

        val wsUrl = when {
            finalHttpUrl.startsWith("https://") -> "$wsScheme://${finalHttpUrl.removePrefix("https://")}"
            finalHttpUrl.startsWith("http://") -> "$wsScheme://${finalHttpUrl.removePrefix("http://")}"
            else -> finalHttpUrl
        }

        val modelResourceName = interactionModel?.id ?: "models/${modelId.removePrefix("models/")}"

        return GeminiLiveEndpoint(
            url = wsUrl,
            headers = authHeaders,
            modelResourceName = modelResourceName,
        )
    }

    private suspend fun resolveAgentPlatformEndpoint(
        providerSetting: ProviderSetting.Google,
        modelId: String,
        headers: LinkedHashMap<String, String>,
        fetchAccessToken: suspend (serviceAccountEmail: String, privateKeyPem: String) -> String,
    ): GeminiLiveEndpoint {
        if (LiveInteractionModel.resolve(modelId) != null) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.LIVE_INTERACTIONS_PROVIDER_REQUIRED,
                message = "Live Interactions requires the Gemini Developer API provider.",
            )
        }
        if (providerSetting.agentPlatformMode == AgentPlatformMode.EXPRESS) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.UNSUPPORTED_PLATFORM_MODE,
                message = "Agent Platform Express mode does not support Gemini Live WebSocket (LlmBidiService). Switch to Standard mode with a regional location or use Gemini Developer API.",
            )
        }

        val projectId = providerSetting.projectId.trim()
        if (projectId.isBlank()) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.MISSING_PROJECT_ID,
                message = "Agent Platform projectId is required for Gemini Live",
            )
        }

        val effectiveLocation = providerSetting.liveLocation.trim()
            .ifBlank { providerSetting.location.trim() }
        if (effectiveLocation.isBlank() || effectiveLocation.equals("global", ignoreCase = true)) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.INVALID_LOCATION,
                message = "Agent Platform Gemini Live requires a regional location (for example us-central1) instead of '${effectiveLocation.ifBlank { "blank" }}'. Configure liveLocation or location.",
            )
        }

        val serviceAccountEmail = providerSetting.serviceAccountEmail.trim()
        val privateKeyPem = StringEscapeUtils.unescapeJson(providerSetting.privateKey.trim())
        if (serviceAccountEmail.isBlank() || privateKeyPem.isBlank()) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.MISSING_CREDENTIALS,
                message = "Service account email and private key are required for Agent Platform Standard mode",
            )
        }

        val accessToken = try {
            fetchAccessToken(serviceAccountEmail, privateKeyPem).trim()
        } catch (e: CancellationException) {
            throw e
        } catch (e: GeminiLiveException) {
            throw e
        } catch (e: Throwable) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.AUTH_FAILED,
                message = "Failed to obtain Agent Platform OAuth2 access token: ${e.message}",
                cause = e,
            )
        }

        if (accessToken.isBlank()) {
            throw GeminiLiveException(
                code = GeminiLiveErrorCode.AUTH_FAILED,
                message = "Obtained empty Agent Platform OAuth2 access token",
            )
        }

        headers["Authorization"] = "Bearer $accessToken"

        val url = "wss://${effectiveLocation}-aiplatform.googleapis.com$AGENT_PLATFORM_BIDI_PATH"
        val modelResourceName = if (modelId.startsWith("projects/")) {
            modelId
        } else {
            val bareModelId = modelId.removePrefix("models/")
            "projects/$projectId/locations/$effectiveLocation/publishers/google/models/$bareModelId"
        }

        return GeminiLiveEndpoint(
            url = url,
            headers = headers,
            modelResourceName = modelResourceName,
        )
    }
}
