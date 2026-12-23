package me.rerere.rikkahub.data.ai.rag

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class VectorEngineTest {

    @Test
    fun `primitive and prepared cosineSimilarity match boxed implementation within 1e-5f`() {
        val random = Random(42)
        val dim = 1536
        val queryList = List(dim) { (random.nextFloat() * 2f) - 1f }
        val queryArray = queryList.toFloatArray()
        val preparedQuery = VectorEngine.prepare(queryList)

        repeat(25) {
            val candidateList = List(dim) { (random.nextFloat() * 2f) - 1f }
            val candidateArray = candidateList.toFloatArray()
            val preparedCandidate = VectorEngine.prepare(candidateArray)

            val expected = VectorEngine.cosineSimilarity(queryList, candidateList)
            val actualFloatArray = VectorEngine.cosineSimilarity(queryArray, candidateArray)
            val actualPreparedArray = VectorEngine.cosineSimilarity(preparedQuery, candidateArray)
            val actualPreparedBoth = VectorEngine.cosineSimilarity(preparedQuery, preparedCandidate)
            val actualPreparedList = VectorEngine.cosineSimilarity(preparedQuery, candidateList)

            assertEquals(expected, actualFloatArray, 1e-5f)
            assertEquals(expected, actualPreparedArray, 1e-5f)
            assertEquals(expected, actualPreparedBoth, 1e-5f)
            assertEquals(expected, actualPreparedList, 1e-5f)
        }
    }

    @Test
    fun `handles zero norm vectors safely across all overloads`() {
        val zeroList = listOf(0f, 0f, 0f, 0f)
        val nonZeroList = listOf(1f, 2f, 3f, 4f)
        val zeroArray = zeroList.toFloatArray()
        val nonZeroArray = nonZeroList.toFloatArray()
        val preparedZero = VectorEngine.prepare(zeroArray)
        val preparedNonZero = VectorEngine.prepare(nonZeroArray)

        assertEquals(0.0, preparedZero.norm, 0.0)
        assertEquals(0f, VectorEngine.cosineSimilarity(zeroArray, nonZeroArray), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(nonZeroArray, zeroArray), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(zeroArray, zeroArray), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedZero, nonZeroArray), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedNonZero, zeroArray), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedZero, preparedNonZero), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedNonZero, preparedZero), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedZero, nonZeroList), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedNonZero, zeroList), 0f)
    }

    @Test
    fun `handles empty and mismatched dimension vectors safely`() {
        val emptyArray = FloatArray(0)
        val preparedEmpty = VectorEngine.prepare(emptyArray)
        val v3 = floatArrayOf(1f, 0f, 0f)
        val v2 = floatArrayOf(1f, 0f)
        val preparedV3 = VectorEngine.prepare(v3)
        val preparedV2 = VectorEngine.prepare(v2)

        assertEquals(0f, VectorEngine.cosineSimilarity(emptyArray, emptyArray), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedEmpty, preparedEmpty), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(v3, v2), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedV3, v2), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedV3, preparedV2), 0f)
        assertEquals(0f, VectorEngine.cosineSimilarity(preparedV3, v2.toList()), 0f)
    }

    @Test
    fun `computes expected similarity for identical orthogonal and opposite vectors`() {
        val a = VectorEngine.prepare(floatArrayOf(3f, 4f))
        val same = VectorEngine.prepare(floatArrayOf(6f, 8f))
        val orthogonal = VectorEngine.prepare(floatArrayOf(-4f, 3f))
        val opposite = VectorEngine.prepare(floatArrayOf(-3f, -4f))

        assertEquals(1f, VectorEngine.cosineSimilarity(a, same), 1e-6f)
        assertEquals(0f, VectorEngine.cosineSimilarity(a, orthogonal), 1e-6f)
        assertEquals(-1f, VectorEngine.cosineSimilarity(a, opposite), 1e-6f)
    }
}
