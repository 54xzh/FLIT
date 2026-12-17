package me.rerere.rikkahub.service.live

import me.rerere.rikkahub.data.model.MessageNode
import kotlin.uuid.Uuid

/**
 * Lifecycle status of an interactive Gemini Live voice session.
 */
enum class LiveCallStatus {
    Idle,
    Connecting,
    Active,
    Reconnecting,
    Ending,
    Error,
}

/**
 * Immutable, Compose-friendly UI snapshot for an active or idle Live voice call.
 */
data class LiveSessionState(
    val status: LiveCallStatus = LiveCallStatus.Idle,
    val conversationId: Uuid? = null,
    val assistantId: Uuid? = null,
    val modelId: Uuid? = null,
    val isMuted: Boolean = false,
    val isSpeakerphoneOn: Boolean = false,
    val audioRoute: LiveAudioRoute = LiveAudioRoute.EARPIECE,
    val inputLevel: Float = 0f,
    val outputLevel: Float = 0f,
    val liveUserTranscript: String = "",
    val liveAssistantTranscript: String = "",
    val transcriptDrafts: List<MessageNode> = emptyList(),
    val savingTranscripts: List<MessageNode> = emptyList(),
    val errorMessage: String? = null,
    val connectedAtMillis: Long? = null,
    val canResume: Boolean = false,
) {
    val isSessionRunning: Boolean
        get() = status == LiveCallStatus.Connecting ||
            status == LiveCallStatus.Active ||
            status == LiveCallStatus.Reconnecting
}
