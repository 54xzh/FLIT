package me.rerere.rikkahub.service.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class PcmAudioMathTest {

    private fun encodePcm16Le(samples: ShortArray): ByteArray {
        val bytes = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val s = samples[i].toInt()
            bytes[i * 2] = (s and 0xFF).toByte()
            bytes[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return bytes
    }

    @Test
    fun `silence and empty buffers return zero`() {
        assertEquals(0f, PcmAudioMath.calculateNormalizedRmsPcm16Le(ByteArray(0)), 0f)
        assertEquals(0f, PcmAudioMath.calculateNormalizedRmsPcm16Le(ByteArray(1280)), 0f)
        assertEquals(0f, PcmAudioMath.calculateNormalizedRmsPcm16Le(ByteArray(10), length = 0), 0f)
        assertEquals(0f, PcmAudioMath.calculateNormalizedRmsPcm16Le(ByteArray(10), length = -4), 0f)
    }

    @Test
    fun `max positive and negative amplitude stay within 0 to 1`() {
        val maxPosSamples = ShortArray(64) { Short.MAX_VALUE }
        val maxPosRms = PcmAudioMath.calculateNormalizedRmsPcm16Le(encodePcm16Le(maxPosSamples))
        assertTrue("Expected near 1.0f, got $maxPosRms", maxPosRms in 0.999f..1.0f)

        val maxNegSamples = ShortArray(64) { Short.MIN_VALUE }
        val maxNegRms = PcmAudioMath.calculateNormalizedRmsPcm16Le(encodePcm16Le(maxNegSamples))
        assertEquals(1.0f, maxNegRms, 0.0001f)
    }

    @Test
    fun `mid level sine wave matches theoretical rms within bounds`() {
        val sampleRate = 16_000
        val frequencyHz = 400.0
        val sampleCount = 640 // 40 ms -> 16 exact cycles
        val peakNormalized = 0.5
        val peakAmplitude = peakNormalized * 32768.0

        val samples = ShortArray(sampleCount) { i ->
            val angle = 2.0 * PI * frequencyHz * i / sampleRate
            (sin(angle) * peakAmplitude).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }

        val rms = PcmAudioMath.calculateNormalizedRmsPcm16Le(encodePcm16Le(samples))
        val expected = (peakNormalized / sqrt(2.0)).toFloat() // ~0.35355f

        assertTrue("RMS must be within [0, 1], got $rms", rms in 0f..1f)
        assertEquals(expected, rms, 0.002f)
    }

    @Test
    fun `odd length byte arrays are handled safely without throwing`() {
        // Single byte -> fewer than 1 full sample -> 0f
        assertEquals(0f, PcmAudioMath.calculateNormalizedRmsPcm16Le(byteArrayOf(0x7F)), 0f)

        // Two valid full-scale samples followed by a stray trailing byte
        val validTwoSamples = encodePcm16Le(shortArrayOf(16384, -16384))
        val withTrailingOddByte = validTwoSamples + byteArrayOf(0x7F)

        val expectedRms = PcmAudioMath.calculateNormalizedRmsPcm16Le(validTwoSamples)
        val oddRms = PcmAudioMath.calculateNormalizedRmsPcm16Le(withTrailingOddByte)

        assertEquals(0.5f, expectedRms, 0.0001f)
        assertEquals(expectedRms, oddRms, 0.0001f)
        assertTrue(oddRms in 0f..1f)
    }

    @Test
    fun `explicit length parameter clamps safely to buffer bounds`() {
        val samples = encodePcm16Le(shortArrayOf(0, 0, Short.MIN_VALUE, Short.MIN_VALUE))
        // Only inspect first 4 bytes (two zero samples)
        assertEquals(0f, PcmAudioMath.calculateNormalizedRmsPcm16Le(samples, length = 4), 0f)
        // Length larger than buffer size should clamp instead of throwing
        val full = PcmAudioMath.calculateNormalizedRmsPcm16Le(samples)
        val clamped = PcmAudioMath.calculateNormalizedRmsPcm16Le(samples, length = samples.size + 100)
        assertEquals(full, clamped, 0.0001f)
    }

    @Test
    fun `smoothLevel respects attack release and clamps non-finite inputs`() {
        val rising = PcmAudioMath.smoothLevel(previous = 0f, target = 1f, attack = 0.6f, release = 0.2f)
        assertEquals(0.6f, rising, 0.0001f)

        val falling = PcmAudioMath.smoothLevel(previous = 1f, target = 0f, attack = 0.6f, release = 0.2f)
        assertEquals(0.8f, falling, 0.0001f)

        val safeNan = PcmAudioMath.smoothLevel(previous = Float.NaN, target = Float.POSITIVE_INFINITY)
        assertTrue(safeNan in 0f..1f)
    }
}
