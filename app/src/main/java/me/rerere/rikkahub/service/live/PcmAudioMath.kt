package me.rerere.rikkahub.service.live

import kotlin.math.sqrt

/**
 * Pure PCM audio math helpers (16-bit signed little-endian PCM).
 * Kept free of Android framework dependencies for fast JVM unit testing.
 */
object PcmAudioMath {
    private const val PCM_16_FULL_SCALE = 32768.0

    /**
     * Computes the normalized Root Mean Square (RMS) amplitude in [0f, 1f]
     * from a 16-bit signed little-endian PCM byte buffer.
     *
     * Safely ignores any trailing odd byte if [length] is odd, and returns `0f`
     * when the buffer contains fewer than 2 bytes.
     */
    fun calculateNormalizedRmsPcm16Le(
        pcm: ByteArray,
        length: Int = pcm.size,
    ): Float {
        val effectiveLength = minOf(length, pcm.size)
        if (effectiveLength < 2) return 0f

        val sampleCount = effectiveLength / 2
        var sumSquares = 0.0
        var byteIndex = 0
        repeat(sampleCount) {
            val low = pcm[byteIndex].toInt() and 0xFF
            val high = pcm[byteIndex + 1].toInt()
            val sample = (high shl 8) or low
            val normalized = sample.toDouble() / PCM_16_FULL_SCALE
            sumSquares += normalized * normalized
            byteIndex += 2
        }

        val rms = sqrt(sumSquares / sampleCount).toFloat()
        return if (rms.isFinite()) rms.coerceIn(0f, 1f) else 0f
    }

    /**
     * Applies asymmetric attack/release exponential smoothing to a normalized audio level in [0f, 1f].
     */
    fun smoothLevel(
        previous: Float,
        target: Float,
        attack: Float = 0.6f,
        release: Float = 0.25f,
    ): Float {
        val safePrevious = if (previous.isFinite()) previous.coerceIn(0f, 1f) else 0f
        val safeTarget = if (target.isFinite()) target.coerceIn(0f, 1f) else 0f
        val factor = if (safeTarget >= safePrevious) {
            attack.coerceIn(0f, 1f)
        } else {
            release.coerceIn(0f, 1f)
        }
        return (safePrevious + (safeTarget - safePrevious) * factor).coerceIn(0f, 1f)
    }
}
