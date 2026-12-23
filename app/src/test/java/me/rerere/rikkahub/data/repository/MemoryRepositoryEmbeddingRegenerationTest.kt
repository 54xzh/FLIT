package me.rerere.rikkahub.data.repository

import androidx.paging.PagingSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.ai.AIRequestSource
import me.rerere.rikkahub.data.ai.rag.DecodedEmbeddingCache
import me.rerere.rikkahub.data.ai.rag.EmbeddingResult
import me.rerere.rikkahub.data.ai.rag.EmbeddingTimeoutPolicy
import me.rerere.rikkahub.data.db.dao.AssistantMemoryPagingRow
import me.rerere.rikkahub.data.db.dao.AssistantMemoryStatsRow
import me.rerere.rikkahub.data.db.dao.ChatEpisodeDAO
import me.rerere.rikkahub.data.db.dao.ChatEpisodeOverviewStats
import me.rerere.rikkahub.data.db.dao.ChatEpisodeUiEntity
import me.rerere.rikkahub.data.db.dao.EmbeddingCacheDAO
import me.rerere.rikkahub.data.db.dao.MemoryDAO
import me.rerere.rikkahub.data.db.dao.MemoryRetrievalRow
import me.rerere.rikkahub.data.db.entity.ChatEpisodeEntity
import me.rerere.rikkahub.data.db.entity.EmbeddingCacheEntity
import me.rerere.rikkahub.data.db.entity.MemoryEntity
import me.rerere.rikkahub.data.db.entity.MemoryType
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.math.ceil

class MemoryRepositoryEmbeddingRegenerationTest {
    private val assistantId = "assistant-1"
    private val targetModelId = "model-v2"

    @Test
    fun regenerateEmbeddings_64UncachedItems_batchesHttpAndTransactionsAndReportsProgress() = runBlocking {
        val harness = TestHarness(modelId = targetModelId)
        repeat(32) { index ->
            val id = index + 1
            harness.seedMemory(id = id, content = "core memory $id", embedding = null, modelId = null)
        }
        repeat(32) { index ->
            val id = index + 1
            harness.seedEpisode(id = id, content = "episode $id", embedding = "[0.1]", modelId = "model-v1")
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = harness.repository.regenerateEmbeddings(assistantId) { current, total ->
            progressEvents.add(current to total)
        }

        assertEquals(64 to 0, result)
        assertTrue(
            "Expected at most 2 embedBatch calls for 64 items, got ${harness.embeddingClient.httpCallCount}",
            harness.embeddingClient.httpCallCount <= 2,
        )
        assertEquals(listOf(32, 32), harness.embeddingClient.batchSizes)
        assertTrue(
            "Expected at most 2 database transactions for 64 items, got ${harness.totalWriteTransactions}",
            harness.totalWriteTransactions <= 2,
        )
        assertEquals(2, harness.transactionRunner.transactionCount)
        assertEquals(2, harness.embeddingCacheDAO.insertEmbeddingsCalls)
        assertEquals(0, harness.embeddingCacheDAO.insertEmbeddingCalls)

        assertMonotonicProgress(progressEvents, expectedTotal = 64)
        assertEquals(64, harness.embeddingCacheDAO.size())
        assertTrue(harness.memoryDAO.all().all { it.embeddingModelId == targetModelId && !it.embedding.isNullOrBlank() })
        assertTrue(harness.episodeDAO.all().all { it.embeddingModelId == targetModelId && !it.embedding.isNullOrBlank() })
    }

    @Test
    fun regenerateEmbeddings_64CachedItems_restoresWithoutHttpInBatchedTransaction() = runBlocking {
        val harness = TestHarness(modelId = targetModelId)
        repeat(32) { index ->
            val id = index + 1
            harness.seedMemory(id = id, content = "core $id", embedding = "[0.1]", modelId = "model-v1")
            harness.seedCache(memoryId = id, memoryType = MemoryType.CORE, modelId = targetModelId, vector = listOf(1f, id.toFloat()))
        }
        repeat(32) { index ->
            val id = index + 1
            harness.seedEpisode(id = id, content = "episode $id", embedding = "[0.1]", modelId = "model-v1")
            harness.seedCache(memoryId = id, memoryType = MemoryType.EPISODIC, modelId = targetModelId, vector = listOf(2f, id.toFloat()))
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = harness.repository.regenerateEmbeddings(assistantId) { current, total ->
            progressEvents.add(current to total)
        }

        assertEquals(64 to 0, result)
        assertEquals(0, harness.embeddingClient.httpCallCount)
        assertEquals(1, harness.transactionRunner.transactionCount)
        assertEquals(1, harness.totalWriteTransactions)
        assertMonotonicProgress(progressEvents, expectedTotal = 64)
        assertTrue(harness.memoryDAO.all().all { it.embeddingModelId == targetModelId && it.embedding == "[1.0,${it.id.toFloat()}]" })
        assertTrue(harness.episodeDAO.all().all { it.embeddingModelId == targetModelId && it.embedding == "[2.0,${it.id.toFloat()}]" })
    }

    @Test
    fun regenerateEmbeddings_mixedCachedAndUncached_restoresCacheFirstThenBatchesUncached() = runBlocking {
        val harness = TestHarness(modelId = targetModelId)
        repeat(10) { index ->
            val id = index + 1
            harness.seedMemory(id = id, content = "cached $id", embedding = null, modelId = null)
            harness.seedCache(memoryId = id, memoryType = MemoryType.CORE, modelId = targetModelId, vector = listOf(0.5f, id.toFloat()))
        }
        repeat(40) { index ->
            val id = index + 11
            harness.seedMemory(id = id, content = "uncached $id", embedding = null, modelId = null)
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = harness.repository.regenerateEmbeddings(assistantId) { current, total ->
            progressEvents.add(current to total)
        }

        assertEquals(50 to 0, result)
        assertEquals(2, harness.embeddingClient.httpCallCount)
        assertEquals(listOf(32, 8), harness.embeddingClient.batchSizes)
        // 1 transaction for cached restorations + 2 transactions for uncached chunks
        assertEquals(3, harness.transactionRunner.transactionCount)
        assertEquals(3, harness.totalWriteTransactions)
        assertEquals(listOf(0 to 50, 10 to 50, 42 to 50, 50 to 50), progressEvents)
    }

    @Test
    fun regenerateEmbeddings_splittableBatchFailure_bisectsAndPreservesValidItems() = runBlocking {
        val badContent = "oversized-memory-payload"
        val harness = TestHarness(
            modelId = targetModelId,
            onEmbedBatch = { texts ->
                if (texts.any { it == badContent }) {
                    throw IllegalStateException("Failed to create embedding: 413 payload too large")
                }
                EmbeddingResult(
                    embeddings = texts.map { listOf(it.length.toFloat(), 1f) },
                    modelId = targetModelId,
                )
            },
        )
        repeat(8) { index ->
            val id = index + 1
            val content = if (id == 5) badContent else "valid memory $id"
            harness.seedMemory(id = id, content = content, embedding = null, modelId = null)
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = harness.repository.regenerateEmbeddings(assistantId) { current, total ->
            progressEvents.add(current to total)
        }

        assertEquals(7 to 1, result)
        assertMonotonicProgress(progressEvents, expectedTotal = 8)
        assertNull(harness.memoryDAO.getMemoryById(5)?.embedding)
        (1..8).filter { it != 5 }.forEach { id ->
            assertEquals(targetModelId, harness.memoryDAO.getMemoryById(id)?.embeddingModelId)
            assertNotNull(harness.memoryDAO.getMemoryById(id)?.embedding)
        }
    }

    @Test
    fun regenerateEmbeddings_nonSplittableBatchFailure_failsChunkWithoutFanOut() = runBlocking {
        val harness = TestHarness(
            modelId = targetModelId,
            onEmbedBatch = {
                throw IllegalStateException("Failed to create embedding: 429 rate limited")
            },
        )
        repeat(10) { index ->
            harness.seedMemory(id = index + 1, content = "memory ${index + 1}", embedding = null, modelId = null)
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = harness.repository.regenerateEmbeddings(assistantId) { current, total ->
            progressEvents.add(current to total)
        }

        assertEquals(0 to 10, result)
        assertEquals(1, harness.embeddingClient.httpCallCount)
        assertEquals(0, harness.transactionRunner.transactionCount)
        assertEquals(listOf(0 to 10, 10 to 10), progressEvents)
    }

    @Test
    fun regenerateEmbeddings_concurrentContentEdit_skipsStaleWriteViaContentMatchGuard() = runBlocking {
        lateinit var harness: TestHarness
        harness = TestHarness(
            modelId = targetModelId,
            onEmbedBatch = { texts ->
                // Simulate concurrent edit to memory #2 while HTTP request is in flight
                val existing = harness.memoryDAO.getMemoryById(2)!!
                harness.memoryDAO.replaceDirectly(existing.copy(content = "edited concurrently"))
                EmbeddingResult(
                    embeddings = texts.map { listOf(1f, 2f) },
                    modelId = targetModelId,
                )
            },
        )
        harness.seedMemory(id = 1, content = "stable memory 1", embedding = null, modelId = null)
        harness.seedMemory(id = 2, content = "original memory 2", embedding = null, modelId = null)
        harness.seedMemory(id = 3, content = "stable memory 3", embedding = null, modelId = null)

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = harness.repository.regenerateEmbeddings(assistantId) { current, total ->
            progressEvents.add(current to total)
        }

        assertEquals(2 to 0, result)
        assertEquals(listOf(0 to 3, 3 to 3), progressEvents)
        assertNull(harness.memoryDAO.getMemoryById(2)?.embedding)
        assertNull(harness.embeddingCacheDAO.getEmbedding(2, MemoryType.CORE, targetModelId))
        assertNull(harness.decodedEmbeddingCache.get(MemoryType.CORE, 2, targetModelId))
        assertNotNull(harness.memoryDAO.getMemoryById(1)?.embedding)
        assertNotNull(harness.memoryDAO.getMemoryById(3)?.embedding)
    }

    @Test
    fun regenerateEmbeddings_cancellation_rethrowsWithoutCountingAsFailure() = runBlocking {
        val harness = TestHarness(
            modelId = targetModelId,
            onEmbedBatch = {
                throw CancellationException("user cancelled")
            },
        )
        harness.seedMemory(id = 1, content = "memory 1", embedding = null, modelId = null)

        try {
            harness.repository.regenerateEmbeddings(assistantId) { _, _ -> }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun regenerateEmbeddings_emptyWorkload_emitsZeroProgressAndMakesNoCalls() = runBlocking {
        val harness = TestHarness(modelId = targetModelId)
        harness.seedMemory(id = 1, content = "already embedded", embedding = "[1.0,2.0]", modelId = targetModelId)

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val result = harness.repository.regenerateEmbeddings(assistantId) { current, total ->
            progressEvents.add(current to total)
        }

        assertEquals(0 to 0, result)
        assertEquals(listOf(0 to 0), progressEvents)
        assertEquals(0, harness.embeddingClient.httpCallCount)
        assertEquals(0, harness.transactionRunner.transactionCount)
    }

    @Test
    fun regenerateEmbeddings_100UncachedItems_benchmarkAndRegressionGuard() = runBlocking {
        val itemCount = 100
        val expectedMaxBatches = ceil(itemCount / 32.0).toInt() // 4
        val harness = TestHarness(modelId = targetModelId, simulatedHttpLatencyMs = 50L)
        repeat(60) { index ->
            val id = index + 1
            harness.seedMemory(id = id, content = "benchmark core memory $id", embedding = null, modelId = null)
        }
        repeat(40) { index ->
            val id = index + 1
            harness.seedEpisode(id = id, content = "benchmark episode $id", embedding = null, modelId = null)
        }

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val startNanos = System.nanoTime()
        val result = harness.repository.regenerateEmbeddings(assistantId) { current, total ->
            progressEvents.add(current to total)
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        println(
            "BENCHMARK regenerateEmbeddings(N=$itemCount, latency=50ms): " +
                "httpCalls=${harness.embeddingClient.httpCallCount}, " +
                "explicitTx=${harness.transactionRunner.transactionCount}, " +
                "totalWriteTx=${harness.totalWriteTransactions}, " +
                "elapsedMs=$elapsedMs",
        )

        assertEquals(itemCount to 0, result)
        assertTrue(
            "HTTP embedBatch calls (${harness.embeddingClient.httpCallCount}) exceeded ceil($itemCount / 32) = $expectedMaxBatches",
            harness.embeddingClient.httpCallCount <= expectedMaxBatches,
        )
        assertTrue(
            "Write transactions (${harness.totalWriteTransactions}) exceeded ceil($itemCount / 32) = $expectedMaxBatches",
            harness.totalWriteTransactions <= expectedMaxBatches,
        )
        assertMonotonicProgress(progressEvents, expectedTotal = itemCount)
    }

    private fun assertMonotonicProgress(events: List<Pair<Int, Int>>, expectedTotal: Int) {
        assertTrue("Expected at least 2 progress events, got $events", events.size >= 2)
        assertEquals(0 to expectedTotal, events.first())
        assertEquals(expectedTotal to expectedTotal, events.last())
        events.zipWithNext().forEach { (prev, next) ->
            assertEquals(expectedTotal, prev.second)
            assertEquals(expectedTotal, next.second)
            assertTrue("Progress must advance monotonically: $prev -> $next", next.first >= prev.first)
        }
    }

    private inner class TestHarness(
        modelId: String,
        simulatedHttpLatencyMs: Long = 0L,
        onEmbedBatch: (suspend (List<String>) -> EmbeddingResult)? = null,
    ) {
        val transactionRunner = CountingTransactionRunner()
        val memoryDAO = FakeMemoryDAO(transactionRunner)
        val episodeDAO = FakeChatEpisodeDAO(transactionRunner)
        val embeddingCacheDAO = FakeEmbeddingCacheDAO(transactionRunner)
        val embeddingClient = FakeEmbeddingClient(
            modelId = modelId,
            simulatedLatencyMs = simulatedHttpLatencyMs,
            onEmbedBatch = onEmbedBatch,
        )
        val decodedEmbeddingCache = DecodedEmbeddingCache()
        val repository = MemoryRepository.createForTest(
            memoryDAO = memoryDAO,
            chatEpisodeDAO = episodeDAO,
            embeddingCacheDAO = embeddingCacheDAO,
            embeddingClient = embeddingClient,
            transactionRunner = transactionRunner,
            decodedEmbeddingCache = decodedEmbeddingCache,
        )

        val totalWriteTransactions: Int
            get() = transactionRunner.transactionCount +
                memoryDAO.standaloneWriteCount +
                episodeDAO.standaloneWriteCount +
                embeddingCacheDAO.standaloneWriteCount

        fun seedMemory(id: Int, content: String, embedding: String?, modelId: String?) {
            memoryDAO.seed(
                MemoryEntity(
                    id = id,
                    assistantId = assistantId,
                    content = content,
                    embedding = embedding,
                    embeddingModelId = modelId,
                    type = MemoryType.CORE,
                ),
            )
        }

        fun seedEpisode(id: Int, content: String, embedding: String?, modelId: String?) {
            episodeDAO.seed(
                ChatEpisodeEntity(
                    id = id,
                    assistantId = assistantId,
                    content = content,
                    embedding = embedding,
                    embeddingModelId = modelId,
                    startTime = 1_000L + id,
                    endTime = 2_000L + id,
                    lastAccessedAt = 2_000L + id,
                ),
            )
        }

        fun seedCache(memoryId: Int, memoryType: Int, modelId: String, vector: List<Float>) {
            embeddingCacheDAO.seed(
                EmbeddingCacheEntity(
                    memoryId = memoryId,
                    memoryType = memoryType,
                    modelId = modelId,
                    embedding = JsonInstant.encodeToString(vector),
                ),
            )
        }
    }

    private class CountingTransactionRunner : DatabaseTransactionRunner {
        var transactionCount = 0
            private set
        var inTransaction = false
            private set

        override suspend fun <T> runInTransaction(block: suspend () -> T): T {
            transactionCount++
            val previous = inTransaction
            inTransaction = true
            return try {
                block()
            } finally {
                inTransaction = previous
            }
        }
    }

    private class FakeEmbeddingClient(
        private val modelId: String,
        private val simulatedLatencyMs: Long = 0L,
        private val onEmbedBatch: (suspend (List<String>) -> EmbeddingResult)? = null,
    ) : MemoryEmbeddingClient {
        var httpCallCount = 0
            private set
        val batchSizes = mutableListOf<Int>()

        override fun getEmbeddingModelId(assistantId: String?): String = modelId

        override suspend fun embedBatch(
            texts: List<String>,
            assistantId: String?,
            source: AIRequestSource,
            timeoutPolicy: EmbeddingTimeoutPolicy,
        ): EmbeddingResult {
            httpCallCount++
            batchSizes.add(texts.size)
            if (simulatedLatencyMs > 0L) {
                delay(simulatedLatencyMs)
            }
            onEmbedBatch?.let { return it(texts) }
            return EmbeddingResult(
                embeddings = texts.mapIndexed { idx, text -> listOf((idx + 1).toFloat(), text.length.toFloat()) },
                modelId = modelId,
            )
        }
    }

    private class FakeMemoryDAO(
        private val txRunner: CountingTransactionRunner,
    ) : MemoryDAO {
        private val store = LinkedHashMap<Int, MemoryEntity>()
        var standaloneWriteCount = 0
            private set

        fun seed(entity: MemoryEntity) {
            store[entity.id] = entity
        }

        fun replaceDirectly(entity: MemoryEntity) {
            store[entity.id] = entity
        }

        fun all(): List<MemoryEntity> = store.values.toList()

        override suspend fun getMemoriesOfAssistant(assistantId: String): List<MemoryEntity> =
            store.values.filter { it.assistantId == assistantId }

        override suspend fun getMemoryById(id: Int): MemoryEntity? = store[id]

        override suspend fun updateMemory(memory: MemoryEntity) {
            if (!txRunner.inTransaction) standaloneWriteCount++
            store[memory.id] = memory
        }

        override suspend fun updateEmbeddingIfContentMatches(
            id: Int,
            expectedContent: String,
            expectedModelId: String?,
            embedding: String,
            modelId: String,
        ): Int {
            if (!txRunner.inTransaction) standaloneWriteCount++
            val current = store[id] ?: return 0
            if (current.content != expectedContent || current.embeddingModelId != expectedModelId) {
                return 0
            }
            store[id] = current.copy(embedding = embedding, embeddingModelId = modelId)
            return 1
        }

        override suspend fun getMemoryRetrievalRows(assistantId: String, includeCore: Boolean, includeEpisodes: Boolean, projectId: String?, readExternal: Boolean): List<MemoryRetrievalRow> = throw UnsupportedOperationException()
        override suspend fun getMemoriesInRetrievalScope(assistantId: String, projectId: String?, readExternal: Boolean): List<MemoryEntity> = throw UnsupportedOperationException()
        override suspend fun getExposedMemoriesOfAssistant(assistantId: String): List<MemoryEntity> = throw UnsupportedOperationException()
        override suspend fun getMemoriesOfProject(assistantId: String, projectId: String): List<MemoryEntity> = throw UnsupportedOperationException()
        override suspend fun getExposedMemoryById(id: Int): MemoryEntity? = throw UnsupportedOperationException()
        override fun getMemoriesOfAssistantFlow(assistantId: String): Flow<List<MemoryEntity>> = throw UnsupportedOperationException()
        override suspend fun getPinnedMemoriesOfAssistant(assistantId: String): List<MemoryEntity> = throw UnsupportedOperationException()
        override suspend fun getRecentMemoriesOfAssistant(assistantId: String, limit: Int): List<MemoryEntity> = throw UnsupportedOperationException()
        override fun getRecentMemoriesOfAssistantFlow(assistantId: String, limit: Int): Flow<List<MemoryEntity>> = throw UnsupportedOperationException()
        override fun getAssistantMemoriesPaging(assistantId: String, memoryType: Int, searchQuery: String, sortOrder: Int, episodeContentPreviewLimit: Int, projectFilterMode: Int, filterProjectId: String?): PagingSource<Int, AssistantMemoryPagingRow> = throw UnsupportedOperationException()
        override fun getFilteredMemoryStatsFlow(assistantId: String, projectFilterMode: Int, filterProjectId: String?): Flow<AssistantMemoryStatsRow> = throw UnsupportedOperationException()
        override fun getAssistantMemoryStatsFlow(assistantId: String): Flow<AssistantMemoryStatsRow> = throw UnsupportedOperationException()
        override fun getPendingEmbeddingCountFlow(assistantId: String): Flow<Int> = throw UnsupportedOperationException()
        override suspend fun getPendingEmbeddingCount(assistantId: String, modelId: String, includeCore: Boolean, includeEpisodes: Boolean): Int = throw UnsupportedOperationException()
        override fun getAverageMemoryContentLengthFlow(assistantId: String): Flow<Double?> = throw UnsupportedOperationException()
        override suspend fun getAllMemoriesSuspend(): List<MemoryEntity> = throw UnsupportedOperationException()
        override suspend fun insertMemory(memory: MemoryEntity): Long = throw UnsupportedOperationException()
        override suspend fun updateLastAccessedAt(ids: List<Int>, timestamp: Long) = throw UnsupportedOperationException()
        override suspend fun deleteMemory(id: Int) = throw UnsupportedOperationException()
        override suspend fun deleteMemoriesOfAssistant(assistantId: String) = throw UnsupportedOperationException()
        override suspend fun clearProjectId(projectId: String) = throw UnsupportedOperationException()
    }

    private class FakeChatEpisodeDAO(
        private val txRunner: CountingTransactionRunner,
    ) : ChatEpisodeDAO {
        private val store = LinkedHashMap<Int, ChatEpisodeEntity>()
        var standaloneWriteCount = 0
            private set

        fun seed(entity: ChatEpisodeEntity) {
            store[entity.id] = entity
        }

        fun all(): List<ChatEpisodeEntity> = store.values.toList()

        override suspend fun getEpisodesOfAssistant(assistantId: String): List<ChatEpisodeEntity> =
            store.values.filter { it.assistantId == assistantId }

        override suspend fun insertEpisode(episode: ChatEpisodeEntity): Long {
            if (!txRunner.inTransaction) standaloneWriteCount++
            store[episode.id] = episode
            return episode.id.toLong()
        }

        override suspend fun updateEmbeddingIfContentMatches(
            id: Int,
            expectedContent: String,
            expectedModelId: String?,
            embedding: String,
            modelId: String,
        ): Int {
            if (!txRunner.inTransaction) standaloneWriteCount++
            val current = store[id] ?: return 0
            if (current.content != expectedContent || current.embeddingModelId != expectedModelId) {
                return 0
            }
            store[id] = current.copy(embedding = embedding, embeddingModelId = modelId)
            return 1
        }

        override suspend fun getEpisodesInRetrievalScope(assistantId: String, projectId: String?, readExternal: Boolean): List<ChatEpisodeEntity> = throw UnsupportedOperationException()
        override suspend fun getExposedEpisodesOfAssistant(assistantId: String): List<ChatEpisodeEntity> = throw UnsupportedOperationException()
        override suspend fun getEpisodesOfProject(assistantId: String, projectId: String): List<ChatEpisodeEntity> = throw UnsupportedOperationException()
        override suspend fun getExposedEpisodeById(id: Int): ChatEpisodeEntity? = throw UnsupportedOperationException()
        override suspend fun getRecentEpisodesOfAssistant(assistantId: String, limit: Int): List<ChatEpisodeEntity> = throw UnsupportedOperationException()
        override fun getEpisodesOfAssistantFlow(assistantId: String): Flow<List<ChatEpisodeEntity>> = throw UnsupportedOperationException()
        override fun getEpisodesForUiFlow(assistantId: String, limit: Int, contentPreviewLimit: Int): Flow<List<ChatEpisodeUiEntity>> = throw UnsupportedOperationException()
        override fun getEpisodeOverviewStatsFlow(assistantId: String): Flow<ChatEpisodeOverviewStats> = throw UnsupportedOperationException()
        override suspend fun updateLastAccessedAt(ids: List<Int>, timestamp: Long) = throw UnsupportedOperationException()
        override suspend fun deleteEpisode(id: Int) = throw UnsupportedOperationException()
        override suspend fun deleteEpisodesByIds(ids: List<Int>) = throw UnsupportedOperationException()
        override suspend fun deleteEpisodesOfAssistant(assistantId: String) = throw UnsupportedOperationException()
        override suspend fun deleteEpisodeByTimeRange(assistantId: String, startTime: Long, endTime: Long) = throw UnsupportedOperationException()
        override suspend fun getEpisodesByTimeRange(assistantId: String, startTime: Long, endTime: Long): List<ChatEpisodeEntity> = throw UnsupportedOperationException()
        override suspend fun getCount(): Int = throw UnsupportedOperationException()
        override fun getCountFlow(): Flow<Int> = throw UnsupportedOperationException()
        override suspend fun deleteEpisodeByConversationId(conversationId: String): Int = throw UnsupportedOperationException()
        override suspend fun getEpisodeByConversationId(conversationId: String): ChatEpisodeEntity? = throw UnsupportedOperationException()
        override suspend fun getEpisodesByConversationId(conversationId: String): List<ChatEpisodeEntity> = throw UnsupportedOperationException()
        override suspend fun getEpisodeByConversationIdAndAssistantId(conversationId: String, assistantId: String): ChatEpisodeEntity? = throw UnsupportedOperationException()
        override suspend fun getEpisodesEndingBefore(cutoffMillis: Long): List<ChatEpisodeEntity> = throw UnsupportedOperationException()
        override suspend fun getEpisodeById(id: Int): ChatEpisodeEntity? = store[id]
        override suspend fun clearProjectId(projectId: String) = throw UnsupportedOperationException()
    }

    private class FakeEmbeddingCacheDAO(
        private val txRunner: CountingTransactionRunner,
    ) : EmbeddingCacheDAO {
        private val store = LinkedHashMap<Triple<Int, Int, String>, EmbeddingCacheEntity>()
        var insertEmbeddingCalls = 0
            private set
        var insertEmbeddingsCalls = 0
            private set
        var standaloneWriteCount = 0
            private set

        fun seed(entity: EmbeddingCacheEntity) {
            store[Triple(entity.memoryId, entity.memoryType, entity.modelId)] = entity
        }

        fun size(): Int = store.size

        override suspend fun getEmbedding(memoryId: Int, memoryType: Int, modelId: String): EmbeddingCacheEntity? =
            store[Triple(memoryId, memoryType, modelId)]

        override suspend fun getEmbeddings(memoryIds: List<Int>, memoryType: Int, modelId: String): List<EmbeddingCacheEntity> =
            memoryIds.mapNotNull { store[Triple(it, memoryType, modelId)] }

        override suspend fun insertEmbedding(embedding: EmbeddingCacheEntity) {
            if (!txRunner.inTransaction) standaloneWriteCount++
            insertEmbeddingCalls++
            store[Triple(embedding.memoryId, embedding.memoryType, embedding.modelId)] = embedding
        }

        override suspend fun insertEmbeddings(embeddings: List<EmbeddingCacheEntity>) {
            if (!txRunner.inTransaction) standaloneWriteCount++
            insertEmbeddingsCalls++
            embeddings.forEach { embedding ->
                store[Triple(embedding.memoryId, embedding.memoryType, embedding.modelId)] = embedding
            }
        }

        override suspend fun hasEmbedding(memoryId: Int, memoryType: Int, modelId: String): Boolean = throw UnsupportedOperationException()
        override suspend fun getEmbeddingsByModel(modelId: String): List<EmbeddingCacheEntity> = throw UnsupportedOperationException()
        override suspend fun deleteByModelId(modelId: String) = throw UnsupportedOperationException()
        override suspend fun deleteByMemoryId(memoryId: Int, memoryType: Int) = throw UnsupportedOperationException()
        override suspend fun deleteByMemoryIds(memoryType: Int, memoryIds: List<Int>) = throw UnsupportedOperationException()
        override suspend fun countEmbeddingsByModel(modelId: String): Int = throw UnsupportedOperationException()
        override suspend fun getAllEmbeddings(): List<EmbeddingCacheEntity> = throw UnsupportedOperationException()
    }
}
