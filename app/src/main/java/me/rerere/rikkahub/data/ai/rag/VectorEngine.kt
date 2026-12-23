package me.rerere.rikkahub.data.ai.rag

import kotlin.math.sqrt

object VectorEngine {
    class PreparedVector(
        val values: FloatArray,
        val norm: Double,
    ) {
        val size: Int
            get() = values.size

        val byteSize: Int
            get() = values.size * Float.SIZE_BYTES
    }

    fun computeNorm(vector: FloatArray): Double {
        var sumSq = 0.0
        for (i in vector.indices) {
            val v = vector[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq)
    }

    fun prepare(vector: FloatArray): PreparedVector =
        PreparedVector(vector, computeNorm(vector))

    fun prepare(vector: List<Float>): PreparedVector {
        val values = FloatArray(vector.size)
        var sumSq = 0.0
        for (i in vector.indices) {
            val v = vector[i]
            values[i] = v
            val d = v.toDouble()
            sumSq += d * d
        }
        return PreparedVector(values, sqrt(sumSq))
    }

    fun cosineSimilarity(v1: FloatArray, v2: FloatArray): Float {
        if (v1.size != v2.size || v1.isEmpty()) return 0f
        var dotProduct = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in v1.indices) {
            val a = v1[i].toDouble()
            val b = v2[i].toDouble()
            dotProduct += a * b
            normA += a * a
            normB += b * b
        }
        return if (normA == 0.0 || normB == 0.0) 0f else (dotProduct / (sqrt(normA) * sqrt(normB))).toFloat()
    }

    fun cosineSimilarity(query: PreparedVector, candidate: FloatArray): Float {
        val queryValues = query.values
        if (queryValues.size != candidate.size || candidate.isEmpty() || query.norm == 0.0) return 0f
        var dotProduct = 0.0
        var normB = 0.0
        for (i in queryValues.indices) {
            val b = candidate[i].toDouble()
            dotProduct += queryValues[i].toDouble() * b
            normB += b * b
        }
        return if (normB == 0.0) 0f else (dotProduct / (query.norm * sqrt(normB))).toFloat()
    }

    fun cosineSimilarity(query: PreparedVector, candidate: PreparedVector): Float {
        val queryValues = query.values
        val candidateValues = candidate.values
        if (
            queryValues.size != candidateValues.size ||
            queryValues.isEmpty() ||
            query.norm == 0.0 ||
            candidate.norm == 0.0
        ) {
            return 0f
        }
        var dotProduct = 0.0
        for (i in queryValues.indices) {
            dotProduct += queryValues[i].toDouble() * candidateValues[i].toDouble()
        }
        return (dotProduct / (query.norm * candidate.norm)).toFloat()
    }

    fun cosineSimilarity(query: PreparedVector, candidate: List<Float>): Float {
        val queryValues = query.values
        if (queryValues.size != candidate.size || candidate.isEmpty() || query.norm == 0.0) return 0f
        var dotProduct = 0.0
        var normB = 0.0
        for (i in queryValues.indices) {
            val b = candidate[i].toDouble()
            dotProduct += queryValues[i].toDouble() * b
            normB += b * b
        }
        return if (normB == 0.0) 0f else (dotProduct / (query.norm * sqrt(normB))).toFloat()
    }

    fun cosineSimilarity(v1: List<Float>, v2: List<Float>): Float {
        if (v1.size != v2.size) return 0f
        var dotProduct = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in v1.indices) {
            dotProduct += v1[i] * v2[i]
            normA += v1[i] * v1[i]
            normB += v2[i] * v2[i]
        }
        return if (normA == 0.0 || normB == 0.0) 0f else (dotProduct / (sqrt(normA) * sqrt(normB))).toFloat()
    }
}
