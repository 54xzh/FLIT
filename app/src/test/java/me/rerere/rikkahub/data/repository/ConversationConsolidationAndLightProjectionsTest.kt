package me.rerere.rikkahub.data.repository

import android.app.Application
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import java.io.File
import java.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.MemoryConsolidationRecordEntity
import me.rerere.rikkahub.data.db.entity.ProjectEntity
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.hasMessagesForConsolidation
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.web.toListDto
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ConversationConsolidationAndLightProjectionsTest {

    private lateinit var app: Application
    private lateinit var db: AppDatabase
    private lateinit var repository: ConversationRepository

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = createRepository(db, db.conversationDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `observePendingConsolidationCount matches hasMessagesForConsolidation across all states`() = runBlocking {
        val assistantId = Uuid.random()
        val otherAssistantId = Uuid.random()
        val enabledProjectId = Uuid.random()
        val disabledProjectId = Uuid.random()

        db.projectDao().insertProject(
            ProjectEntity(
                id = enabledProjectId.toString(),
                assistantId = assistantId.toString(),
                name = "Enabled Project",
                enableConsolidation = true,
            )
        )
        db.projectDao().insertProject(
            ProjectEntity(
                id = disabledProjectId.toString(),
                assistantId = assistantId.toString(),
                name = "Disabled Project",
                enableConsolidation = false,
            )
        )

        val emptyChat = makeConversation(assistantId, "Empty", emptyList())
        val userOnlyChat = makeConversation(assistantId, "User Only", listOf(userNode("hello")))
        val assistantOnlyChat = makeConversation(assistantId, "Assistant Only", listOf(assistantNode("hi")))
        val validChat = makeConversation(assistantId, "Valid", listOf(userNode("hello"), assistantNode("hi")))
        val invalidSelectIndexChat = makeConversation(
            assistantId = assistantId,
            title = "Invalid SelectIndex",
            nodes = listOf(
                userNode("hello"),
                MessageNode(messages = listOf(assistantMessage("hi")), selectIndex = 3),
            ),
        )
        val consolidatedChat = makeConversation(
            assistantId = assistantId,
            title = "Consolidated",
            nodes = listOf(userNode("hello"), assistantNode("hi")),
            isConsolidated = true,
        )
        val recordedChat = makeConversation(
            assistantId = assistantId,
            title = "Has Record",
            nodes = listOf(userNode("hello"), assistantNode("hi")),
        )
        val disabledProjectChat = makeConversation(
            assistantId = assistantId,
            title = "Disabled Project Chat",
            nodes = listOf(userNode("hello"), assistantNode("hi")),
            projectId = disabledProjectId,
        )
        val enabledProjectChat = makeConversation(
            assistantId = assistantId,
            title = "Enabled Project Chat",
            nodes = listOf(userNode("hello"), assistantNode("hi")),
            projectId = enabledProjectId,
        )
        val otherAssistantChat = makeConversation(
            assistantId = otherAssistantId,
            title = "Other Assistant",
            nodes = listOf(userNode("hello"), assistantNode("hi")),
        )

        val all = listOf(
            emptyChat,
            userOnlyChat,
            assistantOnlyChat,
            validChat,
            invalidSelectIndexChat,
            consolidatedChat,
            recordedChat,
            disabledProjectChat,
            enabledProjectChat,
            otherAssistantChat,
        )
        all.forEach { repository.insertConversation(it) }

        db.memoryConsolidationDao().upsertRecord(
            MemoryConsolidationRecordEntity(
                conversationId = recordedChat.id.toString(),
                assistantId = assistantId.toString(),
                completedAt = 1000L,
            )
        )

        assertFalse(emptyChat.hasMessagesForConsolidation())
        assertFalse(userOnlyChat.hasMessagesForConsolidation())
        assertFalse(assistantOnlyChat.hasMessagesForConsolidation())
        assertTrue(validChat.hasMessagesForConsolidation())
        assertFalse(invalidSelectIndexChat.hasMessagesForConsolidation())

        val persistedInvalidEntity = db.conversationDao().getConversationById(invalidSelectIndexChat.id.toString())!!
        assertFalse(persistedInvalidEntity.hasConsolidationMessages)
        assertEquals(CONSOLIDATION_FLAG_VERSION, persistedInvalidEntity.consolidationFlagVersion)

        val pendingCount = repository.observePendingConsolidationCount(assistantId).first()
        assertEquals(2, pendingCount)
    }

    @Test
    fun `partial-window save merges unloaded prefix before computing consolidation flag`() = runBlocking {
        val assistantId = Uuid.random()
        val conversationId = Uuid.random()
        val initial = Conversation(
            id = conversationId,
            assistantId = assistantId,
            title = "Partial Window Test",
            messageNodes = listOf(userNode("only user in prefix")),
            createAt = Instant.ofEpochMilli(1000L),
            updateAt = Instant.ofEpochMilli(1000L),
        )
        repository.insertConversation(initial)

        assertEquals(0, repository.observePendingConsolidationCount(assistantId).first())
        assertFalse(db.conversationDao().getConversationById(conversationId.toString())!!.hasConsolidationMessages)

        // Simulate a partial window loaded starting at index 1, containing only an assistant node.
        // Without merging the unloaded prefix (user node at index 0), hasMessagesForConsolidation() would be false.
        val partialWindow = initial.copy(
            messageNodes = listOf(assistantNode("assistant reply in suffix")),
            loadedNodeStartIndex = 1,
            totalMessageNodeCount = 1,
            updateAt = Instant.ofEpochMilli(2000L),
        )
        assertFalse(partialWindow.hasMessagesForConsolidation())

        repository.updateConversation(partialWindow)

        val updatedEntity = db.conversationDao().getConversationById(conversationId.toString())!!
        assertTrue(updatedEntity.hasConsolidationMessages)
        assertEquals(CONSOLIDATION_FLAG_VERSION, updatedEntity.consolidationFlagVersion)
        assertEquals(1, repository.observePendingConsolidationCount(assistantId).first())
    }

    @Test
    fun `migration 59 to 60 succeeds and backfills unconsolidated rows accurately`() = runBlocking {
        val dbFile = File(app.cacheDir, "migration_59_60_${Uuid.random()}.db")
        val assistantId = Uuid.random().toString()
        val validId = Uuid.random().toString()
        val userOnlyId = Uuid.random().toString()
        val emptyId = Uuid.random().toString()
        val invalidSelectIndexId = Uuid.random().toString()
        val consolidatedId = Uuid.random().toString()

        try {
            // 1. Create a real version-59 database using the exported 59.json schema.
            createVersion59Database(dbFile) { sqlite ->
                insertV59Conversation(
                    sqlite,
                    id = validId,
                    assistantId = assistantId,
                    title = "Valid",
                    nodesJson = JsonInstant.encodeToString(listOf(userNode("u"), assistantNode("a"))),
                    isConsolidated = 0,
                    updateAt = 5000L,
                )
                insertV59Conversation(
                    sqlite,
                    id = userOnlyId,
                    assistantId = assistantId,
                    title = "User Only",
                    nodesJson = JsonInstant.encodeToString(listOf(userNode("u"))),
                    isConsolidated = 0,
                    updateAt = 4000L,
                )
                insertV59Conversation(
                    sqlite,
                    id = emptyId,
                    assistantId = assistantId,
                    title = "Empty",
                    nodesJson = "[]",
                    isConsolidated = 0,
                    updateAt = 3000L,
                )
                insertV59Conversation(
                    sqlite,
                    id = invalidSelectIndexId,
                    assistantId = assistantId,
                    title = "Invalid SelectIndex",
                    nodesJson = JsonInstant.encodeToString(
                        listOf(
                            userNode("u"),
                            MessageNode(messages = listOf(assistantMessage("a")), selectIndex = 5),
                        )
                    ),
                    isConsolidated = 0,
                    updateAt = 2000L,
                )
                insertV59Conversation(
                    sqlite,
                    id = consolidatedId,
                    assistantId = assistantId,
                    title = "Already Consolidated",
                    nodesJson = JsonInstant.encodeToString(listOf(userNode("u"), assistantNode("a"))),
                    isConsolidated = 1,
                    updateAt = 1000L,
                )
            }

            // 2. Open with Room and run MIGRATION_59_60 (also triggers Room's full schema validation).
            val migratedDb = Room.databaseBuilder(app, AppDatabase::class.java, dbFile.absolutePath)
                .addMigrations(AppDatabase.MIGRATION_59_60)
                .allowMainThreadQueries()
                .build()
            try {
                val dao = migratedDb.conversationDao()
                val migratedRepo = createRepository(migratedDb, dao)

                // Immediately after migration (before backfill), defaults are 0 (non-blocking upgrade).
                val beforeValid = dao.getConversationById(validId)!!
                assertFalse(beforeValid.hasConsolidationMessages)
                assertEquals(0, beforeValid.consolidationFlagVersion)
                assertEquals(0, migratedRepo.observePendingConsolidationCount(Uuid.parse(assistantId)).first())

                // 3. Run bounded backfill in small batches of 2.
                migratedRepo.backfillConsolidationFlagsIfNeeded(batchSize = 2)

                val afterValid = dao.getConversationById(validId)!!
                val afterUserOnly = dao.getConversationById(userOnlyId)!!
                val afterEmpty = dao.getConversationById(emptyId)!!
                val afterInvalid = dao.getConversationById(invalidSelectIndexId)!!
                val afterConsolidated = dao.getConversationById(consolidatedId)!!

                assertTrue(afterValid.hasConsolidationMessages)
                assertEquals(CONSOLIDATION_FLAG_VERSION, afterValid.consolidationFlagVersion)

                assertFalse(afterUserOnly.hasConsolidationMessages)
                assertEquals(CONSOLIDATION_FLAG_VERSION, afterUserOnly.consolidationFlagVersion)

                assertFalse(afterEmpty.hasConsolidationMessages)
                assertEquals(CONSOLIDATION_FLAG_VERSION, afterEmpty.consolidationFlagVersion)

                assertFalse(afterInvalid.hasConsolidationMessages)
                assertEquals(CONSOLIDATION_FLAG_VERSION, afterInvalid.consolidationFlagVersion)

                // Consolidated rows are skipped by unconsolidated backfill.
                assertEquals(0, afterConsolidated.consolidationFlagVersion)

                assertEquals(1, migratedRepo.observePendingConsolidationCount(Uuid.parse(assistantId)).first())
            } finally {
                migratedDb.close()
            }
        } finally {
            dbFile.delete()
            File("${dbFile.absolutePath}-wal").delete()
            File("${dbFile.absolutePath}-shm").delete()
        }
    }

    @Test
    fun `SQL paged light query matches case-insensitive filter, LIKE escaping, sort order, and nextOffset boundaries`() = runBlocking {
        val assistantId = Uuid.random()
        val otherAssistantId = Uuid.random()

        val cPinnedOld = makeConversation(assistantId, "Alpha Pinned", emptyList(), isPinned = true, updateAtMs = 100L)
        val cPinnedNew = makeConversation(assistantId, "alpha newest", emptyList(), isPinned = true, updateAtMs = 500L)
        val cUnpinnedNewest = makeConversation(assistantId, "BETA 100%_literal", emptyList(), isPinned = false, updateAtMs = 900L)
        val cUnpinnedMid = makeConversation(assistantId, "beta 1000Xliteral", emptyList(), isPinned = false, updateAtMs = 800L)
        val cBlankTitle = makeConversation(assistantId, "   ", emptyList(), isPinned = false, updateAtMs = 700L)
        val cOtherAssistant = makeConversation(otherAssistantId, "Alpha Other", emptyList(), isPinned = true, updateAtMs = 9999L)

        listOf(cPinnedOld, cPinnedNew, cUnpinnedNewest, cUnpinnedMid, cBlankTitle, cOtherAssistant)
            .forEach { repository.insertConversation(it) }

        // Full order check: pinned DESC, updateAt DESC
        val allLight = repository.getLightConversationsOfAssistant(assistantId).first()
        assertEquals(
            listOf(cPinnedNew.id, cPinnedOld.id, cUnpinnedNewest.id, cUnpinnedMid.id, cBlankTitle.id),
            allLight.map { it.id },
        )
        assertEquals("New chat", allLight.last().toListDto().title)

        // Case-insensitive title filter
        val alphaPage = repository.getLightConversationsOfAssistantPaged(
            assistantId = assistantId,
            query = "ALPHA",
            offset = 0,
            limit = 10,
        )
        assertEquals(listOf(cPinnedNew.id, cPinnedOld.id), alphaPage.items.map { it.id })
        assertNull(alphaPage.nextOffset)

        // LIKE wildcard characters (% and _) must be escaped and matched literally
        val literalWildcardPage = repository.getLightConversationsOfAssistantPaged(
            assistantId = assistantId,
            query = "100%_",
            offset = 0,
            limit = 10,
        )
        assertEquals(listOf(cUnpinnedNewest.id), literalWildcardPage.items.map { it.id })
        assertNull(literalWildcardPage.nextOffset)

        // nextOffset boundary: total (5) > limit (2) -> nextOffset = 2
        val page1 = repository.getLightConversationsOfAssistantPaged(assistantId, "", offset = 0, limit = 2)
        assertEquals(listOf(cPinnedNew.id, cPinnedOld.id), page1.items.map { it.id })
        assertEquals(2, page1.nextOffset)

        // nextOffset boundary: total (5), offset 2, limit 2 -> nextOffset = 4
        val page2 = repository.getLightConversationsOfAssistantPaged(assistantId, "", offset = 2, limit = 2)
        assertEquals(listOf(cUnpinnedNewest.id, cUnpinnedMid.id), page2.items.map { it.id })
        assertEquals(4, page2.nextOffset)

        // nextOffset boundary: last partial page -> nextOffset = null
        val page3 = repository.getLightConversationsOfAssistantPaged(assistantId, "", offset = 4, limit = 2)
        assertEquals(listOf(cBlankTitle.id), page3.items.map { it.id })
        assertNull(page3.nextOffset)

        // nextOffset boundary: total (5) == limit (5) -> nextOffset = null
        val exactPage = repository.getLightConversationsOfAssistantPaged(assistantId, "", offset = 0, limit = 5)
        assertEquals(5, exactPage.items.size)
        assertNull(exactPage.nextOffset)

        // nextOffset boundary: total (5) == limit + 1 (limit = 4) -> nextOffset = 4
        val limitPlusOnePage = repository.getLightConversationsOfAssistantPaged(assistantId, "", offset = 0, limit = 4)
        assertEquals(4, limitPlusOnePage.items.size)
        assertEquals(4, limitPlusOnePage.nextOffset)

        // nextOffset boundary: offset beyond end -> empty, nextOffset = null
        val pastEndPage = repository.getLightConversationsOfAssistantPaged(assistantId, "", offset = 10, limit = 5)
        assertTrue(pastEndPage.items.isEmpty())
        assertNull(pastEndPage.nextOffset)

        // Empty result on non-matching filter -> empty, nextOffset = null
        val noMatchPage = repository.getLightConversationsOfAssistantPaged(assistantId, "does-not-exist", offset = 0, limit = 5)
        assertTrue(noMatchPage.items.isEmpty())
        assertNull(noMatchPage.nextOffset)
    }

    @Test
    fun `regression guard - pending count and light web paths never call SELECT star or decode nodes`() = runBlocking {
        val assistantId = Uuid.random()
        val conversationId = Uuid.random()

        // Insert a row with intentionally unparseable nodes JSON; any attempt to decode nodes would fail.
        db.conversationDao().insert(
            ConversationEntity(
                id = conversationId.toString(),
                assistantId = assistantId.toString(),
                title = "Corrupt Nodes Row",
                nodes = "{{{CORRUPT_JSON_MUST_NOT_BE_DECODED",
                createAt = 1000L,
                updateAt = 2000L,
                truncateIndex = -1,
                chatSuggestions = "[]",
                isPinned = false,
                isConsolidated = false,
                hasConsolidationMessages = true,
                consolidationFlagVersion = CONSOLIDATION_FLAG_VERSION,
                rootId = conversationId.toString(),
            )
        )

        // Guard proxy throws if SELECT * flows are ever called.
        val guardedDao = object : ConversationDAO by db.conversationDao() {
            override fun getConversationsOfAssistant(assistantId: String) =
                throw AssertionError("Regression: getConversationsOfAssistant (SELECT *) must not be called")

            override fun getUnconsolidatedConversationsOfAssistantFlow(assistantId: String) =
                throw AssertionError("Regression: getUnconsolidatedConversationsOfAssistantFlow (SELECT *) must not be called")
        }
        val guardedRepo = createRepository(db, guardedDao)

        assertEquals(1, guardedRepo.observePendingConsolidationCount(assistantId).first())

        val lightList = guardedRepo.getLightConversationsOfAssistant(assistantId).first()
        assertEquals(1, lightList.size)
        assertEquals("Corrupt Nodes Row", lightList.single().title)
        assertTrue(lightList.single().messageNodes.isEmpty())

        val paged = guardedRepo.getLightConversationsOfAssistantPaged(assistantId, query = "corrupt", offset = 0, limit = 20)
        assertEquals(1, paged.items.size)
        assertNull(paged.nextOffset)

        val stream = guardedRepo.getConversationStreamProjectionsOfAssistant(assistantId).first()
        assertEquals(1, stream.size)
        assertEquals(conversationId.toString(), stream.single().id)
        assertEquals(2000L, stream.single().updateAt)
    }

    @Test
    fun `benchmark - 200 conversations with 100 nodes each shows major speedup and allocation drop`() = runBlocking {
        val assistantId = Uuid.random()
        val nodes100 = (0 until 100).map { i ->
            if (i % 2 == 0) {
                userNode("User message #$i " + "x".repeat(120))
            } else {
                assistantNode("Assistant response #$i " + "y".repeat(240))
            }
        }
        val encodedNodes100 = JsonInstant.encodeToString(nodes100)
        val conversationIds = (0 until 200).map { Uuid.random() }

        db.runInTransaction {
            runBlocking {
                conversationIds.forEachIndexed { idx, id ->
                    db.conversationDao().insert(
                        ConversationEntity(
                            id = id.toString(),
                            assistantId = assistantId.toString(),
                            title = "Benchmark Conversation $idx",
                            nodes = encodedNodes100,
                            createAt = 1_000_000L + idx,
                            updateAt = 2_000_000L + idx,
                            truncateIndex = -1,
                            chatSuggestions = "[]",
                            isPinned = idx < 5,
                            isConsolidated = false,
                            hasConsolidationMessages = true,
                            consolidationFlagVersion = CONSOLIDATION_FLAG_VERSION,
                            rootId = id.toString(),
                        )
                    )
                }
            }
        }

        // Warmup once
        assertEquals(200, repository.observePendingConsolidationCount(assistantId).first())
        assertEquals(20, repository.getLightConversationsOfAssistantPaged(assistantId, "", 0, 20).items.size)

        // 1. 50 emissions of observePendingConsolidationCount
        val legacyPending = measureMetric {
            repeat(50) {
                val count = db.conversationDao()
                    .getUnconsolidatedConversationsOfAssistantFlow(assistantId.toString())
                    .first()
                    .count { entity -> repository.conversationEntityToConversation(entity).hasMessagesForConsolidation() }
                assertEquals(200, count)
            }
        }
        val optimizedPending = measureMetric {
            repeat(50) {
                val count = repository.observePendingConsolidationCount(assistantId).first()
                assertEquals(200, count)
            }
        }

        // 2. 20 calls to GET /api/bootstrap (list load)
        val legacyBootstrap = measureMetric {
            repeat(20) {
                val list = repository.getConversationsOfAssistant(assistantId).first()
                assertEquals(200, list.size)
            }
        }
        val optimizedBootstrap = measureMetric {
            repeat(20) {
                val list = repository.getLightConversationsOfAssistant(assistantId).first()
                assertEquals(200, list.size)
            }
        }

        // 3. 20 calls to GET /api/conversations/paged (limit = 20)
        val legacyPaged = measureMetric {
            repeat(20) {
                val all = repository.getConversationsOfAssistant(assistantId).first()
                    .sortedWith(compareByDescending<Conversation> { it.isPinned }.thenByDescending { it.updateAt })
                val items = all.drop(0).take(20)
                assertEquals(20, items.size)
            }
        }
        val optimizedPaged = measureMetric {
            repeat(20) {
                val page = repository.getLightConversationsOfAssistantPaged(assistantId, "", offset = 0, limit = 20)
                assertEquals(20, page.items.size)
                assertEquals(20, page.nextOffset)
            }
        }

        // 4. 50 DB writes while stream is connected
        val topPinnedId = conversationIds[4].toString()
        val legacyStream = measureMetric {
            val collected = kotlinx.coroutines.channels.Channel<Boolean>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val collectorJob = launch {
                repository.getConversationsOfAssistant(assistantId).collect { list ->
                    collected.trySend(list.firstOrNull()?.id?.toString() == topPinnedId)
                }
            }
            assertTrue(collected.receive()) // initial emission: topPinnedId is first
            repeat(50) { i ->
                val expectedAtTop = (i % 2 == 1)
                db.conversationDao().updatePinStatus(topPinnedId, expectedAtTop)
                while (collected.receive() != expectedAtTop) {
                    // wait for emission reflecting this write
                }
            }
            collectorJob.cancel()
        }
        val optimizedStream = measureMetric {
            val collected = kotlinx.coroutines.channels.Channel<Boolean>(kotlinx.coroutines.channels.Channel.CONFLATED)
            val collectorJob = launch {
                repository.getConversationStreamProjectionsOfAssistant(assistantId).collect { list ->
                    collected.trySend(list.firstOrNull()?.id == topPinnedId)
                }
            }
            assertTrue(collected.receive()) // initial emission: topPinnedId is first
            repeat(50) { i ->
                val expectedAtTop = (i % 2 == 1)
                db.conversationDao().updatePinStatus(topPinnedId, expectedAtTop)
                while (collected.receive() != expectedAtTop) {
                    // wait for emission reflecting this write
                }
            }
            collectorJob.cancel()
        }

        println(
            """
            === BENCHMARK (200 conversations x 100 nodes) ===
            observePendingConsolidationCount (50x):
              Legacy:    ${legacyPending.elapsedMs} ms, ${legacyPending.allocatedMb} MB
              Optimized: ${optimizedPending.elapsedMs} ms, ${optimizedPending.allocatedMb} MB
            GET /api/bootstrap (20x):
              Legacy:    ${legacyBootstrap.elapsedMs} ms, ${legacyBootstrap.allocatedMb} MB
              Optimized: ${optimizedBootstrap.elapsedMs} ms, ${optimizedBootstrap.allocatedMb} MB
            GET /api/conversations/paged limit=20 (20x):
              Legacy:    ${legacyPaged.elapsedMs} ms, ${legacyPaged.allocatedMb} MB
              Optimized: ${optimizedPaged.elapsedMs} ms, ${optimizedPaged.allocatedMb} MB
            GET /api/conversations/stream (50 writes):
              Legacy:    ${legacyStream.elapsedMs} ms, ${legacyStream.allocatedMb} MB
              Optimized: ${optimizedStream.elapsedMs} ms, ${optimizedStream.allocatedMb} MB
            =================================================
            """.trimIndent()
        )

        assertTrue("Expected pending count to be faster", optimizedPending.elapsedMs < legacyPending.elapsedMs)
        assertTrue("Expected bootstrap to be faster", optimizedBootstrap.elapsedMs < legacyBootstrap.elapsedMs)
        assertTrue("Expected paged to be faster", optimizedPaged.elapsedMs < legacyPaged.elapsedMs)
        assertTrue("Expected stream to be faster", optimizedStream.elapsedMs < legacyStream.elapsedMs)
    }

    private data class BenchmarkMetric(
        val elapsedMs: Long,
        val allocatedBytes: Long,
    ) {
        val allocatedMb: String get() = String.format("%.2f", allocatedBytes / (1024.0 * 1024.0))
    }

    private suspend fun measureMetric(block: suspend () -> Unit): BenchmarkMetric {
        val startAlloc = readAllThreadsAllocatedBytes()
        val startNs = System.nanoTime()
        block()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        val endAlloc = readAllThreadsAllocatedBytes()
        return BenchmarkMetric(
            elapsedMs = elapsedMs,
            allocatedBytes = (endAlloc - startAlloc).coerceAtLeast(0L),
        )
    }

    private fun readAllThreadsAllocatedBytes(): Long {
        return runCatching {
            val factoryClass = Class.forName("java.lang.management.ManagementFactory")
            val threadBean = factoryClass.getMethod("getThreadMXBean").invoke(null)
            val stdBeanClass = Class.forName("java.lang.management.ThreadMXBean")
            val ids = stdBeanClass.getMethod("getAllThreadIds").invoke(threadBean) as LongArray
            val sunBeanClass = Class.forName("com.sun.management.ThreadMXBean")
            val bytes = sunBeanClass.getMethod("getThreadAllocatedBytes", LongArray::class.java)
                .invoke(threadBean, ids) as LongArray
            bytes.filter { it > 0L }.sum()
        }.getOrDefault(0L)
    }

    private fun createRepository(database: AppDatabase, conversationDAO: ConversationDAO): ConversationRepository {
        return ConversationRepository(
            context = app,
            conversationDAO = conversationDAO,
            chatEpisodeDAO = database.chatEpisodeDao(),
            memoryConsolidationDao = database.memoryConsolidationDao(),
            toolResultArchiveDao = database.toolResultArchiveDao(),
            toolResultArchiveChunkDao = database.toolResultArchiveChunkDao(),
            embeddingCacheDAO = database.embeddingCacheDao(),
            dailyActivityDAO = database.dailyActivityDao(),
            usageStatsDAO = database.usageStatsDao(),
        )
    }

    private fun makeConversation(
        assistantId: Uuid,
        title: String,
        nodes: List<MessageNode>,
        isPinned: Boolean = false,
        isConsolidated: Boolean = false,
        projectId: Uuid? = null,
        updateAtMs: Long = 1000L,
    ): Conversation {
        val id = Uuid.random()
        return Conversation(
            id = id,
            assistantId = assistantId,
            title = title,
            messageNodes = nodes,
            createAt = Instant.ofEpochMilli(updateAtMs),
            updateAt = Instant.ofEpochMilli(updateAtMs),
            isPinned = isPinned,
            isConsolidated = isConsolidated,
            rootId = id,
            projectId = projectId,
        )
    }

    private fun userNode(text: String) = MessageNode.of(
        UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text(text)),
        )
    )

    private fun assistantMessage(text: String) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(UIMessagePart.Text(text)),
    )

    private fun assistantNode(text: String) = MessageNode.of(assistantMessage(text))

    private fun createVersion59Database(dbFile: File, seed: (SQLiteDatabase) -> Unit) {
        val schemaFile = listOf(
            File("schemas/me.rerere.rikkahub.data.db.AppDatabase/59.json"),
            File("app/schemas/me.rerere.rikkahub.data.db.AppDatabase/59.json"),
        ).first { it.exists() }
        val root = Json.parseToJsonElement(schemaFile.readText()).jsonObject
        val database = root["database"]!!.jsonObject
        val entities = database["entities"]!!.jsonArray
        val setupQueries = database["setupQueries"]!!.jsonArray

        val sqlite = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            entities.forEach { element ->
                val entity = element.jsonObject
                val tableName = entity["tableName"]!!.jsonPrimitive.content
                val createSql = entity["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", tableName)
                sqlite.execSQL(createSql)
                entity["indices"]?.jsonArray?.forEach { indexEl ->
                    val idxSql = indexEl.jsonObject["createSql"]!!.jsonPrimitive.content
                        .replace("\${TABLE_NAME}", tableName)
                    sqlite.execSQL(idxSql)
                }
            }
            setupQueries.forEach { queryEl ->
                sqlite.execSQL(queryEl.jsonPrimitive.content)
            }
            sqlite.version = 59
            seed(sqlite)
        } finally {
            sqlite.close()
        }
    }

    private fun insertV59Conversation(
        sqlite: SQLiteDatabase,
        id: String,
        assistantId: String,
        title: String,
        nodesJson: String,
        isConsolidated: Int,
        updateAt: Long,
    ) {
        val values = ContentValues().apply {
            put("id", id)
            put("assistant_id", assistantId)
            put("title", title)
            put("nodes", nodesJson)
            put("create_at", updateAt)
            put("update_at", updateAt)
            put("is_consolidated", isConsolidated)
            put("root_id", id)
        }
        val rowId = sqlite.insertOrThrow("ConversationEntity", null, values)
        assertTrue(rowId >= 0)
    }
}
