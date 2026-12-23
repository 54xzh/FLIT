package me.rerere.rikkahub.data.repository

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.rag.DecodedEmbeddingCache
import me.rerere.rikkahub.data.ai.rag.EmbeddingService
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.entity.ChatEpisodeEntity
import me.rerere.rikkahub.data.db.entity.EmbeddingCacheEntity
import me.rerere.rikkahub.data.db.entity.MemoryEntity
import me.rerere.rikkahub.data.db.entity.MemorySummaryChangeType
import me.rerere.rikkahub.data.db.entity.MemorySummaryVersionEntity
import me.rerere.rikkahub.data.db.entity.MemoryType
import me.rerere.rikkahub.data.db.entity.ProjectEntity
import me.rerere.rikkahub.data.model.AssistantMemory
import me.rerere.rikkahub.service.MemoryEmbeddingBackfillScheduler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MemoryDaoProjectionParityAndBenchmarkTest {

    private lateinit var context: Context
    private lateinit var database: AppDatabase
    private lateinit var memoryRepository: MemoryRepository
    private lateinit var summaryRepository: MemorySummaryRepository
    private val executedSql = CopyOnWriteArrayList<String>()

    companion object {
        private const val ASSISTANT_ID = "assistant-bench-1"
        private const val EXPOSED_PROJECT_ID = "project-exposed-1"
        private const val PRIVATE_PROJECT_ID = "project-private-1"
        private const val BASE_TIMESTAMP = 1_700_000_000_000L

        /** Generates a realistic 1,536-float JSON array (~16 KB). */
        private fun realisticEmbeddingJson(seed: Int): String = buildString(17_000) {
            append('[')
            for (i in 0 until 1536) {
                if (i > 0) append(',')
                val value = ((seed * 31 + i * 17) % 1000) / 1000.0f - 0.5f
                append(String.format(java.util.Locale.US, "%.6f", value))
            }
            append(']')
        }

        private fun allocateUnusedEmbeddingService(): EmbeddingService {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val field = unsafeClass.getDeclaredField("theUnsafe")
            field.isAccessible = true
            val unsafe = field.get(null)
            val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
            return allocateInstance.invoke(unsafe, EmbeddingService::class.java) as EmbeddingService
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        executedSql.clear()
        val directExecutor = Executor { runnable -> runnable.run() }
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(directExecutor)
            .setTransactionExecutor(directExecutor)
            .setQueryCallback(
                RoomDatabase.QueryCallback { sqlQuery, _ ->
                    executedSql.add(sqlQuery)
                },
                directExecutor,
            )
            .build()

        memoryRepository = MemoryRepository(
            memoryDAO = database.memoryDao(),
            chatEpisodeDAO = database.chatEpisodeDao(),
            embeddingService = allocateUnusedEmbeddingService(),
            embeddingCacheDAO = database.embeddingCacheDao(),
            embeddingBackfillScheduler = MemoryEmbeddingBackfillScheduler(context),
            database = database,
            appScope = AppScope(),
            keywordTokenizer = KeywordMemoryTokenizer(),
            memorySummaryRepository = null,
            decodedEmbeddingCache = DecodedEmbeddingCache(),
        )
        summaryRepository = MemorySummaryRepository(
            summaryDao = database.memorySummaryDao(),
            memoryDao = database.memoryDao(),
            episodeDao = database.chatEpisodeDao(),
            database = database,
            scheduler = MemorySummaryScheduler(context),
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun seedDataset(memoryCount: Int, episodeCount: Int, embeddingPayload: String) {
        database.projectDao().insertProject(
            ProjectEntity(
                id = EXPOSED_PROJECT_ID,
                assistantId = ASSISTANT_ID,
                name = "Exposed Project",
                exposeToExternal = true,
                enableMemorySummary = true,
            )
        )
        database.projectDao().insertProject(
            ProjectEntity(
                id = PRIVATE_PROJECT_ID,
                assistantId = ASSISTANT_ID,
                name = "Private Project",
                exposeToExternal = false,
                enableMemorySummary = true,
            )
        )

        val memoryDao = database.memoryDao()
        for (i in 1..memoryCount) {
            val projectId = when {
                i % 5 == 0 -> PRIVATE_PROJECT_ID
                i % 3 == 0 -> EXPOSED_PROJECT_ID
                else -> null
            }
            val embedding = when {
                i % 7 == 0 -> null
                i % 19 == 0 -> ""
                else -> embeddingPayload
            }
            val modelId = if (embedding.isNullOrEmpty()) null else "text-embedding-3-small"
            val createdAt = BASE_TIMESTAMP + i * 1_000L
            val updatedAt = if (i % 4 == 0) createdAt + 500_000L else null
            val content = if (i % 53 == 0) "   " else "Core memory #$i for assistant"
            memoryDao.insertMemory(
                MemoryEntity(
                    assistantId = ASSISTANT_ID,
                    content = content,
                    embedding = embedding,
                    embeddingModelId = modelId,
                    type = MemoryType.CORE,
                    pinned = i % 10 == 0,
                    lastAccessedAt = createdAt,
                    createdAt = createdAt,
                    updatedAt = updatedAt,
                    projectId = projectId,
                )
            )
        }

        val episodeDao = database.chatEpisodeDao()
        for (i in 1..episodeCount) {
            val projectId = when {
                i % 5 == 0 -> PRIVATE_PROJECT_ID
                i % 3 == 0 -> EXPOSED_PROJECT_ID
                else -> null
            }
            val embedding = when {
                i % 7 == 0 -> null
                i % 19 == 0 -> ""
                else -> embeddingPayload
            }
            val modelId = if (embedding.isNullOrEmpty()) null else "text-embedding-3-small"
            val startTime = BASE_TIMESTAMP + i * 1_000L
            val endTime = startTime + 60_000L
            val updatedAt = if (i % 4 == 0) endTime + 500_000L else null
            val content = if (i % 53 == 0) "" else "Episode #$i summary content"
            episodeDao.insertEpisode(
                ChatEpisodeEntity(
                    assistantId = ASSISTANT_ID,
                    content = content,
                    embedding = embedding,
                    embeddingModelId = modelId,
                    startTime = startTime,
                    endTime = endTime,
                    lastAccessedAt = endTime,
                    significance = (i % 10) + 1,
                    conversationId = "conv-$i",
                    updatedAt = updatedAt,
                    projectId = projectId,
                )
            )
        }
    }

    @Test
    fun `1000 row dataset maintains exact parity between lightweight projections and legacy full entity queries`() = runBlocking {
        val embedding = realisticEmbeddingJson(seed = 42)
        assertTrue("Expected realistic ~16KB embedding payload", embedding.length > 14_000)
        seedDataset(memoryCount = 1_000, episodeCount = 1_000, embeddingPayload = embedding)

        val memoryDao = database.memoryDao()
        val episodeDao = database.chatEpisodeDao()

        // 1. getMemoriesOfAssistant & Flow
        val legacyMemories = memoryDao.getMemoriesOfAssistant(ASSISTANT_ID).map {
            AssistantMemory(
                id = it.id,
                content = it.content,
                type = it.type,
                hasEmbedding = it.embedding != null,
                embeddingModelId = it.embeddingModelId,
                timestamp = it.createdAt,
                pinned = it.pinned,
            )
        }
        assertEquals(legacyMemories, memoryRepository.getMemoriesOfAssistant(ASSISTANT_ID))
        assertEquals(legacyMemories, memoryRepository.getMemoriesOfAssistantFlow(ASSISTANT_ID).first())

        // 2. getCombinedMemoriesFlow
        val legacyEpisodes = episodeDao.getEpisodesOfAssistant(ASSISTANT_ID).map {
            AssistantMemory(
                id = -it.id,
                content = it.content,
                type = MemoryType.EPISODIC,
                hasEmbedding = it.embedding != null,
                embeddingModelId = it.embeddingModelId,
                timestamp = it.startTime,
                significance = it.significance,
            )
        }
        assertEquals(legacyMemories + legacyEpisodes, memoryRepository.getCombinedMemoriesFlow(ASSISTANT_ID).first())

        // 3. getMemoryPreviewFlow
        val legacyPreviewCore = memoryDao.getRecentMemoriesOfAssistantFlow(ASSISTANT_ID, 6).first().map {
            AssistantMemory(
                id = it.id,
                content = it.content,
                type = it.type,
                hasEmbedding = it.embedding != null,
                embeddingModelId = it.embeddingModelId,
                timestamp = it.createdAt,
                pinned = it.pinned,
            )
        }
        val legacyPreviewEp = episodeDao.getEpisodesForUiFlow(ASSISTANT_ID, 6, 240).first().map {
            AssistantMemory(
                id = -it.id,
                content = it.content,
                type = MemoryType.EPISODIC,
                hasEmbedding = it.hasEmbedding,
                embeddingModelId = it.embeddingModelId,
                timestamp = it.startTime,
                significance = it.significance,
            )
        }
        val expectedPreview = (legacyPreviewCore + legacyPreviewEp).sortedByDescending { it.timestamp }.take(12)
        assertEquals(expectedPreview, memoryRepository.getMemoryPreviewFlow(ASSISTANT_ID).first())

        // 4. getMemoriesInRetrievalScope & getPinnedMemoriesInRetrievalScope across all scope modes
        val scopes = listOf(
            Pair<String?, Boolean>(null, true),
            Pair<String?, Boolean>(PRIVATE_PROJECT_ID, true),
            Pair<String?, Boolean>(PRIVATE_PROJECT_ID, false),
            Pair<String?, Boolean>(EXPOSED_PROJECT_ID, false),
        )
        for ((projectId, readExternal) in scopes) {
            val legacyScopeRows = memoryDao.getMemoriesInRetrievalScope(ASSISTANT_ID, projectId, readExternal)
            val expectedScope = legacyScopeRows.let { list ->
                if (projectId == null) list else list.sortedByDescending { it.projectId == projectId }
            }.map { memory ->
                AssistantMemory(
                    id = memory.id,
                    content = memory.content,
                    type = memory.type,
                    hasEmbedding = memory.embedding != null,
                    embeddingModelId = memory.embeddingModelId,
                    timestamp = memory.createdAt,
                    pinned = memory.pinned,
                    projectId = memory.projectId,
                )
            }
            assertEquals(
                "Scope parity mismatch for projectId=$projectId readExternal=$readExternal",
                expectedScope,
                memoryRepository.getMemoriesInRetrievalScope(ASSISTANT_ID, projectId, readExternal),
            )

            val expectedPinnedScope = legacyScopeRows.filter { it.pinned }.map { memory ->
                AssistantMemory(
                    id = memory.id,
                    content = memory.content,
                    type = memory.type,
                    hasEmbedding = memory.embedding != null,
                    embeddingModelId = memory.embeddingModelId,
                    timestamp = memory.createdAt,
                    pinned = true,
                    projectId = memory.projectId,
                )
            }
            assertEquals(
                "Pinned scope parity mismatch for projectId=$projectId readExternal=$readExternal",
                expectedPinnedScope,
                memoryRepository.getPinnedMemoriesInRetrievalScope(ASSISTANT_ID, projectId, readExternal),
            )
        }

        // 5. getPinnedMemoriesOfAssistant
        val expectedPinned = memoryDao.getPinnedMemoriesOfAssistant(ASSISTANT_ID).map {
            AssistantMemory(
                id = it.id,
                content = it.content,
                type = it.type,
                hasEmbedding = it.embedding != null,
                embeddingModelId = it.embeddingModelId,
                timestamp = it.createdAt,
                pinned = it.pinned,
            )
        }
        assertEquals(expectedPinned, memoryRepository.getPinnedMemoriesOfAssistant(ASSISTANT_ID))

        // 6. getRecentCombinedMemories
        val legacyRecentCore = memoryDao.getRecentMemoriesOfAssistant(ASSISTANT_ID, 25).map {
            AssistantMemory(
                id = it.id,
                content = it.content,
                type = it.type,
                hasEmbedding = it.embedding != null,
                embeddingModelId = it.embeddingModelId,
                timestamp = it.createdAt,
                pinned = it.pinned,
            )
        }
        val legacyRecentEpisodes = episodeDao.getRecentEpisodesOfAssistant(ASSISTANT_ID, 25).map { ep ->
            AssistantMemory(
                id = -ep.id,
                content = ep.content,
                type = MemoryType.EPISODIC,
                hasEmbedding = ep.embedding != null,
                embeddingModelId = ep.embeddingModelId,
                timestamp = maxOf(ep.endTime, ep.startTime),
                significance = ep.significance,
            )
        }
        val expectedRecent = (legacyRecentCore + legacyRecentEpisodes).sortedByDescending { it.timestamp }.take(25)
        assertEquals(expectedRecent, memoryRepository.getRecentCombinedMemories(ASSISTANT_ID, 25))

        // 7. Summary counts (Global & Project)
        val expectedGlobalCount =
            memoryDao.getExposedMemoriesOfAssistant(ASSISTANT_ID).size +
                episodeDao.getExposedEpisodesOfAssistant(ASSISTANT_ID).size
        assertEquals(expectedGlobalCount, summaryRepository.getCurrentMemoryCount(ASSISTANT_ID))
        assertEquals(expectedGlobalCount, summaryRepository.getCurrentMemoryCount(MemorySummaryTarget.Global(ASSISTANT_ID)))

        val projectTarget = MemorySummaryTarget.Project(ASSISTANT_ID, PRIVATE_PROJECT_ID)
        val expectedProjectCount =
            memoryDao.getMemoriesOfProject(ASSISTANT_ID, PRIVATE_PROJECT_ID).size +
                episodeDao.getEpisodesOfProject(ASSISTANT_ID, PRIVATE_PROJECT_ID).size
        assertEquals(expectedProjectCount, summaryRepository.getCurrentMemoryCount(projectTarget))

        // 8. Summary sources (Global & Project)
        val expectedGlobalSources = buildList {
            memoryDao.getExposedMemoriesOfAssistant(ASSISTANT_ID).forEach { m ->
                add(
                    MemorySummarySource(
                        type = MemoryType.CORE,
                        id = m.id,
                        content = m.content,
                        timestamp = m.updatedAt ?: m.createdAt,
                        timestampLabel = if (m.updatedAt != null) "Updated" else "Created",
                    )
                )
            }
            episodeDao.getExposedEpisodesOfAssistant(ASSISTANT_ID).forEach { e ->
                add(
                    MemorySummarySource(
                        type = MemoryType.EPISODIC,
                        id = e.id,
                        content = e.content,
                        timestamp = e.updatedAt ?: e.endTime,
                        timestampLabel = if (e.updatedAt != null) "Updated" else "Ended",
                    )
                )
            }
        }.filter { it.content.isNotBlank() }.sortedBy { it.timestamp }
        assertEquals(expectedGlobalSources, summaryRepository.getAllSources(ASSISTANT_ID))

        val expectedProjectSources = buildList {
            memoryDao.getMemoriesOfProject(ASSISTANT_ID, PRIVATE_PROJECT_ID).forEach { m ->
                add(
                    MemorySummarySource(
                        type = MemoryType.CORE,
                        id = m.id,
                        content = m.content,
                        timestamp = m.updatedAt ?: m.createdAt,
                        timestampLabel = if (m.updatedAt != null) "Updated" else "Created",
                    )
                )
            }
            episodeDao.getEpisodesOfProject(ASSISTANT_ID, PRIVATE_PROJECT_ID).forEach { e ->
                add(
                    MemorySummarySource(
                        type = MemoryType.EPISODIC,
                        id = e.id,
                        content = e.content,
                        timestamp = e.updatedAt ?: e.endTime,
                        timestampLabel = if (e.updatedAt != null) "Updated" else "Ended",
                    )
                )
            }
        }.filter { it.content.isNotBlank() }.sortedBy { it.timestamp }
        assertEquals(expectedProjectSources, summaryRepository.getAllSources(projectTarget))

        // 9. resyncPendingChanges (Global & Project) with a mid-dataset cutoff
        val cutoff = BASE_TIMESTAMP + 500_000L
        val versionId = database.memorySummaryDao().insertVersion(
            MemorySummaryVersionEntity(
                assistantId = ASSISTANT_ID,
                content = "Active summary",
                generatedAt = cutoff,
                updateMode = 0,
                sourceChangeCount = 10,
            )
        )
        database.memorySummaryDao().upsertState(
            me.rerere.rikkahub.data.db.entity.MemorySummaryStateEntity(
                assistantId = ASSISTANT_ID,
                activeVersionId = versionId,
                requiresFullUpdate = false,
                revision = 1,
            )
        )
        summaryRepository.resyncPendingChanges(ASSISTANT_ID)
        val actualChanges = database.memorySummaryDao().getChanges(ASSISTANT_ID)
            .associate { (it.memoryType to it.memoryId) to (it.changeType to it.changedAt) }

        val expectedChanges = buildMap {
            memoryDao.getExposedMemoriesOfAssistant(ASSISTANT_ID).forEach { m ->
                val ts = m.updatedAt ?: m.createdAt
                if (ts > cutoff) {
                    val ct = if (m.createdAt > cutoff) MemorySummaryChangeType.ADDED else MemorySummaryChangeType.UPDATED
                    put(MemoryType.CORE to m.id, ct to ts)
                }
            }
            episodeDao.getExposedEpisodesOfAssistant(ASSISTANT_ID).forEach { e ->
                val ts = e.updatedAt ?: e.endTime
                if (ts > cutoff) {
                    val ct = if (e.endTime > cutoff) MemorySummaryChangeType.ADDED else MemorySummaryChangeType.UPDATED
                    put(MemoryType.EPISODIC to e.id, ct to ts)
                }
            }
        }
        assertEquals(expectedChanges, actualChanges)

        // 10. ID-only queries parity
        assertEquals(
            memoryDao.getMemoriesOfAssistant(ASSISTANT_ID).map { it.id },
            memoryDao.getMemoryIdsOfAssistant(ASSISTANT_ID),
        )
        assertEquals(
            episodeDao.getEpisodesOfAssistant(ASSISTANT_ID).map { it.id },
            episodeDao.getEpisodeIdsOfAssistant(ASSISTANT_ID),
        )
    }

    @Test
    fun `hot paths never execute SELECT star or load large embedding payloads`() = runBlocking {
        // Insert rows with huge 1 MB embedding blobs so any accidental embedding read causes massive allocation.
        val hugeEmbedding = "[" + "0.123456,".repeat(120_000) + "0.0]"
        assertTrue("Expected > 1MB embedding blob", hugeEmbedding.length > 1_000_000)
        seedDataset(memoryCount = 12, episodeCount = 12, embeddingPayload = hugeEmbedding)

        // Seed cache entry to verify deleteMemoriesOfAssistant clears it via ID-only query
        val seededMemoryIds = database.memoryDao().getMemoryIdsOfAssistant(ASSISTANT_ID)
        database.embeddingCacheDao().insertEmbedding(
            EmbeddingCacheEntity(
                memoryId = seededMemoryIds.first(),
                memoryType = MemoryType.CORE,
                modelId = "text-embedding-3-small",
                embedding = "[0.1,0.2]",
            )
        )

        executedSql.clear()
        val allocBefore = currentThreadAllocatedBytes()

        val globalCount = summaryRepository.getCurrentMemoryCount(ASSISTANT_ID)
        val projectTarget = MemorySummaryTarget.Project(ASSISTANT_ID, PRIVATE_PROJECT_ID)
        val projectCount = summaryRepository.getCurrentMemoryCount(projectTarget)
        val scopeMemories = memoryRepository.getMemoriesInRetrievalScope(ASSISTANT_ID, PRIVATE_PROJECT_ID, true)
        val pinnedScopeMemories = memoryRepository.getPinnedMemoriesInRetrievalScope(ASSISTANT_ID, PRIVATE_PROJECT_ID, true)
        val assistantMemories = memoryRepository.getMemoriesOfAssistant(ASSISTANT_ID)
        val assistantMemoriesFlow = memoryRepository.getMemoriesOfAssistantFlow(ASSISTANT_ID).first()
        val combinedFlow = memoryRepository.getCombinedMemoriesFlow(ASSISTANT_ID).first()
        val previewFlow = memoryRepository.getMemoryPreviewFlow(ASSISTANT_ID).first()
        val pinnedMemories = memoryRepository.getPinnedMemoriesOfAssistant(ASSISTANT_ID)
        val recentCombined = memoryRepository.getRecentCombinedMemories(ASSISTANT_ID, 10)
        val globalSources = summaryRepository.getAllSources(ASSISTANT_ID)
        val projectSources = summaryRepository.getAllSources(projectTarget)
        summaryRepository.resyncPendingChanges(ASSISTANT_ID)
        summaryRepository.resyncPendingChanges(projectTarget)
        memoryRepository.deleteMemoriesOfAssistant(ASSISTANT_ID)

        val allocDelta = currentThreadAllocatedBytes() - allocBefore

        assertTrue(globalCount > 0)
        assertTrue(projectCount > 0)
        assertTrue(scopeMemories.isNotEmpty())
        assertTrue(pinnedScopeMemories.isNotEmpty())
        assertEquals(12, assistantMemories.size)
        assertEquals(12, assistantMemoriesFlow.size)
        assertEquals(24, combinedFlow.size)
        assertTrue(previewFlow.isNotEmpty())
        assertTrue(pinnedMemories.isNotEmpty())
        assertEquals(10, recentCombined.size)
        assertTrue(globalSources.isNotEmpty())
        assertTrue(projectSources.isNotEmpty())
        assertEquals(0, database.memoryDao().getMemoryIdsOfAssistant(ASSISTANT_ID).size)
        assertEquals(0, database.chatEpisodeDao().getEpisodeIdsOfAssistant(ASSISTANT_ID).size)
        assertFalse(
            database.embeddingCacheDao().hasEmbedding(
                seededMemoryIds.first(),
                MemoryType.CORE,
                "text-embedding-3-small",
            )
        )

        val memoryAndEpisodeSelects = executedSql.filter { sql ->
            val lower = sql.lowercase()
            lower.trimStart().startsWith("select") &&
                (lower.contains("memoryentity") || lower.contains("chatepisodeentity"))
        }
        assertTrue("Expected SQL queries against memoryentity/chatepisodeentity", memoryAndEpisodeSelects.isNotEmpty())

        for (sql in memoryAndEpisodeSelects) {
            val normalized = sql.replace(Regex("\\s+"), " ").trim().lowercase()
            assertFalse(
                "Hot-path query must not use SELECT *: $sql",
                normalized.contains("select *"),
            )
            // Ensure 'embedding' only ever appears inside 'embedding is not null' or 'embedding_model_id'
            val withoutSafeUsages = normalized
                .replace("embedding is not null", "")
                .replace("embedding_model_id", "")
                .replace("hasembedding", "")
            assertFalse(
                "Hot-path query must not select raw embedding column: $sql",
                Regex("\\bembedding\\b").containsMatchIn(withoutSafeUsages),
            )
        }

        // Total 24 rows * >1 MB = >24 MB of embedding payloads. Without reading embeddings, total allocation
        // across all 15 hot-path calls stays well below a single 10 MB ceiling.
        if (allocBefore >= 0) {
            assertTrue(
                "Expected bounded heap allocation without loading >24 MB of embedding blobs, actual=${allocDelta} bytes",
                allocDelta < 10L * 1024L * 1024L,
            )
        }
    }

    @Test
    fun `benchmark 1000 row dataset before and after latency and heap allocations`() = runBlocking {
        val embedding = realisticEmbeddingJson(seed = 99)
        seedDataset(memoryCount = 1_000, episodeCount = 1_000, embeddingPayload = embedding)

        val memoryDao = database.memoryDao()
        val episodeDao = database.chatEpisodeDao()
        val projectTarget = MemorySummaryTarget.Project(ASSISTANT_ID, PRIVATE_PROJECT_ID)

        data class BenchRow(
            val name: String,
            val beforeMedianMs: Double,
            val afterMedianMs: Double,
            val beforeMedianKb: Long,
            val afterMedianKb: Long,
        )

        suspend fun measure(
            name: String,
            beforeBlock: suspend () -> Unit,
            afterBlock: suspend () -> Unit,
        ): BenchRow {
            // Warmup
            beforeBlock()
            afterBlock()

            val iterations = 5
            val beforeTimes = LongArray(iterations)
            val afterTimes = LongArray(iterations)
            val beforeAllocs = LongArray(iterations)
            val afterAllocs = LongArray(iterations)

            for (i in 0 until iterations) {
                val bAllocStart = currentThreadAllocatedBytes()
                val bStart = System.nanoTime()
                beforeBlock()
                beforeTimes[i] = System.nanoTime() - bStart
                beforeAllocs[i] = (currentThreadAllocatedBytes() - bAllocStart).coerceAtLeast(0L)

                val aAllocStart = currentThreadAllocatedBytes()
                val aStart = System.nanoTime()
                afterBlock()
                afterTimes[i] = System.nanoTime() - aStart
                afterAllocs[i] = (currentThreadAllocatedBytes() - aAllocStart).coerceAtLeast(0L)
            }

            beforeTimes.sort()
            afterTimes.sort()
            beforeAllocs.sort()
            afterAllocs.sort()
            val mid = iterations / 2
            return BenchRow(
                name = name,
                beforeMedianMs = beforeTimes[mid] / 1_000_000.0,
                afterMedianMs = afterTimes[mid] / 1_000_000.0,
                beforeMedianKb = beforeAllocs[mid] / 1024L,
                afterMedianKb = afterAllocs[mid] / 1024L,
            )
        }

        val results = listOf(
            measure(
                name = "getMemoriesInRetrievalScope",
                beforeBlock = {
                    memoryDao.getMemoriesInRetrievalScope(ASSISTANT_ID, PRIVATE_PROJECT_ID, true)
                        .sortedByDescending { it.projectId == PRIVATE_PROJECT_ID }
                        .map { AssistantMemory(it.id, it.content, it.type, it.embedding != null, it.embeddingModelId, it.createdAt, pinned = it.pinned, projectId = it.projectId) }
                },
                afterBlock = {
                    memoryRepository.getMemoriesInRetrievalScope(ASSISTANT_ID, PRIVATE_PROJECT_ID, true)
                },
            ),
            measure(
                name = "getPinnedMemoriesInRetrievalScope",
                beforeBlock = {
                    memoryDao.getMemoriesInRetrievalScope(ASSISTANT_ID, PRIVATE_PROJECT_ID, true)
                        .asSequence().filter { it.pinned }
                        .map { AssistantMemory(it.id, it.content, it.type, it.embedding != null, it.embeddingModelId, it.createdAt, pinned = true, projectId = it.projectId) }
                        .toList()
                },
                afterBlock = {
                    memoryRepository.getPinnedMemoriesInRetrievalScope(ASSISTANT_ID, PRIVATE_PROJECT_ID, true)
                },
            ),
            measure(
                name = "getMemoriesOfAssistant",
                beforeBlock = {
                    memoryDao.getMemoriesOfAssistant(ASSISTANT_ID)
                        .map { AssistantMemory(it.id, it.content, it.type, it.embedding != null, it.embeddingModelId, it.createdAt, pinned = it.pinned) }
                },
                afterBlock = {
                    memoryRepository.getMemoriesOfAssistant(ASSISTANT_ID)
                },
            ),
            measure(
                name = "getPinnedMemoriesOfAssistant",
                beforeBlock = {
                    memoryDao.getPinnedMemoriesOfAssistant(ASSISTANT_ID)
                        .map { AssistantMemory(it.id, it.content, it.type, it.embedding != null, it.embeddingModelId, it.createdAt, pinned = it.pinned) }
                },
                afterBlock = {
                    memoryRepository.getPinnedMemoriesOfAssistant(ASSISTANT_ID)
                },
            ),
            measure(
                name = "getRecentCombinedMemories(20)",
                beforeBlock = {
                    val c = memoryDao.getRecentMemoriesOfAssistant(ASSISTANT_ID, 20).map {
                        AssistantMemory(it.id, it.content, it.type, it.embedding != null, it.embeddingModelId, it.createdAt, pinned = it.pinned)
                    }
                    val e = episodeDao.getRecentEpisodesOfAssistant(ASSISTANT_ID, 20).map {
                        AssistantMemory(-it.id, it.content, MemoryType.EPISODIC, it.embedding != null, it.embeddingModelId, maxOf(it.endTime, it.startTime), it.significance)
                    }
                    (c + e).sortedByDescending { it.timestamp }.take(20)
                },
                afterBlock = {
                    memoryRepository.getRecentCombinedMemories(ASSISTANT_ID, 20)
                },
            ),
            measure(
                name = "getCurrentMemoryCount(Global)",
                beforeBlock = {
                    memoryDao.getExposedMemoriesOfAssistant(ASSISTANT_ID).size +
                        episodeDao.getExposedEpisodesOfAssistant(ASSISTANT_ID).size
                },
                afterBlock = {
                    summaryRepository.getCurrentMemoryCount(ASSISTANT_ID)
                },
            ),
            measure(
                name = "getCurrentMemoryCount(Project)",
                beforeBlock = {
                    memoryDao.getMemoriesOfProject(ASSISTANT_ID, PRIVATE_PROJECT_ID).size +
                        episodeDao.getEpisodesOfProject(ASSISTANT_ID, PRIVATE_PROJECT_ID).size
                },
                afterBlock = {
                    summaryRepository.getCurrentMemoryCount(projectTarget)
                },
            ),
            measure(
                name = "getAllSources(Global)",
                beforeBlock = {
                    buildList {
                        memoryDao.getExposedMemoriesOfAssistant(ASSISTANT_ID).forEach { m ->
                            add(MemorySummarySource(MemoryType.CORE, m.id, m.content, m.updatedAt ?: m.createdAt, if (m.updatedAt != null) "Updated" else "Created"))
                        }
                        episodeDao.getExposedEpisodesOfAssistant(ASSISTANT_ID).forEach { e ->
                            add(MemorySummarySource(MemoryType.EPISODIC, e.id, e.content, e.updatedAt ?: e.endTime, if (e.updatedAt != null) "Updated" else "Ended"))
                        }
                    }.filter { it.content.isNotBlank() }.sortedBy { it.timestamp }
                },
                afterBlock = {
                    summaryRepository.getAllSources(ASSISTANT_ID)
                },
            ),
            measure(
                name = "getAllSources(Project)",
                beforeBlock = {
                    buildList {
                        memoryDao.getMemoriesOfProject(ASSISTANT_ID, PRIVATE_PROJECT_ID).forEach { m ->
                            add(MemorySummarySource(MemoryType.CORE, m.id, m.content, m.updatedAt ?: m.createdAt, if (m.updatedAt != null) "Updated" else "Created"))
                        }
                        episodeDao.getEpisodesOfProject(ASSISTANT_ID, PRIVATE_PROJECT_ID).forEach { e ->
                            add(MemorySummarySource(MemoryType.EPISODIC, e.id, e.content, e.updatedAt ?: e.endTime, if (e.updatedAt != null) "Updated" else "Ended"))
                        }
                    }.filter { it.content.isNotBlank() }.sortedBy { it.timestamp }
                },
                afterBlock = {
                    summaryRepository.getAllSources(projectTarget)
                },
            ),
            measure(
                name = "resyncPendingChanges(Global)",
                beforeBlock = {
                    memoryDao.getExposedMemoriesOfAssistant(ASSISTANT_ID).forEach { it.updatedAt ?: it.createdAt }
                    episodeDao.getExposedEpisodesOfAssistant(ASSISTANT_ID).forEach { it.updatedAt ?: it.endTime }
                },
                afterBlock = {
                    memoryDao.getExposedMemorySyncMetadataOfAssistant(ASSISTANT_ID).forEach { it.updatedAt ?: it.createdAt }
                    episodeDao.getExposedEpisodeSyncMetadataOfAssistant(ASSISTANT_ID).forEach { it.updatedAt ?: it.endTime }
                },
            ),
            measure(
                name = "deleteMemoriesOfAssistant(ID fetch)",
                beforeBlock = {
                    memoryDao.getMemoriesOfAssistant(ASSISTANT_ID).map { it.id }
                    episodeDao.getEpisodesOfAssistant(ASSISTANT_ID).map { it.id }
                },
                afterBlock = {
                    memoryDao.getMemoryIdsOfAssistant(ASSISTANT_ID)
                    episodeDao.getEpisodeIdsOfAssistant(ASSISTANT_ID)
                },
            ),
        )

        println("=== BENCHMARK_RESULTS_START ===")
        println("| Operation | Before Median (ms) | After Median (ms) | Before Alloc (KB) | After Alloc (KB) |")
        println("|---|---:|---:|---:|---:|")
        for (row in results) {
            println(
                String.format(
                    java.util.Locale.US,
                    "| %s | %.2f | %.2f | %d | %d |",
                    row.name,
                    row.beforeMedianMs,
                    row.afterMedianMs,
                    row.beforeMedianKb,
                    row.afterMedianKb,
                )
            )
            if (currentThreadAllocatedBytes() >= 0) {
                assertTrue(
                    "Expected allocation reduction for ${row.name}: before=${row.beforeMedianKb}KB after=${row.afterMedianKb}KB",
                    row.afterMedianKb < row.beforeMedianKb,
                )
            }
        }
        println("=== BENCHMARK_RESULTS_END ===")
    }

    private fun currentThreadAllocatedBytes(): Long {
        return runCatching {
            val mgmtFactory = Class.forName("java.lang.management.ManagementFactory")
            val bean = mgmtFactory.getMethod("getThreadMXBean").invoke(null) ?: return -1L
            val sunThreadMxBean = Class.forName("com.sun.management.ThreadMXBean")
            if (!sunThreadMxBean.isInstance(bean)) return -1L
            val supported = sunThreadMxBean.getMethod("isThreadAllocatedMemorySupported").invoke(bean) as Boolean
            if (!supported) return -1L
            sunThreadMxBean.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
                .invoke(bean, Thread.currentThread().id) as Long
        }.getOrDefault(-1L)
    }
}
