package me.rerere.rikkahub.data.ai.rag

import kotlinx.coroutines.CancellationException
import me.rerere.rikkahub.utils.JsonInstant

/**
 * Thread-safe, byte-budgeted LRU cache for decoded embedding vectors and their precomputed L2 norms,
 * keyed by (memoryType, memoryId, modelId).
 *
 * Avoids repeated JSON parsing and boxed `List<Float>` allocations across retrieval turns while
 * bounding peak heap usage.
 */
class DecodedEmbeddingCache(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val decodeFloatArray: (String) -> FloatArray? = ::decodeEmbeddingJson,
) {
    data class Key(
        val memoryType: Int,
        val memoryId: Int,
        val modelId: String,
    )

    private val lock = Any()
    private val cache = LinkedHashMap<Key, VectorEngine.PreparedVector>(16, 0.75f, true)
    private var currentBytes: Long = 0L

    init {
        require(maxBytes >= 0L) { "maxBytes must be non-negative" }
    }

    fun get(memoryType: Int, memoryId: Int, modelId: String): VectorEngine.PreparedVector? {
        val key = Key(memoryType, memoryId, modelId)
        synchronized(lock) {
            return cache[key]
        }
    }

    fun getBatch(
        memoryType: Int,
        memoryIds: Collection<Int>,
        modelId: String,
    ): Map<Int, VectorEngine.PreparedVector> {
        if (memoryIds.isEmpty()) return emptyMap()
        val result = HashMap<Int, VectorEngine.PreparedVector>(memoryIds.size)
        synchronized(lock) {
            for (memoryId in memoryIds) {
                val entry = cache[Key(memoryType, memoryId, modelId)]
                if (entry != null) {
                    result[memoryId] = entry
                }
            }
        }
        return result
    }

    fun put(
        memoryType: Int,
        memoryId: Int,
        modelId: String,
        vector: VectorEngine.PreparedVector,
    ): VectorEngine.PreparedVector {
        val key = Key(memoryType, memoryId, modelId)
        val entryBytes = vector.byteSize.toLong()
        synchronized(lock) {
            val previous = cache.remove(key)
            if (previous != null) {
                currentBytes -= previous.byteSize.toLong()
            }
            if (entryBytes <= maxBytes) {
                cache[key] = vector
                currentBytes += entryBytes
                trimToBudgetLocked()
            }
        }
        return vector
    }

    fun put(
        memoryType: Int,
        memoryId: Int,
        modelId: String,
        values: FloatArray,
    ): VectorEngine.PreparedVector =
        put(memoryType, memoryId, modelId, VectorEngine.prepare(values))

    fun put(
        memoryType: Int,
        memoryId: Int,
        modelId: String,
        values: List<Float>,
    ): VectorEngine.PreparedVector =
        put(memoryType, memoryId, modelId, VectorEngine.prepare(values))

    fun decodeAndPut(
        memoryType: Int,
        memoryId: Int,
        modelId: String,
        rawJson: String,
    ): VectorEngine.PreparedVector? {
        val decoded = try {
            decodeFloatArray(rawJson)
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            null
        } ?: return null
        return put(memoryType, memoryId, modelId, VectorEngine.prepare(decoded))
    }

    fun getOrDecode(
        memoryType: Int,
        memoryId: Int,
        modelId: String,
        rawJson: String,
    ): VectorEngine.PreparedVector? {
        get(memoryType, memoryId, modelId)?.let { return it }
        return decodeAndPut(memoryType, memoryId, modelId, rawJson)
    }

    fun evict(memoryType: Int, memoryId: Int, modelId: String) {
        val key = Key(memoryType, memoryId, modelId)
        synchronized(lock) {
            val removed = cache.remove(key)
            if (removed != null) {
                currentBytes -= removed.byteSize.toLong()
            }
        }
    }

    fun evictByMemoryId(memoryType: Int, memoryId: Int) {
        synchronized(lock) {
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.memoryType == memoryType && entry.key.memoryId == memoryId) {
                    currentBytes -= entry.value.byteSize.toLong()
                    iterator.remove()
                }
            }
        }
    }

    fun evictByMemoryIds(memoryType: Int, memoryIds: Collection<Int>) {
        if (memoryIds.isEmpty()) return
        val idSet = if (memoryIds is Set<Int>) memoryIds else memoryIds.toHashSet()
        synchronized(lock) {
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.memoryType == memoryType && entry.key.memoryId in idSet) {
                    currentBytes -= entry.value.byteSize.toLong()
                    iterator.remove()
                }
            }
        }
    }

    fun evictByModelId(modelId: String) {
        synchronized(lock) {
            val iterator = cache.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key.modelId == modelId) {
                    currentBytes -= entry.value.byteSize.toLong()
                    iterator.remove()
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            cache.clear()
            currentBytes = 0L
        }
    }

    fun currentByteSize(): Long = synchronized(lock) { currentBytes }

    fun size(): Int = synchronized(lock) { cache.size }

    private fun trimToBudgetLocked() {
        val iterator = cache.entries.iterator()
        while (currentBytes > maxBytes && iterator.hasNext()) {
            val eldest = iterator.next()
            currentBytes -= eldest.value.byteSize.toLong()
            iterator.remove()
        }
    }

    companion object {
        // 16 MiB holds ~2,730 embeddings of 1,536 floats (6,144 bytes each)
        const val DEFAULT_MAX_BYTES: Long = 16L * 1024L * 1024L

        fun decodeEmbeddingJson(rawJson: String): FloatArray? {
            if (rawJson.isBlank()) return null
            return try {
                JsonInstant.decodeFromString<FloatArray>(rawJson)
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                null
            }
        }
    }
}
