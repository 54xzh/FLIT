package me.rerere.rikkahub.service.live

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * A PCM audio chunk tagged with the playback generation active when it was produced.
 */
class LivePlaybackChunk(
    val pcm: ByteArray,
    val generation: Long,
)

/**
 * Thread-safe, bounded, interruptible playback queue with generation/epoch guarding.
 *
 * Calling [flush] atomically advances [currentGeneration] and drains all buffered chunks so
 * instant barge-in / interruption drops both already-queued and late-arriving stale chunks.
 */
class LivePlaybackQueue(
    capacity: Int = LiveAudioConfig.DEFAULT_PLAYBACK_QUEUE_CAPACITY,
) {
    init {
        require(capacity > 0) { "Playback queue capacity must be positive" }
    }

    private val generation = AtomicLong(0L)
    private val closed = AtomicBoolean(false)
    private val approximateSize = AtomicInteger(0)
    private val channel = Channel<LivePlaybackChunk>(
        capacity = capacity,
        onBufferOverflow = BufferOverflow.SUSPEND,
    )

    /** Monotonically increasing epoch incremented on every [flush] and [close]. */
    val currentGeneration: Long
        get() = generation.get()

    /** True once [close] has been invoked. */
    val isClosed: Boolean
        get() = closed.get()

    /** Best-effort check for whether any chunks are currently queued. */
    val isEmpty: Boolean
        get() = approximateSize.get() <= 0

    /** Returns true if [gen] still matches the active playback generation. */
    fun isCurrentGeneration(gen: Long): Boolean = generation.get() == gen && !closed.get()

    /**
     * Suspends until the chunk is queued, or returns `false` immediately if [pcm] is empty,
     * the queue is closed, or [expectedGeneration] is already stale.
     */
    suspend fun enqueue(
        pcm: ByteArray,
        expectedGeneration: Long = currentGeneration,
    ): Boolean {
        if (pcm.isEmpty() || closed.get()) return false
        if (generation.get() != expectedGeneration) return false

        val chunk = LivePlaybackChunk(pcm = pcm.copyOf(), generation = expectedGeneration)
        return try {
            channel.send(chunk)
            approximateSize.incrementAndGet()
            generation.get() == expectedGeneration && !closed.get()
        } catch (_: ClosedSendChannelException) {
            false
        }
    }

    /**
     * Non-blocking enqueue. Returns `false` if [pcm] is empty, closed, stale, or the queue is full.
     */
    fun tryEnqueue(
        pcm: ByteArray,
        expectedGeneration: Long = currentGeneration,
    ): Boolean {
        if (pcm.isEmpty() || closed.get()) return false
        if (generation.get() != expectedGeneration) return false

        val chunk = LivePlaybackChunk(pcm = pcm.copyOf(), generation = expectedGeneration)
        val result = channel.trySend(chunk)
        if (!result.isSuccess) return false

        approximateSize.incrementAndGet()
        return generation.get() == expectedGeneration && !closed.get()
    }

    /**
     * Suspends until the next valid (current-generation) chunk arrives, skipping any stale chunks.
     * Returns `null` when the queue is closed.
     */
    suspend fun receiveNext(): LivePlaybackChunk? {
        while (true) {
            val result = channel.receiveCatching()
            if (result.isClosed) return null
            val chunk = result.getOrNull() ?: continue
            decrementSize()
            if (chunk.generation == generation.get() && !closed.get()) {
                return chunk
            }
        }
    }

    /**
     * Non-blocking dequeue of the next valid (current-generation) chunk, skipping any stale chunks.
     * Returns `null` if no valid chunk is immediately available.
     */
    fun tryDequeue(): LivePlaybackChunk? {
        while (true) {
            val result = channel.tryReceive()
            if (!result.isSuccess) return null
            val chunk = result.getOrNull() ?: return null
            decrementSize()
            if (chunk.generation == generation.get() && !closed.get()) {
                return chunk
            }
        }
    }

    /**
     * Instant interruption: advances the generation epoch and drops all queued chunks.
     * Returns the new active generation.
     */
    fun flush(): Long {
        val nextGeneration = generation.incrementAndGet()
        drainAll()
        return nextGeneration
    }

    /**
     * Permanently closes the queue, invalidating any in-flight generation and draining buffered chunks.
     */
    fun close() {
        if (closed.compareAndSet(false, true)) {
            generation.incrementAndGet()
            channel.close()
            drainAll()
        }
    }

    private fun drainAll() {
        while (true) {
            val result = channel.tryReceive()
            if (!result.isSuccess) break
            decrementSize()
        }
    }

    private fun decrementSize() {
        while (true) {
            val current = approximateSize.get()
            if (current <= 0) return
            if (approximateSize.compareAndSet(current, current - 1)) return
        }
    }
}

/**
 * Duplex can stream silence ahead of wall time. Trim only excess all-zero chunks
 * so that a new reply need not wait behind seconds of silence. Never clip speech.
 */
internal class DuplexPlaybackBuffer {
    private var generation = -1L
    private var bufferedUntil = 0L

    fun shouldPlay(pcm24k: ByteArray, currentGeneration: Long, nowNanos: Long): Boolean {
        if (generation != currentGeneration) {
            generation = currentGeneration
            bufferedUntil = nowNanos
        }
        val duration = pcm24k.size * 1_000_000_000L / (24_000 * 2)
        val end = maxOf(bufferedUntil, nowNanos) + duration
        if (end - nowNanos > 250_000_000L && pcm24k.all { it == 0.toByte() }) return false
        bufferedUntil = end
        return true
    }
}
