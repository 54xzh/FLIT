package me.rerere.rikkahub.service.live

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePlaybackQueueTest {

    @Test
    fun `Duplex skips excess silence but preserves speech and resets after playback flush`() {
        val buffer = DuplexPlaybackBuffer()
        val silence = ByteArray(4800) // 100 ms
        assertTrue(buffer.shouldPlay(silence, 0, 0))
        assertTrue(buffer.shouldPlay(silence, 0, 0))
        assertFalse(buffer.shouldPlay(silence, 0, 0))
        assertTrue(buffer.shouldPlay(silence.copyOf().apply { this[0] = 1 }, 0, 0))
        assertTrue(buffer.shouldPlay(silence, 0, 200_000_000))
        assertFalse(buffer.shouldPlay(silence, 0, 200_000_000))
        assertTrue(buffer.shouldPlay(silence, 1, 200_000_000))
    }

    @Test
    fun `preserves fifo ordering and isolates caller buffer mutations`() = runBlocking {
        val queue = LivePlaybackQueue(capacity = 8)
        val c1 = byteArrayOf(1, 2, 3, 4)
        val c2 = byteArrayOf(5, 6, 7, 8)
        val c3 = byteArrayOf(9, 10, 11, 12)

        assertTrue(queue.enqueue(c1))
        assertTrue(queue.enqueue(c2))
        assertTrue(queue.tryEnqueue(c3))

        // Mutate original array after enqueue to verify defensive copy
        c1[0] = 99

        val r1 = queue.receiveNext()
        val r2 = queue.receiveNext()
        val r3 = queue.tryDequeue()

        assertNotNull(r1)
        assertNotNull(r2)
        assertNotNull(r3)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), r1?.pcm)
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), r2?.pcm)
        assertArrayEquals(byteArrayOf(9, 10, 11, 12), r3?.pcm)
        assertNull(queue.tryDequeue())
        assertTrue(queue.isEmpty)
    }

    @Test
    fun `flush drops all queued chunks immediately and advances generation`() = runBlocking {
        val queue = LivePlaybackQueue(capacity = 8)
        val gen0 = queue.currentGeneration

        assertTrue(queue.enqueue(byteArrayOf(1, 2)))
        assertTrue(queue.enqueue(byteArrayOf(3, 4)))
        assertTrue(queue.enqueue(byteArrayOf(5, 6)))
        assertFalse(queue.isEmpty)

        val gen1 = queue.flush()
        assertEquals(gen0 + 1, gen1)
        assertEquals(gen1, queue.currentGeneration)
        assertFalse(queue.isCurrentGeneration(gen0))
        assertTrue(queue.isCurrentGeneration(gen1))
        assertNull(queue.tryDequeue())
        assertTrue(queue.isEmpty)
    }

    @Test
    fun `generation guard rejects stale writes after interruption and accepts new generation`() = runBlocking {
        val queue = LivePlaybackQueue(capacity = 8)
        val staleGen = queue.currentGeneration

        assertTrue(queue.enqueue(byteArrayOf(1, 1), expectedGeneration = staleGen))

        // Interruption / barge-in occurs
        val newGen = queue.flush()

        // Late-arriving writes tagged with the old generation must be rejected
        assertFalse(queue.enqueue(byteArrayOf(2, 2), expectedGeneration = staleGen))
        assertFalse(queue.tryEnqueue(byteArrayOf(3, 3), expectedGeneration = staleGen))
        assertNull(queue.tryDequeue())

        // Fresh audio from the new turn is accepted and delivered with newGen
        assertTrue(queue.enqueue(byteArrayOf(4, 4), expectedGeneration = newGen))
        val received = queue.receiveNext()
        assertNotNull(received)
        assertEquals(newGen, received?.generation)
        assertArrayEquals(byteArrayOf(4, 4), received?.pcm)
    }

    @Test
    fun `suspended producer from old generation is discarded when flush occurs`() = runBlocking {
        val queue = LivePlaybackQueue(capacity = 2)
        val oldGen = queue.currentGeneration

        // Fill capacity completely
        assertTrue(queue.enqueue(byteArrayOf(1, 0), expectedGeneration = oldGen))
        assertTrue(queue.enqueue(byteArrayOf(2, 0), expectedGeneration = oldGen))

        val producerStarted = CompletableDeferred<Unit>()
        var staleEnqueueResult = true
        val producerJob = launch(Dispatchers.Default) {
            producerStarted.complete(Unit)
            // Will suspend because capacity=2 is full
            staleEnqueueResult = queue.enqueue(byteArrayOf(3, 0), expectedGeneration = oldGen)
        }

        producerStarted.await()
        // Wait briefly via yield/flush loop until producer is blocked or flushed
        val newGen = queue.flush()
        producerJob.join()

        // Even if the suspended producer handed off its chunk during flush, it must never be
        // delivered as valid audio after the generation advanced.
        assertFalse(staleEnqueueResult)
        assertNull(queue.tryDequeue())

        // Subsequent new-generation chunk still flows cleanly
        assertTrue(queue.enqueue(byteArrayOf(42, 42), expectedGeneration = newGen))
        val next = queue.receiveNext()
        assertNotNull(next)
        assertEquals(newGen, next?.generation)
        assertArrayEquals(byteArrayOf(42, 42), next?.pcm)
    }

    @Test
    fun `empty chunks are rejected and close terminates consumers cleanly`() = runBlocking {
        val queue = LivePlaybackQueue(capacity = 4)
        assertFalse(queue.enqueue(ByteArray(0)))
        assertFalse(queue.tryEnqueue(ByteArray(0)))

        assertTrue(queue.enqueue(byteArrayOf(7, 8)))
        queue.close()

        assertTrue(queue.isClosed)
        assertFalse(queue.enqueue(byteArrayOf(9, 10)))
        assertFalse(queue.tryEnqueue(byteArrayOf(9, 10)))
        assertNull(queue.tryDequeue())
        assertNull(queue.receiveNext())
    }
}
