package me.rerere.rikkahub.data.repository

import android.content.Context
import androidx.paging.PagingSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.dao.AssistantCountResult
import me.rerere.rikkahub.data.db.dao.ChatEpisodeDAO
import me.rerere.rikkahub.data.db.dao.ChatSearchResultRow
import me.rerere.rikkahub.data.db.dao.ConversationConsolidationMetaRow
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.ConversationHistoryScanRow
import me.rerere.rikkahub.data.db.dao.ConversationMonthCount
import me.rerere.rikkahub.data.db.dao.ConversationNodesScanRow
import me.rerere.rikkahub.data.db.dao.ConversationPinAndBranchRow
import me.rerere.rikkahub.data.db.dao.ConversationSearchIndexRow
import me.rerere.rikkahub.data.db.dao.DailyActivityDAO
import me.rerere.rikkahub.data.db.dao.EmbeddingCacheDAO
import me.rerere.rikkahub.data.db.dao.ExplicitSkillContextRow
import me.rerere.rikkahub.data.db.dao.MemoryConsolidationDao
import me.rerere.rikkahub.data.db.dao.ToolResultArchiveChunkDao
import me.rerere.rikkahub.data.db.dao.ToolResultArchiveDao
import me.rerere.rikkahub.data.db.dao.UsageStatsDAO
import me.rerere.rikkahub.data.db.entity.ChatEpisodeEntity
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid

class ConversationPersistenceOptimizationTest {

    private class FakeConversationDAO : ConversationDAO {
        val rows = ConcurrentHashMap<String, ConversationEntity>()

        val getConversationByIdCalls = AtomicInteger(0)
        val getNodesByIdCalls = AtomicInteger(0)
        val getConsolidationMetaCalls = AtomicInteger(0)
        val updateFullRowCalls = AtomicInteger(0)
        val updateWithoutSearchTextCalls = AtomicInteger(0)
        val deleteEntityCalls = AtomicInteger(0)
        val deleteByIdCalls = AtomicInteger(0)
        val partialUpdateCalls = AtomicInteger(0)
        val lastWrittenBytes = AtomicInteger(0)

        fun resetCounters() {
            getConversationByIdCalls.set(0)
            getNodesByIdCalls.set(0)
            getConsolidationMetaCalls.set(0)
            updateFullRowCalls.set(0)
            updateWithoutSearchTextCalls.set(0)
            deleteEntityCalls.set(0)
            deleteByIdCalls.set(0)
            partialUpdateCalls.set(0)
            lastWrittenBytes.set(0)
        }

        override suspend fun insert(conversation: ConversationEntity) {
            rows[conversation.id] = conversation
            lastWrittenBytes.set(conversation.nodes.length + conversation.searchText.length)
        }

        override suspend fun update(conversation: ConversationEntity) {
            updateFullRowCalls.incrementAndGet()
            rows[conversation.id] = conversation
            lastWrittenBytes.set(conversation.nodes.length + conversation.searchText.length)
        }

        override suspend fun delete(conversation: ConversationEntity) {
            deleteEntityCalls.incrementAndGet()
            rows.remove(conversation.id)
        }

        override suspend fun deleteById(id: String) {
            deleteByIdCalls.incrementAndGet()
            rows.remove(id)
        }

        override suspend fun getConversationById(id: String): ConversationEntity? {
            getConversationByIdCalls.incrementAndGet()
            return rows[id]
        }

        override suspend fun getNodesById(id: String): String? {
            getNodesByIdCalls.incrementAndGet()
            return rows[id]?.nodes
        }

        override suspend fun getConsolidationMetaById(id: String): ConversationConsolidationMetaRow? {
            getConsolidationMetaCalls.incrementAndGet()
            val row = rows[id] ?: return null
            return ConversationConsolidationMetaRow(
                assistantId = row.assistantId,
                truncateIndex = row.truncateIndex,
                isConsolidated = row.isConsolidated,
                createAt = row.createAt,
                nodesLength = row.nodes.length,
            )
        }

        override suspend fun getPinAndBranchById(id: String): ConversationPinAndBranchRow? {
            val row = rows[id] ?: return null
            return ConversationPinAndBranchRow(
                isPinned = row.isPinned,
                rootId = row.rootId,
                branchNumber = row.branchNumber,
            )
        }

        override suspend fun exists(id: String): Boolean = rows.containsKey(id)

        override suspend fun updatePinStatus(id: String, isPinned: Boolean) {
            partialUpdateCalls.incrementAndGet()
            rows.computeIfPresent(id) { _, row -> row.copy(isPinned = isPinned) }
        }

        override suspend fun updatePinStatusWithTime(id: String, isPinned: Boolean, updateAt: Long) {
            partialUpdateCalls.incrementAndGet()
            rows.computeIfPresent(id) { _, row -> row.copy(isPinned = isPinned, updateAt = updateAt) }
        }

        override suspend fun updateTitleAndBranch(
            id: String,
            title: String,
            rootId: String,
            branchNumber: Int?,
            updateAt: Long,
        ) {
            partialUpdateCalls.incrementAndGet()
            rows.computeIfPresent(id) { _, row ->
                row.copy(title = title, rootId = rootId, branchNumber = branchNumber, updateAt = updateAt)
            }
        }

        override suspend fun updateAssistantId(id: String, assistantId: String, updateAt: Long) {
            partialUpdateCalls.incrementAndGet()
            rows.computeIfPresent(id) { _, row -> row.copy(assistantId = assistantId, updateAt = updateAt) }
        }

        override suspend fun updateEnabledModeIds(id: String, enabledModeIdsJson: String, updateAt: Long) {
            partialUpdateCalls.incrementAndGet()
            rows.computeIfPresent(id) { _, row -> row.copy(enabledModeIds = enabledModeIdsJson, updateAt = updateAt) }
        }

        override suspend fun updateSuggestions(id: String, suggestionsJson: String) {
            partialUpdateCalls.incrementAndGet()
            rows.computeIfPresent(id) { _, row -> row.copy(chatSuggestions = suggestionsJson) }
        }

        override suspend fun updateContextSummaryMetadata(
            id: String,
            summary: String,
            upToIndex: Int,
            lastRefreshTime: Long,
            boundariesJson: String,
        ) {
            partialUpdateCalls.incrementAndGet()
            rows.computeIfPresent(id) { _, row ->
                row.copy(
                    contextSummary = summary,
                    contextSummaryUpToIndex = upToIndex,
                    lastRefreshTime = lastRefreshTime,
                    contextSummaryBoundaries = boundariesJson,
                )
            }
        }

        override suspend fun updateWithoutSearchText(
            id: String,
            assistantId: String,
            title: String,
            nodes: String,
            createAt: Long,
            updateAt: Long,
            truncateIndex: Int,
            chatSuggestions: String,
            isPinned: Boolean,
            isConsolidated: Boolean,
            enabledModeIds: String,
            explicitSkillContextIds: String,
            rootId: String,
            branchNumber: Int?,
            contextSummary: String,
            contextSummaryUpToIndex: Int,
            lastPruneTime: Long,
            lastPruneMessageCount: Int,
            lastRefreshTime: Long,
            contextSummaryBoundaries: String,
            sessionMemories: String,
            workspaceOverrideId: String?,
            workspaceCwd: String?,
            projectId: String?,
        ) {
            updateWithoutSearchTextCalls.incrementAndGet()
            lastWrittenBytes.set(nodes.length)
            rows.computeIfPresent(id) { _, existing ->
                existing.copy(
                    assistantId = assistantId,
                    title = title,
                    nodes = nodes,
                    createAt = createAt,
                    updateAt = updateAt,
                    truncateIndex = truncateIndex,
                    chatSuggestions = chatSuggestions,
                    isPinned = isPinned,
                    isConsolidated = isConsolidated,
                    enabledModeIds = enabledModeIds,
                    explicitSkillContextIds = explicitSkillContextIds,
                    rootId = rootId,
                    branchNumber = branchNumber,
                    contextSummary = contextSummary,
                    contextSummaryUpToIndex = contextSummaryUpToIndex,
                    lastPruneTime = lastPruneTime,
                    lastPruneMessageCount = lastPruneMessageCount,
                    lastRefreshTime = lastRefreshTime,
                    contextSummaryBoundaries = contextSummaryBoundaries,
                    sessionMemories = sessionMemories,
                    workspaceOverrideId = workspaceOverrideId,
                    workspaceCwd = workspaceCwd,
                    projectId = projectId,
                )
            }
        }

        override suspend fun updateConsolidatedStatus(id: String, isConsolidated: Boolean) {
            rows.computeIfPresent(id) { _, row -> row.copy(isConsolidated = isConsolidated) }
        }

        override suspend fun getConsolidatedStatus(id: String): Boolean? = rows[id]?.isConsolidated

        // Unused DAO methods for this test suite
        override fun getAll(): Flow<List<ConversationEntity>> = MutableStateFlow(rows.values.toList())
        override fun getAllLight(): Flow<List<LightConversationEntity>> = MutableStateFlow(emptyList())
        override fun getAllPaging(): PagingSource<Int, ConversationEntity> = throw UnsupportedOperationException()
        override fun getConversationsOfAssistant(assistantId: String): Flow<List<ConversationEntity>> =
            MutableStateFlow(rows.values.filter { it.assistantId == assistantId })
        override fun getLightConversationsOfAssistant(assistantId: String): Flow<List<LightConversationEntity>> =
            MutableStateFlow(emptyList())
        override fun getUnconsolidatedConversationsOfAssistantFlow(assistantId: String): Flow<List<ConversationEntity>> =
            MutableStateFlow(emptyList())
        override fun getConversationsOfAssistantPaging(assistantId: String, projectId: String?): PagingSource<Int, LightConversationEntity> =
            throw UnsupportedOperationException()
        override suspend fun getRecentConversationsOfAssistant(assistantId: String, limit: Int): List<ConversationEntity> = emptyList()
        override suspend fun getTopConversationIdOfAssistant(assistantId: String): String? = null
        override suspend fun getConversationCount(): Int = rows.size
        override suspend fun getConversationCountOfAssistant(assistantId: String): Int = 0
        override suspend fun getNodesBatchForScan(limit: Int, offset: Int): List<ConversationNodesScanRow> = emptyList()
        override suspend fun getNodesForScan(): List<ConversationNodesScanRow> = emptyList()
        override suspend fun getHistoryBatchForStats(limit: Int, offset: Int, maxNodeChars: Int): List<ConversationHistoryScanRow> = emptyList()
        override fun searchConversations(searchText: String): Flow<List<ConversationEntity>> = MutableStateFlow(emptyList())
        override fun searchConversationsPaging(searchText: String): PagingSource<Int, LightConversationEntity> = throw UnsupportedOperationException()
        override fun searchConversationsOfAssistant(assistantId: String, searchText: String): Flow<List<ConversationEntity>> = MutableStateFlow(emptyList())
        override fun searchConversationsOfAssistantPaging(assistantId: String, searchText: String, projectId: String?): PagingSource<Int, LightConversationEntity> =
            throw UnsupportedOperationException()
        override suspend fun searchChatContentOfAssistant(assistantId: String, searchText: String, limit: Int): List<ChatSearchResultRow> = emptyList()
        override suspend fun getSearchIndexBackfillBatch(version: Int, limit: Int): List<ConversationSearchIndexRow> = emptyList()
        override suspend fun updateSearchText(id: String, searchText: String, version: Int) {}
        override suspend fun updateProjectId(conversationId: String, projectId: String?) {}
        override suspend fun clearProjectId(projectId: String) {}
        override fun getConversationFlowById(id: String): Flow<ConversationEntity?> = MutableStateFlow(rows[id])
        override suspend fun getConversationMonthCounts(): List<ConversationMonthCount> = emptyList()
        override suspend fun getConversationMonthCountsOfAssistant(assistantId: String): List<ConversationMonthCount> = emptyList()
        override suspend fun getConversationIdsByUpdateAtRange(startMs: Long, endMs: Long): List<String> = emptyList()
        override suspend fun getConversationIdsOfAssistantByUpdateAtRange(assistantId: String, startMs: Long, endMs: Long): List<String> = emptyList()
        override suspend fun getLightConversationsByUpdateAtRange(startMs: Long, endMs: Long): List<LightConversationEntity> = emptyList()
        override suspend fun getLightConversationsOfAssistantByUpdateAtRange(assistantId: String, startMs: Long, endMs: Long): List<LightConversationEntity> =
            emptyList()
        override suspend fun deleteAll() { rows.clear() }
        override fun getPinnedConversations(): Flow<List<ConversationEntity>> = MutableStateFlow(emptyList())
        override suspend fun getAllConversationsSuspend(): List<ConversationEntity> = rows.values.toList()
        override suspend fun getAllExplicitSkillContexts(): List<ExplicitSkillContextRow> = emptyList()
        override suspend fun clearWorkspaceOverrideByWorkspaceId(workspaceId: String) {}
        override suspend fun updateExplicitSkillContexts(id: String, json: String) {}
        override fun getConversationCountFlow(): Flow<Int> = MutableStateFlow(rows.size)
        override fun getConversationCountCreatedBetweenFlow(startMs: Long, endMs: Long): Flow<Int> = MutableStateFlow(0)
        override fun getDistinctUpdateDatesFlow(): Flow<List<String>> = MutableStateFlow(emptyList())
        override fun getMostActiveAssistantFlow(): Flow<AssistantCountResult?> = MutableStateFlow(null)
        override suspend fun ensureBranchCounter(rootId: String) {}
        override suspend fun getNextBranchNumber(rootId: String): Int? = 1
        override suspend fun advanceBranchCounter(rootId: String): Int = 1
        override suspend fun getTitleById(id: String): String? = rows[id]?.title
        override suspend fun detachBranch(id: String, newRootId: String) {
            rows.computeIfPresent(id) { _, row -> row.copy(rootId = newRootId, branchNumber = null) }
        }
    }

    private data class Harness(
        val dao: FakeConversationDAO,
        val repo: ConversationRepository,
        val metrics: ConversationRepository.PersistenceMetrics,
        val consolidatedIds: MutableSet<String>,
        val deletedEpisodeConversationIds: MutableList<String>,
        val deletedConsolidationRecordIds: MutableList<String>,
    )

    private inline fun <reified T : Any> stubInterface(
        crossinline handler: (methodName: String, args: Array<out Any?>?) -> Any?,
    ): T {
        @Suppress("UNCHECKED_CAST")
        return Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, args ->
            handler(method.name, args)
        } as T
    }

    private fun createHarness(): Harness {
        val dao = FakeConversationDAO()
        val consolidatedIds = ConcurrentHashMap.newKeySet<String>()
        val deletedEpisodeConversationIds = mutableListOf<String>()
        val deletedConsolidationRecordIds = mutableListOf<String>()

        val chatEpisodeDAO = stubInterface<ChatEpisodeDAO> { name, args ->
            when (name) {
                "getEpisodesByConversationId" -> emptyList<ChatEpisodeEntity>()
                "deleteEpisodeByConversationId" -> {
                    val id = args?.getOrNull(0) as? String
                    if (id != null) deletedEpisodeConversationIds.add(id)
                    1
                }
                "getEpisodesByTimeRange" -> emptyList<ChatEpisodeEntity>()
                "deleteEpisodeByTimeRange" -> 0
                else -> 0
            }
        }
        val memoryConsolidationDao = stubInterface<MemoryConsolidationDao> { name, args ->
            when (name) {
                "hasRecordsOfConversation" -> {
                    val id = args?.getOrNull(0) as? String
                    id != null && consolidatedIds.contains(id)
                }
                "deleteRecordsOfConversation" -> {
                    val id = args?.getOrNull(0) as? String
                    if (id != null) {
                        consolidatedIds.remove(id)
                        deletedConsolidationRecordIds.add(id)
                    }
                    Unit
                }
                else -> Unit
            }
        }
        val toolResultArchiveDao = stubInterface<ToolResultArchiveDao> { name, _ ->
            when (name) {
                "getIdsByConversationId" -> emptyList<String>()
                else -> Unit
            }
        }
        val toolResultArchiveChunkDao = stubInterface<ToolResultArchiveChunkDao> { name, _ ->
            when (name) {
                "getIdsByConversationId" -> emptyList<String>()
                else -> Unit
            }
        }
        val embeddingCacheDAO = stubInterface<EmbeddingCacheDAO> { _, _ -> Unit }
        val dailyActivityDAO = stubInterface<DailyActivityDAO> { _, _ -> Unit }
        val usageStatsDAO = stubInterface<UsageStatsDAO> { _, _ -> Unit }

        // Context is only touched when deleteFiles == true; tests pass deleteFiles = false.
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeInstance = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val dummyContext = allocateInstance.invoke(
            unsafeInstance,
            Class.forName("android.content.ContextWrapper"),
        ) as Context

        val metrics = ConversationRepository.PersistenceMetrics()
        val repo = ConversationRepository(
            context = dummyContext,
            conversationDAO = dao,
            chatEpisodeDAO = chatEpisodeDAO,
            memoryConsolidationDao = memoryConsolidationDao,
            toolResultArchiveDao = toolResultArchiveDao,
            toolResultArchiveChunkDao = toolResultArchiveChunkDao,
            embeddingCacheDAO = embeddingCacheDAO,
            dailyActivityDAO = dailyActivityDAO,
            usageStatsDAO = usageStatsDAO,
        ).also {
            it.persistenceMetrics = metrics
        }
        return Harness(
            dao = dao,
            repo = repo,
            metrics = metrics,
            consolidatedIds = consolidatedIds,
            deletedEpisodeConversationIds = deletedEpisodeConversationIds,
            deletedConsolidationRecordIds = deletedConsolidationRecordIds,
        )
    }

    private fun buildSyntheticConversation(
        nodeCount: Int,
        assistantId: Uuid = Uuid.random(),
        isConsolidated: Boolean = false,
    ): Conversation {
        val textBlock = "Synthetic message payload for persistence benchmark. ".repeat(24) // ~1.2 KB
        val reasoningBlock = "Reasoning step details for token and JSON sizing. ".repeat(8) // ~0.4 KB
        val nodes = List(nodeCount) { idx ->
            val role = if (idx % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT
            val parts = if (role == MessageRole.ASSISTANT) {
                listOf(
                    UIMessagePart.Reasoning("Thought #$idx: $reasoningBlock"),
                    UIMessagePart.Text("Answer #$idx: $textBlock"),
                )
            } else {
                listOf(
                    UIMessagePart.Text("Question #$idx: $textBlock"),
                )
            }
            MessageNode(
                messages = listOf(UIMessage(role = role, parts = parts)),
                selectIndex = 0,
            )
        }
        val id = Uuid.random()
        return Conversation(
            id = id,
            assistantId = assistantId,
            title = "Synthetic Chat ($nodeCount nodes)",
            messageNodes = nodes,
            isConsolidated = isConsolidated,
            createAt = Instant.ofEpochMilli(1_700_000_000_000L),
            updateAt = Instant.ofEpochMilli(1_700_000_000_000L),
            loadedNodeStartIndex = 0,
            totalMessageNodeCount = nodeCount,
        )
    }

    @Test
    fun `deleteConversation uses primary-key deleteById with zero serialization`() = runBlocking {
        val h = createHarness()
        val conv = buildSyntheticConversation(nodeCount = 200)
        h.repo.insertConversation(conv)
        h.dao.resetCounters()
        h.metrics.reset()

        h.repo.deleteConversation(conv, deleteFiles = false)

        assertNull(h.dao.rows[conv.id.toString()])
        assertEquals(1, h.dao.deleteByIdCalls.get())
        assertEquals(0, h.dao.deleteEntityCalls.get())
        assertEquals(0, h.metrics.conversationToConversationEntityCount.get())
        assertEquals(0, h.metrics.messageNodesEncodeCount.get())
        assertEquals(0, h.metrics.searchTextBuildCount.get())
        assertEquals(listOf(conv.id.toString()), h.deletedEpisodeConversationIds)
        assertEquals(listOf(conv.id.toString()), h.deletedConsolidationRecordIds)
    }

    @Test
    fun `metadata partial updates never encode messageNodes or rebuild searchText`() = runBlocking {
        val h = createHarness()
        val oldAssistant = Uuid.random()
        val newAssistant = Uuid.random()
        val conv = buildSyntheticConversation(nodeCount = 150, assistantId = oldAssistant, isConsolidated = true)
        h.repo.insertConversation(conv)
        h.consolidatedIds.add(conv.id.toString())
        val originalNodes = h.dao.rows[conv.id.toString()]!!.nodes
        val originalSearchText = h.dao.rows[conv.id.toString()]!!.searchText
        h.dao.resetCounters()
        h.metrics.reset()

        val t1 = Instant.ofEpochMilli(1_700_000_010_000L)
        h.repo.updatePinStatus(conv.id, isPinned = true, updateAt = t1)
        h.repo.updateTitleAndBranch(conv.id, title = "Renamed Title", rootId = conv.id, branchNumber = null, updateAt = t1)
        val modeId = Uuid.random()
        h.repo.updateEnabledModeIds(conv.id, enabledModeIds = setOf(modeId), updateAt = t1)
        h.repo.updateChatSuggestions(conv.id, suggestions = listOf("Follow-up 1", "Follow-up 2"))
        h.repo.updateContextSummaryMetadata(
            conversationId = conv.id,
            contextSummary = "Compressed summary",
            contextSummaryUpToIndex = 120,
            lastRefreshTime = 1_700_000_020_000L,
            contextSummaryBoundaries = listOf(120, 60, 120),
        )

        // All pure metadata updates must keep consolidation intact and perform zero node encoding/decoding.
        val afterMeta = h.dao.rows[conv.id.toString()]!!
        assertTrue(afterMeta.isPinned)
        assertEquals("Renamed Title", afterMeta.title)
        assertTrue(afterMeta.isConsolidated)
        assertEquals(originalNodes, afterMeta.nodes)
        assertEquals(originalSearchText, afterMeta.searchText)
        assertEquals("Compressed summary", afterMeta.contextSummary)
        assertEquals(120, afterMeta.contextSummaryUpToIndex)
        assertEquals("[60,120]", afterMeta.contextSummaryBoundaries)
        assertEquals(0, h.metrics.conversationToConversationEntityCount.get())
        assertEquals(0, h.metrics.messageNodesEncodeCount.get())
        assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())
        assertEquals(0, h.metrics.searchTextBuildCount.get())
        assertEquals(0, h.dao.getConversationByIdCalls.get())
        assertEquals(0, h.dao.updateFullRowCalls.get())
        assertTrue(h.deletedConsolidationRecordIds.isEmpty())

        // Moving to same assistant keeps consolidation intact.
        val sameMoveInvalidated = h.repo.updateAssistantId(conv.id, oldAssistant, updateAt = t1)
        assertFalse(sameMoveInvalidated)
        assertTrue(h.dao.rows[conv.id.toString()]!!.isConsolidated)

        // Moving to different assistant invalidates consolidation without touching nodes or search_text.
        val diffMoveInvalidated = h.repo.updateAssistantId(conv.id, newAssistant, updateAt = t1)
        assertTrue(diffMoveInvalidated)
        val afterMove = h.dao.rows[conv.id.toString()]!!
        assertEquals(newAssistant.toString(), afterMove.assistantId)
        assertFalse(afterMove.isConsolidated)
        assertEquals(originalNodes, afterMove.nodes)
        assertEquals(originalSearchText, afterMove.searchText)
        assertEquals(0, h.metrics.messageNodesEncodeCount.get())
        assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())
        assertEquals(0, h.metrics.searchTextBuildCount.get())
        assertEquals(listOf(conv.id.toString()), h.deletedConsolidationRecordIds)
    }

    @Test
    fun `windowed long conversation splices raw json prefix with zero prefix decode and lossless paging`() = runBlocking {
        val h = createHarness()
        val fullConv = buildSyntheticConversation(nodeCount = 500)
        h.repo.insertConversation(fullConv)

        // Load windowed conversation (last 320 nodes, loadedNodeStartIndex == 180)
        val loaded = h.repo.getConversationById(fullConv.id)!!
        assertEquals(180, loaded.loadedNodeStartIndex)
        assertEquals(320, loaded.messageNodes.size)
        assertEquals(500, loaded.totalMessageNodeCount)

        val initialSearchText = h.dao.rows[fullConv.id.toString()]!!.searchText
        val appendedNode = MessageNode(
            messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Appended tail message 501")))),
            selectIndex = 0,
        )
        val updatedWindow = loaded.copy(messageNodes = loaded.messageNodes + appendedNode)

        // 1. Streaming draft save (deferSearchTextRebuild = true)
        h.dao.resetCounters()
        h.metrics.reset()
        h.repo.updateConversation(updatedWindow, contentChanged = true, deferSearchTextRebuild = true)

        assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())
        assertEquals(0, h.metrics.searchTextBuildCount.get())
        assertEquals(1, h.metrics.rawPrefixSpliceCount.get())
        assertEquals(0, h.metrics.rawPrefixSpliceFallbackCount.get())
        assertEquals(0, h.dao.getConversationByIdCalls.get())
        assertEquals(1, h.dao.updateWithoutSearchTextCalls.get())
        assertEquals(initialSearchText, h.dao.rows[fullConv.id.toString()]!!.searchText)

        // 2. Final flush save (deferSearchTextRebuild = false)
        h.dao.resetCounters()
        h.metrics.reset()
        h.repo.updateConversation(updatedWindow, contentChanged = true, deferSearchTextRebuild = false)

        assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())
        assertEquals(1, h.metrics.rawPrefixSpliceCount.get())
        assertEquals(0, h.metrics.rawPrefixSpliceFallbackCount.get())
        assertEquals(1, h.dao.updateFullRowCalls.get())

        val expectedFullNodes = fullConv.messageNodes + appendedNode
        val expectedSearchText = buildConversationVisibleSearchText(expectedFullNodes)
        assertEquals(expectedSearchText, h.dao.rows[fullConv.id.toString()]!!.searchText)

        // 3. Verify lossless older history paging
        val olderChunk = h.repo.loadOlderMessageNodeChunk(
            conversationId = fullConv.id,
            beforeIndexExclusive = 180,
            limit = 180,
        )
        assertNotNull(olderChunk)
        assertEquals(501, olderChunk!!.totalCount)
        assertEquals(fullConv.messageNodes.subList(0, 180), olderChunk.nodes)
    }

    @Test
    fun `consolidated conversation skips full entity decode on updateConversation`() = runBlocking {
        val h = createHarness()
        val fullConv = buildSyntheticConversation(nodeCount = 400, isConsolidated = true)
        h.repo.insertConversation(fullConv)
        h.consolidatedIds.add(fullConv.id.toString())

        val loaded = h.repo.getConversationById(fullConv.id)!!
        assertEquals(80, loaded.loadedNodeStartIndex)

        // Case A: explicit contentChanged = false -> zero decode, consolidation preserved
        h.dao.resetCounters()
        h.metrics.reset()
        h.repo.updateConversation(loaded.copy(title = "Touched"), contentChanged = false)
        assertEquals(0, h.dao.getConversationByIdCalls.get())
        assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())
        assertTrue(h.dao.rows[fullConv.id.toString()]!!.isConsolidated)
        assertTrue(h.deletedConsolidationRecordIds.isEmpty())

        // Case B: contentChanged = null with identical content -> raw string match, zero decode, consolidation preserved
        h.dao.resetCounters()
        h.metrics.reset()
        h.repo.updateConversation(loaded.copy(title = "Touched Again"), contentChanged = null)
        assertEquals(0, h.dao.getConversationByIdCalls.get())
        assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())
        assertTrue(h.dao.rows[fullConv.id.toString()]!!.isConsolidated)
        assertTrue(h.deletedConsolidationRecordIds.isEmpty())

        // Case C: contentChanged = null with modified message -> length mismatch fast path, zero decode, consolidation invalidated
        h.dao.resetCounters()
        h.metrics.reset()
        val editedTail = loaded.copy(
            messageNodes = loaded.messageNodes + MessageNode(
                messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("New message invalidating memory")))),
            )
        )
        h.repo.updateConversation(editedTail, contentChanged = null)
        assertEquals(0, h.dao.getConversationByIdCalls.get())
        assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())
        assertFalse(h.dao.rows[fullConv.id.toString()]!!.isConsolidated)
        assertEquals(listOf(fullConv.id.toString()), h.deletedConsolidationRecordIds)
    }

    @Test
    fun `benchmark baseline vs optimized persistence on 100 500 1000 nodes`() = runBlocking {
        val sizes = listOf(100, 500, 1000)
        val iterations = 15

        fun measureUs(block: suspend () -> Unit): Pair<Double, Double> {
            // Warmup
            runBlocking { repeat(3) { block() } }
            val samples = LongArray(iterations)
            runBlocking {
                for (i in 0 until iterations) {
                    val start = System.nanoTime()
                    block()
                    samples[i] = System.nanoTime() - start
                }
            }
            samples.sort()
            val medianUs = samples[iterations / 2] / 1000.0
            val p95Us = samples[((iterations - 1) * 0.95).toInt()] / 1000.0
            return medianUs to p95Us
        }

        val report = StringBuilder()
        report.appendLine("\n=== Persistence Optimization Benchmark (median / p95 in us) ===")
        for (size in sizes) {
            val h = createHarness()
            val conv = buildSyntheticConversation(nodeCount = size, isConsolidated = true)
            h.repo.insertConversation(conv)
            h.consolidatedIds.add(conv.id.toString())

            // 1. Metadata update: baseline vs optimized
            val baseMeta = measureUs {
                h.dao.update(h.repo.conversationToConversationEntity(conv.copy(title = "New Title")))
            }
            h.metrics.reset()
            val optMeta = measureUs {
                h.repo.updateTitleAndBranch(conv.id, "New Title", conv.id, null)
            }
            val optMetaEncodes = h.metrics.messageNodesEncodeCount.get()
            assertEquals(0, optMetaEncodes)

            // 2. Delete: baseline vs optimized
            val baseDel = measureUs {
                val entity = h.repo.conversationToConversationEntity(conv)
                h.dao.delete(entity)
                h.dao.rows[conv.id.toString()] = entity
            }
            h.metrics.reset()
            val optDel = measureUs {
                h.repo.deleteConversation(conv, deleteFiles = false)
            }
            assertEquals(0, h.metrics.messageNodesEncodeCount.get())

            // Re-seed for windowed & consolidated benchmarks
            h.repo.insertConversation(conv)
            h.consolidatedIds.add(conv.id.toString())

            report.appendLine(
                "[$size nodes] Metadata Update: baseline=${"%.1f".format(baseMeta.first)}/${"%.1f".format(baseMeta.second)}us " +
                    "vs optimized=${"%.1f".format(optMeta.first)}/${"%.1f".format(optMeta.second)}us (nodeEncodes=$optMetaEncodes)"
            )
            report.appendLine(
                "[$size nodes] Delete: baseline=${"%.1f".format(baseDel.first)}/${"%.1f".format(baseDel.second)}us " +
                    "vs optimized=${"%.1f".format(optDel.first)}/${"%.1f".format(optDel.second)}us (nodeEncodes=0)"
            )

            if (size > 320) {
                val loaded = h.repo.getConversationById(conv.id)!!
                val baseDraft = measureUs {
                    val prefix = h.repo.loadMessageNodeChunk(conv.id, 0, loaded.loadedNodeStartIndex)!!
                    val merged = loaded.copy(messageNodes = prefix.nodes + loaded.messageNodes, loadedNodeStartIndex = 0)
                    h.dao.update(h.repo.conversationToConversationEntity(merged))
                }
                h.metrics.reset()
                val optDraft = measureUs {
                    h.repo.updateConversation(loaded, contentChanged = true, deferSearchTextRebuild = true)
                }
                assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())
                assertEquals(0, h.metrics.searchTextBuildCount.get())

                // Consolidated check
                h.consolidatedIds.add(conv.id.toString())
                h.dao.updateConsolidatedStatus(conv.id.toString(), true)
                val baseConsol = measureUs {
                    val prev = h.dao.getConversationById(conv.id.toString())?.let(h.repo::conversationEntityToConversation)
                    check(prev != null)
                    val prefix = h.repo.loadMessageNodeChunk(conv.id, 0, loaded.loadedNodeStartIndex)!!
                    val merged = loaded.copy(messageNodes = prefix.nodes + loaded.messageNodes, loadedNodeStartIndex = 0)
                    h.dao.update(h.repo.conversationToConversationEntity(merged))
                }
                h.metrics.reset()
                val optConsol = measureUs {
                    h.repo.updateConversation(loaded, contentChanged = false, deferSearchTextRebuild = true)
                }
                assertEquals(0, h.metrics.decodeMessageNodesFromJsonCount.get())

                report.appendLine(
                    "[$size nodes] Windowed Draft Save: baseline=${"%.1f".format(baseDraft.first)}/${"%.1f".format(baseDraft.second)}us " +
                        "vs optimized=${"%.1f".format(optDraft.first)}/${"%.1f".format(optDraft.second)}us (prefixDecodes=0)"
                )
                report.appendLine(
                    "[$size nodes] Consolidated Save: baseline=${"%.1f".format(baseConsol.first)}/${"%.1f".format(baseConsol.second)}us " +
                        "vs optimized=${"%.1f".format(optConsol.first)}/${"%.1f".format(optConsol.second)}us (decodes=0)"
                )
            }
        }
        println(report.toString())
    }
}
