package me.rerere.rikkahub.data.ai.rag

import me.rerere.rikkahub.data.db.entity.MemoryType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DecodedEmbeddingCacheTest {

    @Test
    fun `evicts least recently used entries when byte budget is exceeded`() {
        // Each 4-float vector uses 16 bytes; budget of 32 bytes fits at most 2 vectors.
        val cache = DecodedEmbeddingCache(maxBytes = 32L)

        cache.put(MemoryType.CORE, 1, "model-a", floatArrayOf(1f, 0f, 0f, 0f))
        cache.put(MemoryType.CORE, 2, "model-a", floatArrayOf(0f, 1f, 0f, 0f))
        assertEquals(2, cache.size())
        assertEquals(32L, cache.currentByteSize())

        // Touch entry 1 so entry 2 becomes least recently used.
        assertNotNull(cache.get(MemoryType.CORE, 1, "model-a"))

        // Inserting entry 3 must evict entry 2 and keep entries 1 and 3.
        cache.put(MemoryType.CORE, 3, "model-a", floatArrayOf(0f, 0f, 1f, 0f))
        assertEquals(2, cache.size())
        assertEquals(32L, cache.currentByteSize())
        assertNotNull(cache.get(MemoryType.CORE, 1, "model-a"))
        assertNull(cache.get(MemoryType.CORE, 2, "model-a"))
        assertNotNull(cache.get(MemoryType.CORE, 3, "model-a"))
    }

    @Test
    fun `oversized vector is not cached and clears any stale entry for the same key`() {
        val cache = DecodedEmbeddingCache(maxBytes = 16L)
        cache.put(MemoryType.CORE, 1, "model-a", floatArrayOf(1f, 2f)) // 8 bytes
        assertEquals(8L, cache.currentByteSize())

        // 8 floats = 32 bytes > 16 byte budget
        val returned = cache.put(MemoryType.CORE, 1, "model-a", FloatArray(8) { 1f })
        assertEquals(8, returned.size)
        assertNull(cache.get(MemoryType.CORE, 1, "model-a"))
        assertEquals(0L, cache.currentByteSize())
    }

    @Test
    fun `eviction helpers remove matching entries across update delete and model switch`() {
        val cache = DecodedEmbeddingCache(maxBytes = 4096L)
        cache.put(MemoryType.CORE, 1, "model-a", floatArrayOf(1f, 0f))
        cache.put(MemoryType.CORE, 1, "model-b", floatArrayOf(0f, 1f))
        cache.put(MemoryType.EPISODIC, 1, "model-a", floatArrayOf(1f, 1f))
        cache.put(MemoryType.TOOL_RESULT_CHUNK, 10, "model-a", floatArrayOf(1f, 2f))
        cache.put(MemoryType.TOOL_RESULT_CHUNK, 11, "model-b", floatArrayOf(2f, 1f))

        // Evict all models for CORE id=1; EPISODIC id=1 must remain.
        cache.evictByMemoryId(MemoryType.CORE, 1)
        assertNull(cache.get(MemoryType.CORE, 1, "model-a"))
        assertNull(cache.get(MemoryType.CORE, 1, "model-b"))
        assertNotNull(cache.get(MemoryType.EPISODIC, 1, "model-a"))

        // Batch evict tool chunks.
        cache.evictByMemoryIds(MemoryType.TOOL_RESULT_CHUNK, listOf(10))
        assertNull(cache.get(MemoryType.TOOL_RESULT_CHUNK, 10, "model-a"))
        assertNotNull(cache.get(MemoryType.TOOL_RESULT_CHUNK, 11, "model-b"))

        // Model deletion evicts all remaining entries for model-b.
        cache.evictByModelId("model-b")
        assertNull(cache.get(MemoryType.TOOL_RESULT_CHUNK, 11, "model-b"))
        assertNotNull(cache.get(MemoryType.EPISODIC, 1, "model-a"))
        assertEquals(8L, cache.currentByteSize())
    }

    @Test
    fun `warm retrieval cycle triggers zero json decodes and invalidation serves fresh vector`() {
        val decodeCount = AtomicInteger(0)
        val cache = DecodedEmbeddingCache(
            maxBytes = 1024L * 1024L,
            decodeFloatArray = { raw ->
                decodeCount.incrementAndGet()
                DecodedEmbeddingCache.decodeEmbeddingJson(raw)
            },
        )

        val storedEmbeddings = linkedMapOf(
            (MemoryType.CORE to 1) to "[1.0, 0.0, 0.0]",
            (MemoryType.EPISODIC to 2) to "[0.0, 1.0, 0.0]",
            (MemoryType.TOOL_RESULT_CHUNK to 3) to "[0.0, 0.0, 1.0]",
        )
        val modelId = "text-embedding-3-small"
        val preparedQuery = VectorEngine.prepare(listOf(1f, 0f, 0f))

        fun runRetrievalPass(): Map<Pair<Int, Int>, Float> {
            return storedEmbeddings.mapValues { (key, json) ->
                val vec = cache.getOrDecode(key.first, key.second, modelId, json)!!
                VectorEngine.cosineSimilarity(preparedQuery, vec)
            }
        }

        // First (cold) pass decodes each embedding once.
        val firstScores = runRetrievalPass()
        assertEquals(3, decodeCount.get())
        assertEquals(1f, firstScores[MemoryType.CORE to 1]!!, 1e-6f)

        // Second (warm) pass must decode 0 times.
        val secondScores = runRetrievalPass()
        assertEquals(3, decodeCount.get())
        assertEquals(firstScores, secondScores)

        // Simulate memory update: evict CORE id=1 and update JSON payload.
        cache.evictByMemoryId(MemoryType.CORE, 1)
        storedEmbeddings[MemoryType.CORE to 1] = "[0.0, 1.0, 0.0]"

        // Next pass decodes only the invalidated item once and scores the updated vector.
        val thirdScores = runRetrievalPass()
        assertEquals(4, decodeCount.get())
        assertEquals(0f, thirdScores[MemoryType.CORE to 1]!!, 1e-6f)
    }

    @Test
    fun `malformed json returns null without caching or throwing`() {
        val cache = DecodedEmbeddingCache()
        assertNull(cache.getOrDecode(MemoryType.CORE, 1, "model-a", ""))
        assertNull(cache.getOrDecode(MemoryType.CORE, 1, "model-a", "not-json"))
        assertNull(cache.getOrDecode(MemoryType.CORE, 1, "model-a", "[1.0, null, 2.0]"))
        assertEquals(0, cache.size())
        assertEquals(0L, cache.currentByteSize())
    }
}
