package me.rerere.rikkahub.service.live

import kotlinx.coroutines.flow.StateFlow

/**
 * Active audio output route during a live voice call.
 */
enum class LiveAudioRoute {
    EARPIECE,
    SPEAKER,
    BLUETOOTH,
    WIRED_HEADSET,
    UNKNOWN,
}

/**
 * Immutable snapshot of the live full-duplex audio engine state.
 */
data class LiveAudioEngineState(
    val isRunning: Boolean = false,
    val isMuted: Boolean = false,
    val isSpeakerphoneOn: Boolean = false,
    val inputLevel: Float = 0f,
    val outputLevel: Float = 0f,
    val audioRoute: LiveAudioRoute = LiveAudioRoute.EARPIECE,
    val hasAudioFocus: Boolean = false,
    val echoCancelerActive: Boolean = false,
    val noiseSuppressorActive: Boolean = false,
)

/**
 * Thrown when starting audio capture without [android.Manifest.permission.RECORD_AUDIO].
 * Extends [SecurityException] so callers can catch either the typed error or standard SecurityException.
 */
class LiveAudioPermissionException(
    message: String = "RECORD_AUDIO permission is required to start live voice audio",
) : SecurityException(message)

/**
 * Thrown when Android audio hardware ([android.media.AudioRecord] / [android.media.AudioTrack])
 * fails to initialize.
 */
class LiveAudioInitializationException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

/**
 * Full-duplex real-time PCM audio engine for Gemini Live voice sessions.
 *
 * - Captures 16 kHz mono 16-bit LE PCM frames with hardware AEC/NS when available.
 * - Streams 24 kHz mono 16-bit LE PCM playback with instant barge-in [flushPlayback].
 */
interface LiveAudioEngine {
    val config: LiveAudioConfig
    val state: StateFlow<LiveAudioEngineState>

    /**
     * Initializes audio focus, hardware capture/playback, and starts background I/O loops.
     * Returns once the engine is actively running.
     *
     * @throws LiveAudioPermissionException if `RECORD_AUDIO` permission is not granted.
     * @throws LiveAudioInitializationException if audio hardware fails to initialize.
     */
    suspend fun start(onAudioCaptured: suspend (ByteArray) -> Unit)

    /**
     * Suspends if necessary to enqueue a 24 kHz mono 16-bit LE PCM chunk for playback.
     * Returns `false` if the engine is stopped, the chunk is empty, or an interruption superseded it.
     */
    suspend fun enqueuePlaybackPcm(pcm24k: ByteArray): Boolean

    /**
     * Non-blocking enqueue variant for callbacks that cannot suspend.
     */
    fun tryEnqueuePlaybackPcm(pcm24k: ByteArray): Boolean

    /**
     * Instant barge-in / interruption: drops all pending playback chunks,
     * immediately pauses/flushes/restarts output playback, and resets `outputLevel` to `0f`.
     */
    fun flushPlayback()

    /**
     * Mutes or unmutes outbound microphone audio.
     */
    fun setMuted(muted: Boolean)

    /**
     * Switches output routing between speakerphone and earpiece/headset using API 31+ communication devices.
     */
    fun setSpeakerphone(enabled: Boolean)

    /**
     * Stops capture and playback loops, releases audio hardware, and restores system audio mode.
     * Safe to call multiple times from any thread.
     */
    fun stop()

    /**
     * Idempotent alias for [stop] for permanent resource teardown.
     */
    fun release()
}
