package me.rerere.rikkahub.data.repository

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.AIRequestSource
import me.rerere.rikkahub.data.ai.rag.EmbeddingService
import me.rerere.rikkahub.data.ai.rag.EmbeddingTimeoutPolicy
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.MemoryDAO
import me.rerere.rikkahub.data.db.dao.PinnedMemoryRow
import me.rerere.rikkahub.data.db.entity.MemoryEntity
import me.rerere.rikkahub.data.db.entity.MemoryType
import me.rerere.rikkahub.data.db.entity.ProjectEntity
import me.rerere.rikkahub.data.model.AssistantMemory
import me.rerere.rikkahub.data.model.MemoryRetrievalMode
import me.rerere.rikkahub.service.MemoryEmbeddingBackfillScheduler
import me.rerere.rikkahub.service.combineRetrievedMemories
import me.rerere.rikkahub.service.resolveDynamicTurnMemories
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PinnedMemoryProjectionAndParallelRetrievalTest {
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var appScope: AppScope

    private val assistantId = "assistant-test-1"
    private val modelId = "embed-model-v1"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        appScope = AppScope()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `projected pinned SQL query filters pinned rows, computes hasEmbedding, orders by created_at and id, and preserves project visibility`() = runBlocking {
        db.projectDao().insertProject(
            ProjectEntity(
                id = "proj-target",
                assistantId = assistantId,
                name = "Target",
                exposeToExternal = false,
                readExternalMemory = true,
            )
        )
        db.projectDao().insertProject(
            ProjectEntity(
                id = "proj-exposed",
                assistantId = assistantId,
                name = "Exposed",
                exposeToExternal = true,
            )
        )
        db.projectDao().insertProject(
            ProjectEntity(
                id = "proj-private",
                assistantId = assistantId,
                name = "Private",
                exposeToExternal = false,
            )
        )

        val globalPinnedLater = db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "global pinned later",
                embedding = "[1.0, 0.0]",
                embeddingModelId = modelId,
                pinned = true,
                createdAt = 300L,
                projectId = null,
            )
        ).toInt()
        val globalPinnedEarlyTie1 = db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "global pinned tie 1",
                embedding = null,
                embeddingModelId = null,
                pinned = true,
                createdAt = 100L,
                projectId = null,
            )
        ).toInt()
        val globalPinnedEarlyTie2 = db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "global pinned tie 2",
                embedding = "[0.0, 1.0]",
                embeddingModelId = modelId,
                pinned = true,
                createdAt = 100L,
                projectId = null,
            )
        ).toInt()
        val targetPinned = db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "target pinned",
                embedding = "[0.5, 0.5]",
                embeddingModelId = modelId,
                pinned = true,
                createdAt = 200L,
                projectId = "proj-target",
            )
        ).toInt()
        val exposedPinned = db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "exposed pinned",
                embedding = null,
                embeddingModelId = null,
                pinned = true,
                createdAt = 250L,
                projectId = "proj-exposed",
            )
        ).toInt()
        // Private project pinned memory (must be excluded outside proj-private)
        db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "private pinned",
                embedding = "[1.0, 1.0]",
                embeddingModelId = modelId,
                pinned = true,
                createdAt = 50L,
                projectId = "proj-private",
            )
        )
        // Unpinned memory in scope (must never be returned)
        db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "unpinned global",
                embedding = "[1.0, 0.0]",
                embeddingModelId = modelId,
                pinned = false,
                createdAt = 10L,
                projectId = null,
            )
        )
        // Other assistant pinned memory (must never be returned)
        db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = "other-assistant",
                content = "other assistant pinned",
                embedding = "[1.0, 0.0]",
                embeddingModelId = modelId,
                pinned = true,
                createdAt = 10L,
                projectId = null,
            )
        )

        // 1. Global scope (projectId = null): global + exposed projects, ordered by created_at ASC, id ASC
        val globalRows = db.memoryDao().getPinnedMemoriesInRetrievalScope(
            assistantId = assistantId,
            projectId = null,
            readExternal = true,
        )
        assertEquals(
            listOf(globalPinnedEarlyTie1, globalPinnedEarlyTie2, exposedPinned, globalPinnedLater),
            globalRows.map { it.id },
        )
        assertEquals(listOf(false, true, false, true), globalRows.map { it.hasEmbedding })

        // 2. Project scope with readExternal = true: target + global + exposed (excludes private)
        val projectReadExternalRows = db.memoryDao().getPinnedMemoriesInRetrievalScope(
            assistantId = assistantId,
            projectId = "proj-target",
            readExternal = true,
        )
        assertEquals(
            listOf(globalPinnedEarlyTie1, globalPinnedEarlyTie2, targetPinned, exposedPinned, globalPinnedLater),
            projectReadExternalRows.map { it.id },
        )

        // 3. Project scope with readExternal = false: target project only
        val projectPrivateRows = db.memoryDao().getPinnedMemoriesInRetrievalScope(
            assistantId = assistantId,
            projectId = "proj-target",
            readExternal = false,
        )
        assertEquals(listOf(targetPinned), projectPrivateRows.map { it.id })
        assertTrue(projectPrivateRows.single().hasEmbedding)
    }

    @Test
    fun `getPinnedMemoriesInRetrievalScope calls only projected query and never invokes getMemoriesInRetrievalScope`() = runBlocking {
        val projectedRow = PinnedMemoryRow(
            id = 42,
            content = "User prefers Kotlin",
            type = MemoryType.CORE,
            hasEmbedding = true,
            embeddingModelId = modelId,
            createdAt = 1234L,
            projectId = "proj-1",
        )
        val projectedCalls = AtomicInteger(0)
        val fullScanCalls = AtomicInteger(0)
        val fakeDao = TrackingMemoryDAO(
            delegate = db.memoryDao(),
            onGetMemoriesInRetrievalScope = { _, _, _ ->
                fullScanCalls.incrementAndGet()
                throw AssertionError("getMemoriesInRetrievalScope must not be called for pinned lookup")
            },
            onGetPinnedMemoriesInRetrievalScope = { _, _, _ ->
                projectedCalls.incrementAndGet()
                listOf(projectedRow)
            },
        )
        val repo = createRepository(fakeDao, FakeEmbeddingService(appScope = appScope))

        val pinned = repo.getPinnedMemoriesInRetrievalScope(
            assistantId = assistantId,
            projectId = "proj-1",
            readExternal = true,
        )

        assertEquals(1, projectedCalls.get())
        assertEquals(0, fullScanCalls.get())
        assertEquals(
            listOf(
                AssistantMemory(
                    id = 42,
                    content = "User prefers Kotlin",
                    type = MemoryType.CORE,
                    hasEmbedding = true,
                    embeddingModelId = modelId,
                    timestamp = 1234L,
                    pinned = true,
                    projectId = "proj-1",
                )
            ),
            pinned,
        )
    }

    @Test
    fun `VECTOR mode starts embed before pinned lookup completes and cancels pinned fallback on success`() = runBlocking {
        db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "Dynamic memory about Rust",
                embedding = "[1.0, 0.0]",
                embeddingModelId = modelId,
                pinned = false,
                createdAt = 100L,
            )
        )

        val pinnedStarted = CompletableDeferred<Unit>()
        val allowPinnedToFinish = CompletableDeferred<Unit>()
        val pinnedCompleted = AtomicBoolean(false)
        val pinnedCancelled = CompletableDeferred<Boolean>()
        val embedSawPinnedIncomplete = AtomicBoolean(false)

        val fakeDao = TrackingMemoryDAO(
            delegate = db.memoryDao(),
            onGetPinnedMemoriesInRetrievalScope = { _, _, _ ->
                pinnedStarted.complete(Unit)
                try {
                    allowPinnedToFinish.await()
                    pinnedCompleted.set(true)
                    emptyList()
                } catch (c: CancellationException) {
                    pinnedCancelled.complete(true)
                    throw c
                }
            },
        )
        val fakeEmbeddingService = FakeEmbeddingService(
            appScope = appScope,
            modelId = modelId,
            onEmbed = {
                embedSawPinnedIncomplete.set(!pinnedCompleted.get())
                listOf(1.0f, 0.0f)
            },
        )
        val repo = createRepository(fakeDao, fakeEmbeddingService)
        val service = MemoryRetrievalService(repo, fakeEmbeddingService)

        val result = withTimeout(5_000L) {
            service.retrieve(
                MemoryRetrievalRequest(
                    assistantId = assistantId,
                    mode = MemoryRetrievalMode.VECTOR,
                    query = "Rust",
                    limit = 5,
                    similarityThreshold = 0.5f,
                    includeCore = true,
                    includeEpisodes = false,
                    timeoutMillis = 5_000L,
                    recordAccess = false,
                    includePinnedOnFailure = true,
                )
            )
        }

        assertEquals(MemoryRetrievalOutcome.SUCCESS, result.outcome)
        assertTrue("embed must start before pinned lookup completes", embedSawPinnedIncomplete.get())
        assertFalse("pinned lookup must not have completed before success", pinnedCompleted.get())
        assertEquals(1, result.hits.size)
        assertEquals("Dynamic memory about Rust", result.hits.single().memory.content)
        // If pinned fallback had already started before cancellation, verify it was cancelled cleanly.
        if (pinnedStarted.isCompleted) {
            assertTrue("pinned fallback job must be cancelled on vector success", withTimeout(1_000L) { pinnedCancelled.await() })
        }
    }

    @Test
    fun `VECTOR mode returns pinned fallback on embed error and timeout, and propagates CancellationException`() = runBlocking {
        db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "Always remember this",
                embedding = null,
                pinned = true,
                createdAt = 10L,
            )
        )

        // 1. Error fallback
        val failingEmbeddingService = FakeEmbeddingService(
            appScope = appScope,
            modelId = modelId,
            onEmbed = { throw IllegalStateException("embedding provider down") },
        )
        val errorService = MemoryRetrievalService(
            createRepository(db.memoryDao(), failingEmbeddingService),
            failingEmbeddingService,
        )
        val errorResult = errorService.retrieve(
            MemoryRetrievalRequest(
                assistantId = assistantId,
                mode = MemoryRetrievalMode.VECTOR,
                query = "hello",
                limit = 5,
                timeoutMillis = 2_000L,
                includeCore = true,
                includeEpisodes = false,
                recordAccess = false,
                includePinnedOnFailure = true,
            )
        )
        assertEquals(MemoryRetrievalOutcome.FAILED, errorResult.outcome)
        assertEquals(listOf("Always remember this"), errorResult.hits.map { it.memory.content })

        // 2. Timeout fallback
        val slowEmbeddingService = FakeEmbeddingService(
            appScope = appScope,
            modelId = modelId,
            onEmbed = {
                delay(5_000L)
                listOf(1.0f, 0.0f)
            },
        )
        val timeoutService = MemoryRetrievalService(
            createRepository(db.memoryDao(), slowEmbeddingService),
            slowEmbeddingService,
        )
        val timeoutResult = timeoutService.retrieve(
            MemoryRetrievalRequest(
                assistantId = assistantId,
                mode = MemoryRetrievalMode.VECTOR,
                query = "hello",
                limit = 5,
                timeoutMillis = 120L,
                includeCore = true,
                includeEpisodes = false,
                recordAccess = false,
                includePinnedOnFailure = true,
            )
        )
        assertEquals(MemoryRetrievalOutcome.FAILED, timeoutResult.outcome)
        assertEquals(listOf("Always remember this"), timeoutResult.hits.map { it.memory.content })

        // 3. CancellationException propagation
        val embedEntered = CompletableDeferred<Unit>()
        val cancellingEmbeddingService = FakeEmbeddingService(
            appScope = appScope,
            modelId = modelId,
            onEmbed = {
                embedEntered.complete(Unit)
                delay(10_000L)
                listOf(1.0f, 0.0f)
            },
        )
        val cancelService = MemoryRetrievalService(
            createRepository(db.memoryDao(), cancellingEmbeddingService),
            cancellingEmbeddingService,
        )
        var sawCancellation = false
        val job = launch {
            try {
                cancelService.retrieve(
                    MemoryRetrievalRequest(
                        assistantId = assistantId,
                        mode = MemoryRetrievalMode.VECTOR,
                        query = "hello",
                        limit = 5,
                        timeoutMillis = 10_000L,
                        includeCore = true,
                        includeEpisodes = false,
                        recordAccess = false,
                        includePinnedOnFailure = true,
                    )
                )
            } catch (c: CancellationException) {
                sawCancellation = true
                throw c
            }
        }
        withTimeout(2_000L) { embedEntered.await() }
        job.cancelAndJoin()
        assertTrue("CancellationException must propagate cleanly", sawCancellation)
    }

    @Test
    fun `OFF, KEYWORD, VECTOR, and HYBRID modes preserve expected ordering and pinned inclusion`() = runBlocking {
        val pinnedId = db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "Pinned preference dark mode",
                embedding = "[0.0, 1.0]",
                embeddingModelId = modelId,
                pinned = true,
                createdAt = 10L,
            )
        ).toInt()
        val matchId = db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "Kotlin coroutines parallel retrieval",
                embedding = "[1.0, 0.0]",
                embeddingModelId = modelId,
                pinned = false,
                createdAt = 20L,
            )
        ).toInt()
        val otherId = db.memoryDao().insertMemory(
            MemoryEntity(
                assistantId = assistantId,
                content = "Unrelated gardening note",
                embedding = "[0.0, 1.0]",
                embeddingModelId = modelId,
                pinned = false,
                createdAt = 30L,
            )
        ).toInt()

        val fakeEmbeddingService = FakeEmbeddingService(
            appScope = appScope,
            modelId = modelId,
            onEmbed = { listOf(1.0f, 0.0f) },
        )
        val service = MemoryRetrievalService(
            createRepository(db.memoryDao(), fakeEmbeddingService),
            fakeEmbeddingService,
        )

        val off = service.retrieve(
            MemoryRetrievalRequest(
                assistantId = assistantId,
                mode = MemoryRetrievalMode.OFF,
                query = "Kotlin coroutines",
                includeCore = true,
                includeEpisodes = false,
                recordAccess = false,
            )
        )
        assertEquals(MemoryRetrievalOutcome.SUCCESS, off.outcome)
        assertEquals(setOf(pinnedId, matchId, otherId), off.hits.map { it.memory.id }.toSet())

        val keyword = service.retrieve(
            MemoryRetrievalRequest(
                assistantId = assistantId,
                mode = MemoryRetrievalMode.KEYWORD,
                query = "Kotlin coroutines",
                limit = 5,
                includeCore = true,
                includeEpisodes = false,
                recordAccess = false,
            )
        )
        assertEquals(MemoryRetrievalOutcome.SUCCESS, keyword.outcome)
        assertEquals(listOf(pinnedId, matchId), keyword.hits.map { it.memory.id })

        val vector = service.retrieve(
            MemoryRetrievalRequest(
                assistantId = assistantId,
                mode = MemoryRetrievalMode.VECTOR,
                query = "Kotlin coroutines",
                limit = 5,
                similarityThreshold = 0.8f,
                includeCore = true,
                includeEpisodes = false,
                recordAccess = false,
            )
        )
        assertEquals(MemoryRetrievalOutcome.SUCCESS, vector.outcome)
        assertEquals(listOf(pinnedId, matchId), vector.hits.map { it.memory.id })

        val hybrid = service.retrieve(
            MemoryRetrievalRequest(
                assistantId = assistantId,
                mode = MemoryRetrievalMode.HYBRID,
                query = "Kotlin coroutines",
                limit = 5,
                similarityThreshold = 0.8f,
                includeCore = true,
                includeEpisodes = false,
                recordAccess = false,
            )
        )
        assertEquals(MemoryRetrievalOutcome.SUCCESS, hybrid.outcome)
        assertEquals(listOf(pinnedId, matchId), hybrid.hits.map { it.memory.id })
    }

    @Test
    fun `ChatService resolveDynamicTurnMemories runs pinned lookup and retrieval concurrently and preserves reuse and fallback behavior`() = runBlocking {
        val pinnedMem = AssistantMemory(id = 1, content = "Pinned", pinned = true, type = MemoryType.CORE)
        val dynamicMem = AssistantMemory(id = 2, content = "Dynamic", pinned = false, type = MemoryType.CORE)
        val episodeMem = AssistantMemory(id = -3, content = "Episode", pinned = false, type = MemoryType.EPISODIC)

        // 1. Live turn concurrency: retrieve MUST start before loadPinned finishes (deadlocks if sequential)
        val retrieveStarted = CompletableDeferred<Unit>()
        val pinnedCompleted = AtomicBoolean(false)
        val liveResult = withTimeout(5_000L) {
            resolveDynamicTurnMemories(
                mode = MemoryRetrievalMode.VECTOR,
                includeCore = true,
                includeEpisodes = true,
                reuseLastRagMemories = false,
                canUseLastTurnMemory = true,
                lastTurnMemories = null,
                loadPinned = {
                    retrieveStarted.await()
                    pinnedCompleted.set(true)
                    listOf(pinnedMem)
                },
                retrieve = {
                    assertFalse("retrieve must begin before loadPinned completes", pinnedCompleted.get())
                    retrieveStarted.complete(Unit)
                    MemoryRetrievalResult(
                        hits = listOf(MemoryRetrievalHit(dynamicMem, 0.9f, mode = MemoryRetrievalMode.VECTOR)),
                        outcome = MemoryRetrievalOutcome.SUCCESS,
                    )
                },
            )
        }
        assertFalse(liveResult.reusedLastTurn)
        assertTrue(liveResult.shouldCache)
        assertEquals(listOf(1, 2), liveResult.memories.map { it.id })

        // 2. Regeneration reuseLastRagMemories: reuses filtered lastTurnMemories with fresh pinned rows and never calls retrieve
        val reuseResult = resolveDynamicTurnMemories(
            mode = MemoryRetrievalMode.HYBRID,
            includeCore = true,
            includeEpisodes = false,
            reuseLastRagMemories = true,
            canUseLastTurnMemory = false,
            lastTurnMemories = listOf(dynamicMem, episodeMem),
            loadPinned = { listOf(pinnedMem) },
            retrieve = { fail("retrieve must not be called when reusing last turn memories") as MemoryRetrievalResult },
        )
        assertTrue(reuseResult.reusedLastTurn)
        assertFalse(reuseResult.shouldCache)
        assertEquals(listOf(1, 2), reuseResult.memories.map { it.id })

        // 3. Timeout / failure fallback with useLastTurnMemoryOnSkip = true vs false
        val fallbackWithLastTurn = resolveDynamicTurnMemories(
            mode = MemoryRetrievalMode.VECTOR,
            includeCore = true,
            includeEpisodes = false,
            reuseLastRagMemories = false,
            canUseLastTurnMemory = true,
            lastTurnMemories = listOf(dynamicMem, episodeMem),
            loadPinned = { listOf(pinnedMem) },
            retrieve = { MemoryRetrievalResult(emptyList(), MemoryRetrievalOutcome.FAILED) },
        )
        assertFalse(fallbackWithLastTurn.shouldCache)
        assertEquals(listOf(1, 2), fallbackWithLastTurn.memories.map { it.id })

        val fallbackPinnedOnly = resolveDynamicTurnMemories(
            mode = MemoryRetrievalMode.VECTOR,
            includeCore = true,
            includeEpisodes = true,
            reuseLastRagMemories = false,
            canUseLastTurnMemory = false,
            lastTurnMemories = listOf(dynamicMem, episodeMem),
            loadPinned = { listOf(pinnedMem) },
            retrieve = { MemoryRetrievalResult(emptyList(), MemoryRetrievalOutcome.FAILED) },
        )
        assertFalse(fallbackPinnedOnly.shouldCache)
        assertEquals(listOf(1), fallbackPinnedOnly.memories.map { it.id })

        // 4. Deduplication order in combineRetrievedMemories (HYBRID content normalization)
        val duplicateContent = AssistantMemory(id = 99, content = "  pinned  ", pinned = false, type = MemoryType.CORE)
        assertEquals(
            listOf(1, 2),
            combineRetrievedMemories(
                pinned = listOf(pinnedMem),
                retrieved = listOf(pinnedMem, duplicateContent, dynamicMem),
                mode = MemoryRetrievalMode.HYBRID,
            ).map { it.id },
        )
    }

    private fun createRepository(
        memoryDAO: MemoryDAO,
        embeddingService: EmbeddingService,
    ): MemoryRepository = MemoryRepository(
        memoryDAO = memoryDAO,
        chatEpisodeDAO = db.chatEpisodeDao(),
        embeddingService = embeddingService,
        embeddingCacheDAO = db.embeddingCacheDao(),
        embeddingBackfillScheduler = MemoryEmbeddingBackfillScheduler(context),
        database = db,
        appScope = appScope,
        keywordTokenizer = KeywordMemoryTokenizer(),
    )
}

internal class FakeEmbeddingService(
    appScope: AppScope,
    private val timeoutMillis: Long = 5_000L,
    private val modelId: String = "embed-model-v1",
    private val onEmbed: suspend (String) -> List<Float> = { listOf(1.0f, 0.0f) },
) : EmbeddingService(appScope = appScope) {
    override fun getRetrievalTimeoutMillis(): Long = timeoutMillis

    override fun getEmbeddingModelId(assistantId: String?): String = modelId

    override suspend fun embed(
        text: String,
        assistantId: String?,
        source: AIRequestSource,
        timeoutPolicy: EmbeddingTimeoutPolicy,
    ): List<Float> = onEmbed(text)
}

internal class TrackingMemoryDAO(
    private val delegate: MemoryDAO,
    private val onGetMemoriesInRetrievalScope: (suspend (String, String?, Boolean) -> List<MemoryEntity>)? = null,
    private val onGetPinnedMemoriesInRetrievalScope: (suspend (String, String?, Boolean) -> List<PinnedMemoryRow>)? = null,
) : MemoryDAO by delegate {
    override suspend fun getMemoriesInRetrievalScope(
        assistantId: String,
        projectId: String?,
        readExternal: Boolean,
    ): List<MemoryEntity> = onGetMemoriesInRetrievalScope?.invoke(assistantId, projectId, readExternal)
        ?: delegate.getMemoriesInRetrievalScope(assistantId, projectId, readExternal)

    override suspend fun getPinnedMemoriesInRetrievalScope(
        assistantId: String,
        projectId: String?,
        readExternal: Boolean,
    ): List<PinnedMemoryRow> = onGetPinnedMemoriesInRetrievalScope?.invoke(assistantId, projectId, readExternal)
        ?: delegate.getPinnedMemoriesInRetrievalScope(assistantId, projectId, readExternal)
}
