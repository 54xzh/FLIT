package me.rerere.rikkahub.data.ai.rag

import me.rerere.rikkahub.data.db.entity.MemoryType
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Repeatable JVM microbenchmark comparing baseline per-query JSON decoding + boxed cosine similarity
 * against cached primitive FloatArray embeddings with precomputed vector norms over 2,000 x 1,536 vectors.
 */
class VectorRetrievalBenchmarkTest {

    @Test
    fun `benchmark 2000 embeddings of 1536 dims shows sharp warm latency reduction and score equivalence`() {
        val vectorCount = 2_000
        val dimensions = 1_536
        val random = Random(12345)
        val modelId = "benchmark-model"

        val queryList = List(dimensions) { (random.nextFloat() * 2f) - 1f }
        val encodedEmbeddings = Array(vectorCount) {
            val raw = FloatArray(dimensions) { (random.nextFloat() * 2f) - 1f }
            JsonInstant.encodeToString(raw)
        }

        // Baseline: decode JSON into boxed List<Float> per query + boxed cosineSimilarity
        fun runBaseline(): List<Pair<Int, Float>> {
            val scores = ArrayList<Pair<Int, Float>>(vectorCount)
            for (i in 0 until vectorCount) {
                val decoded = JsonInstant.decodeFromString<List<Float>>(encodedEmbeddings[i])
                val score = VectorEngine.cosineSimilarity(queryList, decoded)
                scores.add(i to score)
            }
            scores.sortByDescending { it.second }
            return scores
        }

        val decodeCount = AtomicInteger(0)
        val cache = DecodedEmbeddingCache(
            maxBytes = DecodedEmbeddingCache.DEFAULT_MAX_BYTES,
            decodeFloatArray = { raw ->
                decodeCount.incrementAndGet()
                DecodedEmbeddingCache.decodeEmbeddingJson(raw)
            },
        )

        // Optimized: cached PreparedVector + precomputed query norm
        fun runOptimized(): List<Pair<Int, Float>> {
            val preparedQuery = VectorEngine.prepare(queryList)
            val scores = ArrayList<Pair<Int, Float>>(vectorCount)
            for (i in 0 until vectorCount) {
                val cached = cache.getOrDecode(
                    memoryType = MemoryType.CORE,
                    memoryId = i,
                    modelId = modelId,
                    rawJson = encodedEmbeddings[i],
                )!!
                val score = VectorEngine.cosineSimilarity(preparedQuery, cached)
                scores.add(i to score)
            }
            scores.sortByDescending { it.second }
            return scores
        }

        // Cold pass populates cache (2,000 JSON decodes)
        val coldResults = runOptimized()
        assertEquals(vectorCount, decodeCount.get())
        assertEquals(vectorCount.toLong() * dimensions * Float.SIZE_BYTES, cache.currentByteSize())
        assertTrue(cache.currentByteSize() <= DecodedEmbeddingCache.DEFAULT_MAX_BYTES)

        // Baseline pass
        val baselineStartNs = System.nanoTime()
        val baselineResults = runBaseline()
        val baselineElapsedMs = (System.nanoTime() - baselineStartNs) / 1_000_000.0

        // Warm optimized passes (average of 5 runs)
        val warmRuns = 5
        val warmStartNs = System.nanoTime()
        var warmResults: List<Pair<Int, Float>> = emptyList()
        repeat(warmRuns) {
            warmResults = runOptimized()
        }
        val warmElapsedMs = (System.nanoTime() - warmStartNs) / (warmRuns * 1_000_000.0)

        // Zero JSON decodes across all warm turns
        assertEquals(vectorCount, decodeCount.get())

        // Verify ranking order and cosine similarity equivalence within 1e-5f
        assertEquals(baselineResults.size, warmResults.size)
        for (i in 0 until 20) {
            assertEquals("Rank mismatch at position $i", baselineResults[i].first, warmResults[i].first)
            assertEquals(baselineResults[i].second, warmResults[i].second, 1e-5f)
            assertEquals(coldResults[i].second, warmResults[i].second, 1e-6f)
        }

        val speedup = baselineElapsedMs / warmElapsedMs.coerceAtLeast(0.001)
        println(
            "VectorRetrievalBenchmark (2000 x 1536): " +
                "baseline=%.2f ms, optimized_warm=%.2f ms, speedup=%.1fx, cache_bytes=%d"
                    .format(baselineElapsedMs, warmElapsedMs, speedup, cache.currentByteSize())
        )
        assertTrue(
            "Expected warm optimized retrieval (%.2f ms) to be faster than baseline (%.2f ms)"
                .format(warmElapsedMs, baselineElapsedMs),
            warmElapsedMs < baselineElapsedMs,
        )
    }
}
