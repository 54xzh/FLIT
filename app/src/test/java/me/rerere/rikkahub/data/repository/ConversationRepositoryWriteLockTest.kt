package me.rerere.rikkahub.data.repository

import android.content.ContextWrapper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.rerere.rikkahub.data.db.dao.ChatEpisodeDAO
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.DailyActivityDAO
import me.rerere.rikkahub.data.db.dao.EmbeddingCacheDAO
import me.rerere.rikkahub.data.db.dao.MemoryConsolidationDao
import me.rerere.rikkahub.data.db.dao.ToolResultArchiveChunkDao
import me.rerere.rikkahub.data.db.dao.ToolResultArchiveDao
import me.rerere.rikkahub.data.db.dao.UsageStatsDAO
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext
import kotlin.system.measureTimeMillis
import kotlin.uuid.Uuid

private inline fun <reified T> noOpProxy(): T {
    @Suppress("UNCHECKED_CAST")
    return Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, _ ->
        when (method.returnType) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            else -> null
        }
    } as T
}

class ConversationRepositoryWriteLockTest {

    private class FakeMemoryConsolidationDao : MemoryConsolidationDao by noOpProxy() {
        override suspend fun hasRecordsOfConversation(conversationId: String): Boolean = false
        override suspend fun deleteRecordsOfConversation(conversationId: String) = Unit
    }

    private class FakeConversationDAO(
        private val onInsert: suspend (ConversationEntity) -> Unit = {},
        private val onUpdate: suspend (ConversationEntity) -> Unit = {},
        private val onUpdateProjectId: suspend (String, String?) -> Unit = { _, _ -> },
        private val onClearWorkspaceOverride: suspend (String) -> Unit = {},
    ) : ConversationDAO by noOpProxy() {
        val stored = ConcurrentHashMap<String, ConversationEntity>()
        private val branchCounter = AtomicInteger(0)

        override suspend fun insert(conversation: ConversationEntity) {
            onInsert(conversation)
            stored[conversation.id] = conversation
        }

        override suspend fun update(conversation: ConversationEntity) {
            onUpdate(conversation)
            stored[conversation.id] = conversation
        }

        override suspend fun updateProjectId(conversationId: String, projectId: String?) {
            onUpdateProjectId(conversationId, projectId)
            stored.computeIfPresent(conversationId) { _, existing ->
                existing.copy(projectId = projectId)
            }
        }

        override suspend fun getConsolidatedStatus(id: String): Boolean? {
            return stored[id]?.isConsolidated
        }

        override suspend fun getConversationById(id: String): ConversationEntity? {
            return stored[id]
        }

        override suspend fun clearWorkspaceOverrideByWorkspaceId(workspaceId: String) {
            onClearWorkspaceOverride(workspaceId)
            stored.replaceAll { _, entity ->
                if (entity.workspaceOverrideId == workspaceId) {
                    entity.copy(workspaceOverrideId = null, workspaceCwd = null)
                } else {
                    entity
                }
            }
        }

        override suspend fun reserveNextBranchNumber(rootId: String): Int {
            return branchCounter.incrementAndGet()
        }
    }

    private fun createRepository(dao: ConversationDAO): ConversationRepository {
        return ConversationRepository(
            context = ContextWrapper(null),
            conversationDAO = dao,
            chatEpisodeDAO = noOpProxy<ChatEpisodeDAO>(),
            memoryConsolidationDao = FakeMemoryConsolidationDao(),
            toolResultArchiveDao = noOpProxy<ToolResultArchiveDao>(),
            toolResultArchiveChunkDao = noOpProxy<ToolResultArchiveChunkDao>(),
            embeddingCacheDAO = noOpProxy<EmbeddingCacheDAO>(),
            dailyActivityDAO = noOpProxy<DailyActivityDAO>(),
            usageStatsDAO = noOpProxy<UsageStatsDAO>(),
        )
    }

    private fun sampleConversation(
        id: Uuid,
        title: String = "chat",
        workspaceOverrideId: String? = null,
        workspaceCwd: String? = null,
    ): Conversation {
        return Conversation(
            id = id,
            assistantId = Uuid.parse("00000000-0000-0000-0000-000000000001"),
            title = title,
            messageNodes = emptyList(),
            workspaceOverrideId = workspaceOverrideId,
            workspaceCwd = workspaceCwd,
        )
    }

    private fun uuidsOnDistinctShards(repo: ConversationRepository, count: Int): List<Uuid> {
        val byShard = LinkedHashMap<Int, Uuid>()
        var seed = 1L
        while (byShard.size < count) {
            val candidate = Uuid.fromLongs(seed, seed * 31L + 7L)
            val shard = repo.writeMutexShardIndex(candidate)
            byShard.putIfAbsent(shard, candidate)
            seed++
        }
        return byShard.values.toList()
    }

    @Test
    fun `concurrent updateConversation calls on distinct shards overlap without serializing`() = runBlocking {
        val firstEntered = CompletableDeferred<Unit>()
        val secondEntered = CompletableDeferred<Unit>()
        val releaseBoth = CompletableDeferred<Unit>()
        val activeWriters = AtomicInteger(0)
        val maxConcurrentWriters = AtomicInteger(0)

        lateinit var idA: Uuid
        lateinit var idB: Uuid

        val dao = FakeConversationDAO(
            onUpdate = { entity ->
                val current = activeWriters.incrementAndGet()
                maxConcurrentWriters.accumulateAndGet(current, ::maxOf)
                try {
                    if (entity.id == idA.toString()) {
                        firstEntered.complete(Unit)
                    } else if (entity.id == idB.toString()) {
                        secondEntered.complete(Unit)
                    }
                    releaseBoth.await()
                } finally {
                    activeWriters.decrementAndGet()
                }
            }
        )
        val repo = createRepository(dao)
        val ids = uuidsOnDistinctShards(repo, 2)
        idA = ids[0]
        idB = ids[1]
        assertNotEquals(repo.writeMutexShardIndex(idA), repo.writeMutexShardIndex(idB))

        withTimeout(5_000) {
            val jobA = launch { repo.updateConversation(sampleConversation(idA, title = "A")) }
            val jobB = launch { repo.updateConversation(sampleConversation(idB, title = "B")) }

            // Both must reach the DAO simultaneously; a single global mutex would deadlock here.
            firstEntered.await()
            secondEntered.await()
            releaseBoth.complete(Unit)

            jobA.join()
            jobB.join()
        }

        assertEquals(2, maxConcurrentWriters.get())
    }

    @Test
    fun `regression - holding one shard in updateConversation does not block moveConversationToProject, insertConversation, or insertForkConversation on other shards`() = runBlocking {
        val holdEntered = CompletableDeferred<Unit>()
        val releaseHold = CompletableDeferred<Unit>()
        val movedProject = CompletableDeferred<Unit>()
        val insertedOther = CompletableDeferred<Unit>()
        val forkedOther = CompletableDeferred<Unit>()

        lateinit var heldId: Uuid
        lateinit var moveId: Uuid
        lateinit var insertId: Uuid
        lateinit var forkId: Uuid

        val dao = FakeConversationDAO(
            onUpdate = { entity ->
                if (entity.id == heldId.toString()) {
                    holdEntered.complete(Unit)
                    releaseHold.await()
                }
            },
            onUpdateProjectId = { conversationId, _ ->
                if (conversationId == moveId.toString()) {
                    movedProject.complete(Unit)
                }
            },
            onInsert = { entity ->
                if (entity.id == insertId.toString()) {
                    insertedOther.complete(Unit)
                } else if (entity.id == forkId.toString()) {
                    forkedOther.complete(Unit)
                }
            },
        )
        val repo = createRepository(dao)
        val ids = uuidsOnDistinctShards(repo, 4)
        heldId = ids[0]
        moveId = ids[1]
        insertId = ids[2]
        forkId = ids[3]

        withTimeout(5_000) {
            val holder = launch { repo.updateConversation(sampleConversation(heldId, title = "holding")) }
            holdEntered.await()

            val moveJob = launch { repo.moveConversationToProject(moveId, Uuid.random()) }
            val insertJob = launch { repo.insertConversation(sampleConversation(insertId, title = "inserted")) }
            val forkJob = launch {
                repo.insertForkConversation(rootId = moveId) { branchNumber ->
                    sampleConversation(forkId, title = "fork-$branchNumber").copy(branchNumber = branchNumber)
                }
            }

            // All three operations on distinct shards must complete while heldId still holds its shard lock.
            movedProject.await()
            insertedOther.await()
            forkedOther.await()
            moveJob.join()
            insertJob.join()
            forkJob.join()

            releaseHold.complete(Unit)
            holder.join()
        }

        assertEquals(1, dao.stored[forkId.toString()]?.branchNumber)
    }

    @Test
    fun `concurrent writes to the same conversation ID execute strictly in order`() = runBlocking {
        val activeForSameId = AtomicInteger(0)
        val maxConcurrentForSameId = AtomicInteger(0)
        val firstEntered = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val observedTitles = Collections.synchronizedList(mutableListOf<String>())

        val dao = FakeConversationDAO(
            onUpdate = { entity ->
                val active = activeForSameId.incrementAndGet()
                maxConcurrentForSameId.accumulateAndGet(active, ::maxOf)
                try {
                    if (entity.title == "first") {
                        firstEntered.complete(Unit)
                        releaseFirst.await()
                    }
                    observedTitles.add(entity.title)
                } finally {
                    activeForSameId.decrementAndGet()
                }
            }
        )
        val repo = createRepository(dao)
        val sameId = Uuid.fromLongs(42L, 99L)

        withTimeout(5_000) {
            val firstJob = launch { repo.updateConversation(sampleConversation(sameId, title = "first")) }
            firstEntered.await()

            val secondJob = launch { repo.updateConversation(sampleConversation(sameId, title = "second")) }
            delay(50)
            // Second write must still be blocked behind the first write on the same shard.
            assertEquals(emptyList<String>(), observedTitles.toList())

            releaseFirst.complete(Unit)
            firstJob.join()
            secondJob.join()
        }

        assertEquals(1, maxConcurrentForSameId.get())
        assertEquals(listOf("first", "second"), observedTitles.toList())
        assertEquals("second", dao.stored[sameId.toString()]?.title)
    }

    @Test
    fun `clearWorkspaceOverrideByWorkspaceId drains in-flight writers and strips stale snapshots`() = runBlocking {
        val deletedWorkspaceId = "ws-deleted"
        val inFlightEntered = CompletableDeferred<Unit>()
        val releaseInFlight = CompletableDeferred<Unit>()
        val clearExecuted = CompletableDeferred<Unit>()
        val eventOrder = Collections.synchronizedList(mutableListOf<String>())

        val dao = FakeConversationDAO(
            onUpdate = { entity ->
                if (entity.title == "in-flight-stale") {
                    eventOrder.add("in-flight-start")
                    inFlightEntered.complete(Unit)
                    releaseInFlight.await()
                    eventOrder.add("in-flight-end")
                } else if (entity.title == "post-clear-stale") {
                    eventOrder.add("post-clear-update")
                }
            },
            onClearWorkspaceOverride = { wsId ->
                assertEquals(deletedWorkspaceId, wsId)
                eventOrder.add("dao-clear")
                clearExecuted.complete(Unit)
            }
        )
        val repo = createRepository(dao)
        val ids = uuidsOnDistinctShards(repo, 2)
        val inFlightId = ids[0]
        val lateId = ids[1]

        withTimeout(5_000) {
            val inFlightJob = launch {
                repo.updateConversation(
                    sampleConversation(
                        id = inFlightId,
                        title = "in-flight-stale",
                        workspaceOverrideId = deletedWorkspaceId,
                        workspaceCwd = "/tmp/ws",
                    )
                )
            }
            inFlightEntered.await()

            // Start workspace override cleanup while in-flight writer holds its shard lock.
            val clearJob = launch {
                repo.clearWorkspaceOverrideByWorkspaceId(deletedWorkspaceId)
            }
            delay(50)
            // Cleanup must wait until in-flight shard write finishes before executing DB clear.
            assertTrue(!clearExecuted.isCompleted)

            releaseInFlight.complete(Unit)
            inFlightJob.join()
            clearJob.join()

            // A stale snapshot arriving after cleanup must be sanitized before persistence.
            repo.updateConversation(
                sampleConversation(
                    id = lateId,
                    title = "post-clear-stale",
                    workspaceOverrideId = deletedWorkspaceId,
                    workspaceCwd = "/tmp/ws",
                )
            )
        }

        assertEquals(
            listOf("in-flight-start", "in-flight-end", "dao-clear", "post-clear-update"),
            eventOrder.toList(),
        )
        assertNull(dao.stored[inFlightId.toString()]?.workspaceOverrideId)
        assertNull(dao.stored[inFlightId.toString()]?.workspaceCwd)
        assertNull(dao.stored[lateId.toString()]?.workspaceOverrideId)
        assertNull(dao.stored[lateId.toString()]?.workspaceCwd)
    }

    @Test
    fun `clearWorkspaceOverrideByWorkspaceId releases acquired shards when cancelled mid-drain`() = runBlocking {
        val blockerEntered = CompletableDeferred<Unit>()
        val releaseBlocker = CompletableDeferred<Unit>()

        // Pick a conversation on shard >= 1 so clearWorkspaceOverrideByWorkspaceId acquires shard 0 first,
        // then suspends waiting on the higher shard.
        val dao = FakeConversationDAO(
            onUpdate = { entity ->
                if (entity.title == "hold-high-shard") {
                    blockerEntered.complete(Unit)
                    releaseBlocker.await()
                }
            }
        )
        val repo = createRepository(dao)
        var shardZeroId: Uuid? = null
        var highShardId: Uuid? = null
        var seed = 1L
        while (shardZeroId == null || highShardId == null) {
            val candidate = Uuid.fromLongs(seed, seed * 17L + 3L)
            val idx = repo.writeMutexShardIndex(candidate)
            if (idx == 0 && shardZeroId == null) shardZeroId = candidate
            if (idx > 0 && highShardId == null) highShardId = candidate
            seed++
        }

        withTimeout(5_000) {
            val blocker = launch {
                repo.updateConversation(sampleConversation(highShardId, title = "hold-high-shard"))
            }
            blockerEntered.await()

            val clearJob = launch {
                repo.clearWorkspaceOverrideByWorkspaceId("ws-cancel-test")
            }
            delay(50)
            // Cancel clearJob while it holds shard 0 and waits on highShardId's shard.
            clearJob.cancelAndJoin()

            // Shard 0 must have been unlocked in finally, so a write to shard 0 succeeds immediately
            // even while highShardId is still holding its shard.
            repo.moveConversationToProject(shardZeroId, Uuid.random())

            releaseBlocker.complete(Unit)
            blocker.join()
        }
    }

    @Test
    fun `write methods switch to Dispatchers IO when invoked from Dispatchers Default`() = runBlocking {
        val interceptors = ConcurrentHashMap<String, ContinuationInterceptor?>()
        val dao = FakeConversationDAO(
            onInsert = { interceptors["insert"] = currentCoroutineContext()[ContinuationInterceptor] },
            onUpdate = { interceptors["update"] = currentCoroutineContext()[ContinuationInterceptor] },
            onClearWorkspaceOverride = { interceptors["clear"] = currentCoroutineContext()[ContinuationInterceptor] },
        )
        val repo = createRepository(dao)
        val id = Uuid.fromLongs(7L, 11L)

        withContext(Dispatchers.Default) {
            assertEquals(Dispatchers.Default, currentCoroutineContext()[ContinuationInterceptor])
            repo.insertConversation(sampleConversation(id, title = "insert-from-default"))
            repo.updateConversation(sampleConversation(id, title = "update-from-default"))
            repo.clearWorkspaceOverrideByWorkspaceId("ws-from-default")
        }

        assertEquals(Dispatchers.IO, interceptors["insert"])
        assertEquals(Dispatchers.IO, interceptors["update"])
        assertEquals(Dispatchers.IO, interceptors["clear"])
    }

    @Test
    fun `benchmark - 8 concurrent writes across distinct shards achieve near-linear speedup over single mutex`() = runBlocking {
        val simulatedIoDelayMs = 60L
        val writeCount = 8

        val dao = FakeConversationDAO(
            onUpdate = {
                delay(simulatedIoDelayMs)
            }
        )
        val repo = createRepository(dao)
        val distinctIds = uuidsOnDistinctShards(repo, writeCount)
        assertEquals(writeCount, distinctIds.map { repo.writeMutexShardIndex(it) }.toSet().size)

        // Warm up Dispatchers.IO threads before timing.
        repo.updateConversation(sampleConversation(distinctIds.first(), title = "warmup"))

        // Single-mutex baseline with the exact same simulated Room I/O delay.
        val singleMutex = Mutex()
        val singleMutexMs = measureTimeMillis {
            (0 until writeCount).map {
                async(Dispatchers.IO) {
                    singleMutex.withLock {
                        delay(simulatedIoDelayMs)
                    }
                }
            }.awaitAll()
        }

        // Sharded repository writes across 8 distinct shards.
        val shardedMs = measureTimeMillis {
            distinctIds.mapIndexed { idx, id ->
                async {
                    repo.updateConversation(sampleConversation(id, title = "chat-$idx"))
                }
            }.awaitAll()
        }

        val speedup = singleMutexMs.toDouble() / shardedMs.coerceAtLeast(1L).toDouble()
        println(
            "ConversationRepositoryWriteLockTest benchmark: " +
                "singleMutex=${singleMutexMs}ms, sharded=${shardedMs}ms, speedup=${"%.2f".format(speedup)}x"
        )
        assertTrue(
            "Expected sharded writes (${shardedMs}ms) to be significantly faster than single-mutex baseline (${singleMutexMs}ms); speedup=${"%.2f".format(speedup)}x",
            shardedMs * 2 < singleMutexMs
        )
    }
}
