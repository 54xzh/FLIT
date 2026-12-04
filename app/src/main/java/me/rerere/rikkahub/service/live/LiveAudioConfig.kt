package me.rerere.rikkahub.service.live

/**
 * Audio format and buffering configuration for Gemini Live API full-duplex voice calls.
 *
 * Defaults match the Gemini Live API contract:
 * - Capture input: 16 kHz, mono, 16-bit signed PCM little-endian, 40 ms chunks (1280 bytes).
 * - Playback output: 24 kHz, mono, 16-bit signed PCM little-endian.
 */
data class LiveAudioConfig(
    val inputSampleRateHz: Int = DEFAULT_INPUT_SAMPLE_RATE_HZ,
    val inputChannelCount: Int = DEFAULT_CHANNEL_COUNT,
    val inputBytesPerSample: Int = DEFAULT_BYTES_PER_SAMPLE,
    val inputFrameDurationMs: Int = DEFAULT_INPUT_FRAME_DURATION_MS,
    val outputSampleRateHz: Int = DEFAULT_OUTPUT_SAMPLE_RATE_HZ,
    val outputChannelCount: Int = DEFAULT_CHANNEL_COUNT,
    val outputBytesPerSample: Int = DEFAULT_BYTES_PER_SAMPLE,
    val playbackQueueCapacity: Int = DEFAULT_PLAYBACK_QUEUE_CAPACITY,
    val enableAcousticEchoCanceler: Boolean = true,
    val enableNoiseSuppressor: Boolean = true,
    val emitSilenceWhenMuted: Boolean = false,
) {
    init {
        require(inputSampleRateHz > 0) { "inputSampleRateHz must be positive" }
        require(inputChannelCount == 1) { "Only mono input is supported (channelCount=1)" }
        require(inputBytesPerSample == 2) { "Only 16-bit PCM input is supported (bytesPerSample=2)" }
        require(inputFrameDurationMs > 0) { "inputFrameDurationMs must be positive" }
        require(outputSampleRateHz > 0) { "outputSampleRateHz must be positive" }
        require(outputChannelCount == 1) { "Only mono output is supported (channelCount=1)" }
        require(outputBytesPerSample == 2) { "Only 16-bit PCM output is supported (bytesPerSample=2)" }
        require(playbackQueueCapacity > 0) { "playbackQueueCapacity must be positive" }
    }

    /** Number of bytes per captured PCM frame (1280 bytes for 40 ms @ 16 kHz mono 16-bit). */
    val inputChunkSizeBytes: Int
        get() = ((inputSampleRateHz.toLong() * inputFrameDurationMs) / 1000L).toInt()
            .coerceAtLeast(1) * inputChannelCount * inputBytesPerSample

    /** PCM MIME type string expected by Gemini Live realtime audio input. */
    val inputMimeType: String
        get() = "audio/pcm;rate=$inputSampleRateHz"

    /** PCM MIME type string produced by Gemini Live audio output. */
    val outputMimeType: String
        get() = "audio/pcm;rate=$outputSampleRateHz"

    companion object {
        const val DEFAULT_INPUT_SAMPLE_RATE_HZ = 16_000
        const val DEFAULT_OUTPUT_SAMPLE_RATE_HZ = 24_000
        const val DEFAULT_CHANNEL_COUNT = 1
        const val DEFAULT_BYTES_PER_SAMPLE = 2
        const val DEFAULT_INPUT_FRAME_DURATION_MS = 40
        const val DEFAULT_INPUT_CHUNK_SIZE_BYTES = 1_280
        const val DEFAULT_PLAYBACK_QUEUE_CAPACITY = 96

        val Default = LiveAudioConfig()
    }
}
