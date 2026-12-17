package me.rerere.ai.provider.providers.google.live

import kotlinx.serialization.json.JsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.CustomHeader

/** Live 1 also supports BidiGenerateContent, but both models use Live Interactions here. */
internal enum class LiveInteractionModel(val id: String) {
    LIVE_1("gemini-live-1"),
    DUPLEX_1("gemini-live-duplex-1");

    companion object {
        fun resolve(modelId: String): LiveInteractionModel? {
            val name = modelId.trim().substringAfterLast('/')
            return entries.firstOrNull { it.id.equals(name, ignoreCase = true) }
        }
    }
}

data class GeminiLiveConfig(
    val modelId: String,
    val systemInstruction: String? = null,
    val responseModalities: List<String> = listOf("AUDIO"),
    val voiceName: String? = null,
    val thinkingLevel: ReasoningLevel? = null,
    val includeThoughts: Boolean = false,
    val enableInputTranscription: Boolean = true,
    val enableOutputTranscription: Boolean = true,
    val enableContextWindowCompression: Boolean = true,
    val enableSessionResumption: Boolean = true,
    val resumptionHandle: String? = null,
    val tools: List<Tool> = emptyList(),
    val builtInTools: Set<BuiltInTools> = emptySet(),
    val customHeaders: List<CustomHeader> = emptyList(),
    val temperature: Float? = null,
)

enum class GeminiLiveErrorCode {
    INVALID_ENDPOINT,
    MISSING_API_KEY,
    MISSING_PROJECT_ID,
    INVALID_LOCATION,
    MISSING_CREDENTIALS,
    UNSUPPORTED_PLATFORM_MODE,
    LIVE_INTERACTIONS_PROVIDER_REQUIRED,
    AUTH_FAILED,
    HANDSHAKE_TIMEOUT,
    CONNECTION_FAILED,
    PROTOCOL_ERROR,
    RECONNECT_EXHAUSTED,
    SESSION_CLOSED,
}

class GeminiLiveException(
    val code: GeminiLiveErrorCode,
    override val message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause)

data class GeminiLiveEndpoint(
    val url: String,
    val headers: Map<String, String>,
    val modelResourceName: String,
)

sealed class GeminiLiveConnectionState {
    data object Idle : GeminiLiveConnectionState()
    data object Connecting : GeminiLiveConnectionState()
    data object SetupPending : GeminiLiveConnectionState()
    data object Ready : GeminiLiveConnectionState()
    data class Reconnecting(
        val attempt: Int,
        val reason: String? = null,
    ) : GeminiLiveConnectionState()

    data class Closed(
        val code: Int? = null,
        val reason: String? = null,
    ) : GeminiLiveConnectionState()

    data class Error(
        val error: Throwable,
        val code: GeminiLiveErrorCode? = (error as? GeminiLiveException)?.code,
    ) : GeminiLiveConnectionState()
}

data class GeminiLiveToolCall(
    val id: String,
    val name: String,
    val args: JsonObject,
)

data class GeminiLiveToolResponse(
    val id: String,
    val name: String,
    val response: JsonObject,
)

sealed class GeminiLiveEvent {
    data object SetupComplete : GeminiLiveEvent()
    data object SessionReplaced : GeminiLiveEvent()

    data class AudioChunk(
        val pcmData: ByteArray,
        val mimeType: String,
    ) : GeminiLiveEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioChunk) return false
            return mimeType == other.mimeType && pcmData.contentEquals(other.pcmData)
        }

        override fun hashCode(): Int = 31 * pcmData.contentHashCode() + mimeType.hashCode()
    }

    data class TextDelta(
        val text: String,
        val isThought: Boolean = false,
    ) : GeminiLiveEvent()

    data class InputTranscription(
        val text: String,
        val finished: Boolean = false,
    ) : GeminiLiveEvent()

    data class OutputTranscription(
        val text: String,
        val finished: Boolean = false,
    ) : GeminiLiveEvent()

    // Live Interactions can interleave multiple transcript IDs. Only start has a required source.
    data class Transcript(
        val id: String,
        val role: MessageRole?,
        val text: String,
        val finished: Boolean,
        val interim: Boolean = false,
    ) : GeminiLiveEvent()

    data object Completed : GeminiLiveEvent()

    data object Interrupted : GeminiLiveEvent()

    data object TurnComplete : GeminiLiveEvent()

    data object GenerationComplete : GeminiLiveEvent()

    data class SessionResumptionUpdate(
        val newHandle: String?,
        val resumable: Boolean,
    ) : GeminiLiveEvent()

    data class GoAway(
        val timeLeft: String?,
    ) : GeminiLiveEvent()

    data class ToolCallRequested(
        val calls: List<GeminiLiveToolCall>,
    ) : GeminiLiveEvent()

    data class ToolCallCancelled(
        val ids: List<String>,
    ) : GeminiLiveEvent()

    data class UsageMetadata(
        val usage: TokenUsage,
    ) : GeminiLiveEvent()

    data class Error(
        val error: Throwable,
    ) : GeminiLiveEvent()
}
