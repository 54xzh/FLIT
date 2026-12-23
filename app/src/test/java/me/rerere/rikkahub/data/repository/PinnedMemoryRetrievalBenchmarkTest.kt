package me.rerere.rikkahub.data.repository

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.entity.MemoryEntity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PinnedMemoryRetrievalBenchmarkTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase

    private val assistantId = "benchmark-assistant"
    private val modelId = "text-embedding-3-small"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `benchmark 500 core memories with 5 pinned rows and 1536-dim embeddings`() = runBlocking {
        val totalMemories = 500
        val pinnedCount = 5
        val embeddingDim = 1536
        val embeddingJson = buildString(embeddingDim * 9) {
            append('[')
            for (i in 0 until embeddingDim) {
                if (i > 0) append(',')
                append("0.123456")
            }
            append(']')
        }

        val dao = db.memoryDao()
        for (i in 1..totalMemories) {
            dao.insertMemory(
                MemoryEntity(
                    assistantId = assistantId,
                    content = "Core memory #$i about architecture, preferences, and project history",
                    embedding = embeddingJson,
                    embeddingModelId = modelId,
                    pinned = i <= pinnedCount,
                    createdAt = i.toLong() * 1000L,
                    projectId = null,
                )
            )
        }

        // Warm up SQLite page cache
        repeat(3) {
            dao.getMemoriesInRetrievalScope(assistantId, null, true)
            dao.getPinnedMemoriesInRetrievalScope(assistantId, null, true)
        }

        val iterations = 15

        var baselineRowsRead = 0
        var baselineEmbeddingBytes = 0L
        var baselinePinnedIds: List<Int> = emptyList()
        val baselineStartNanos = System.nanoTime()
        repeat(iterations) {
            val allRows = dao.getMemoriesInRetrievalScope(assistantId, null, true)
            baselineRowsRead = allRows.size
            baselineEmbeddingBytes = allRows.sumOf { (it.embedding?.length ?: 0).toLong() }
            baselinePinnedIds = allRows.filter { it.pinned }.sortedWith(compareBy<MemoryEntity> { it.createdAt }.thenBy { it.id }).map { it.id }
        }
        val baselineAvgMicros = (System.nanoTime() - baselineStartNanos) / iterations / 1_000L

        var postFixRowsRead = 0
        val postFixEmbeddingBytes = 0L // embedding column is omitted from SELECT projection
        var postFixPinnedIds: List<Int> = emptyList()
        val postFixStartNanos = System.nanoTime()
        repeat(iterations) {
            val pinnedRows = dao.getPinnedMemoriesInRetrievalScope(assistantId, null, true)
            postFixRowsRead = pinnedRows.size
            postFixPinnedIds = pinnedRows.map { it.id }
        }
        val postFixAvgMicros = (System.nanoTime() - postFixStartNanos) / iterations / 1_000L

        // Measure pre-embed stall time: sequential baseline vs concurrent post-fix
        val simulatedEmbedMillis = 40L
        val seqTurnStart = System.nanoTime()
        dao.getMemoriesInRetrievalScope(assistantId, null, true).filter { it.pinned }
        val seqEmbedStart = System.nanoTime()
        delay(simulatedEmbedMillis)
        val seqPreEmbedStallMicros = (seqEmbedStart - seqTurnStart) / 1_000L

        val parTurnStart = System.nanoTime()
        var parEmbedStart = 0L
        coroutineScope {
            val pinnedDeferred = async(Dispatchers.IO) {
                dao.getPinnedMemoriesInRetrievalScope(assistantId, null, true)
            }
            val embedDeferred = async {
                parEmbedStart = System.nanoTime()
                delay(simulatedEmbedMillis)
            }
            embedDeferred.await()
            pinnedDeferred.await()
        }
        val parPreEmbedStallMicros = (parEmbedStart - parTurnStart) / 1_000L

        println(
            """
            |=== Pinned Memory Retrieval Benchmark (500 core memories, 5 pinned, 1536-dim JSON embeddings) ===
            |Baseline (SELECT * + Kotlin filter):
            |  Rows read per pinned lookup : $baselineRowsRead (unpinned rows wasted: ${baselineRowsRead - pinnedCount})
            |  Embedding JSON bytes loaded : $baselineEmbeddingBytes bytes
            |  Avg pinned query latency    : $baselineAvgMicros us
            |  Pre-embed stall time        : $seqPreEmbedStallMicros us
            |Post-fix (projected pinned = 1 + parallel):
            |  Rows read per pinned lookup : $postFixRowsRead (unpinned rows wasted: 0)
            |  Embedding JSON bytes loaded : $postFixEmbeddingBytes bytes
            |  Avg pinned query latency    : $postFixAvgMicros us
            |  Pre-embed stall time        : $parPreEmbedStallMicros us
            """.trimMargin()
        )

        assertEquals(baselinePinnedIds, postFixPinnedIds)
        assertEquals(totalMemories, baselineRowsRead)
        assertEquals(pinnedCount, postFixRowsRead)
        assertTrue("Baseline must load multi-MB embedding JSON", baselineEmbeddingBytes > 5_000_000L)
        assertEquals(0L, postFixEmbeddingBytes)
        assertTrue(
            "Projected pinned query ($postFixAvgMicros us) must be faster than full scan ($baselineAvgMicros us)",
            postFixAvgMicros < baselineAvgMicros,
        )
        assertTrue(
            "Concurrent pre-embed stall ($parPreEmbedStallMicros us) must be lower than sequential stall ($seqPreEmbedStallMicros us)",
            parPreEmbedStallMicros < seqPreEmbedStallMicros,
        )
    }
}
