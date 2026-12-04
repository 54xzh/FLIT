package me.rerere.rikkahub.service.live

import kotlinx.coroutines.flow.Flow
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.providers.google.live.GeminiLiveProtocolCodec
import me.rerere.ai.provider.providers.google.live.GeminiLiveToolCall
import me.rerere.ai.provider.providers.google.live.GeminiLiveToolResponse

/**
 * Encoded JPEG video frame ready for real-time streaming to Gemini Live (typically <= 1 FPS).
 */
data class LiveVideoFrame(
    val jpegBytes: ByteArray,
    val mimeType: String = GeminiLiveProtocolCodec.DEFAULT_VIDEO_MIME_TYPE,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiveVideoFrame) return false
        return mimeType == other.mimeType && jpegBytes.contentEquals(other.jpegBytes)
    }

    override fun hashCode(): Int {
        var result = jpegBytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        return result
    }
}

/**
 * Reserved Phase-2 extension hook for camera or screen-capture video streaming (<= 1 FPS JPEG).
 *
 * Implementations emit encoded [LiveVideoFrame] instances that [LiveSessionCoordinator]
 * forwards to `GeminiLiveSession.sendVideoFrame(...)` while the session is active.
 */
interface LiveVideoFrameSource {
    val frames: Flow<LiveVideoFrame>

    suspend fun start() {}

    suspend fun stop() {}
}

/**
 * Reserved Phase-2 extension hook for MCP / LocalTools / Search execution during a Live call.
 *
 * Implementations declare tool schemas for session setup and execute incoming
 * [me.rerere.ai.provider.providers.google.live.GeminiLiveEvent.ToolCallRequested] batches,
 * returning [GeminiLiveToolResponse] items to forward via `GeminiLiveSession.sendToolResponses(...)`.
 */
interface LiveToolBridge {
    val tools: List<Tool>
        get() = emptyList()

    val builtInTools: Set<BuiltInTools>
        get() = emptySet()

    suspend fun executeToolCalls(
        calls: List<GeminiLiveToolCall>,
    ): List<GeminiLiveToolResponse>

    fun onToolCallsCancelled(ids: List<String>) {}
}
