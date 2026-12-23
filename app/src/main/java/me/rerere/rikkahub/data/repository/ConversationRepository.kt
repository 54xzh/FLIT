package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.model.BuiltInSkills
import android.content.Context
import android.util.Log
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.contentOrNull
import me.rerere.rikkahub.data.db.dao.ChatSearchResultRow
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.ConversationPinAndBranchRow
import me.rerere.rikkahub.data.db.dao.DailyActivityDAO
import me.rerere.rikkahub.data.ai.rag.DecodedEmbeddingCache
import me.rerere.rikkahub.data.db.dao.EmbeddingCacheDAO
import me.rerere.rikkahub.data.db.dao.MemoryConsolidationDao
import me.rerere.rikkahub.data.db.dao.ToolResultArchiveDao
import me.rerere.rikkahub.data.db.dao.ToolResultArchiveChunkDao
import me.rerere.rikkahub.data.db.dao.UsageStatsDAO
import me.rerere.rikkahub.data.db.entity.UsageStatsEntity
import me.rerere.rikkahub.data.db.entity.ConversationEntity
import me.rerere.rikkahub.data.db.entity.DailyActivityEntity
import me.rerere.rikkahub.data.db.entity.MemoryType
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.SessionMemory
import me.rerere.rikkahub.data.model.hasMessagesForConsolidation
import me.rerere.rikkahub.data.model.SessionMemoryPlacement
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.deleteChatFiles
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid

private const val HISTORY_STATS_SCAN_BATCH_SIZE = 32
private const val HISTORY_STATS_MAX_NODE_CHARS = 512 * 1024

class ConversationRepository(
    private val context: Context,
    private val conversationDAO: ConversationDAO,
    private val chatEpisodeDAO: me.rerere.rikkahub.data.db.dao.ChatEpisodeDAO,
    private val memoryConsolidationDao: MemoryConsolidationDao,
    private val toolResultArchiveDao: ToolResultArchiveDao,
    private val toolResultArchiveChunkDao: ToolResultArchiveChunkDao,
    private val embeddingCacheDAO: EmbeddingCacheDAO,
    private val dailyActivityDAO: DailyActivityDAO,
    private val usageStatsDAO: UsageStatsDAO,
    private val memorySummaryRepository: MemorySummaryRepository? = null,
    private val decodedEmbeddingCache: DecodedEmbeddingCache = DecodedEmbeddingCache(),
) {
    private val conversationWriteMutex = Mutex()
    private val unavailableWorkspaceOverrideIds = ConcurrentHashMap.newKeySet<String>()
    private val prefixSearchTextCache = ConcurrentHashMap<String, CachedPrefixSearchText>()

    internal data class PersistenceMetrics(
        val conversationToConversationEntityCount: AtomicInteger = AtomicInteger(0),
        val messageNodesEncodeCount: AtomicInteger = AtomicInteger(0),
        val decodeMessageNodesFromJsonCount: AtomicInteger = AtomicInteger(0),
        val searchTextBuildCount: AtomicInteger = AtomicInteger(0),
        val rawPrefixSpliceCount: AtomicInteger = AtomicInteger(0),
        val rawPrefixSpliceFallbackCount: AtomicInteger = AtomicInteger(0),
    ) {
        fun reset() {
            conversationToConversationEntityCount.set(0)
            messageNodesEncodeCount.set(0)
            decodeMessageNodesFromJsonCount.set(0)
            searchTextBuildCount.set(0)
            rawPrefixSpliceCount.set(0)
            rawPrefixSpliceFallbackCount.set(0)
        }
    }

    internal var persistenceMetrics: PersistenceMetrics? = null

    private data class CachedPrefixSearchText(
        val prefixNodeCount: Int,
        val prefixSearchText: String,
    )

    private data class StorageNodesPayload(
        val nodesJson: String,
        val searchText: String?,
        val existingNodesJson: String?,
        val fallbackFullNodes: List<MessageNode>?,
    )

    internal data class RawNodesSpliceResult(
        val mergedNodesJson: String,
        val prefixRanges: List<IntRange>,
        val prefixEndExclusive: Int,
        val totalNodeCount: Int,
    )

    companion object {
        private const val TAG = "ConversationRepository"
        private const val PAGE_SIZE = 20
        private const val INITIAL_LOAD_SIZE = 40
        private const val MAX_LOADED_MESSAGE_NODES_FOR_HUGE_CHAT = 320
        private const val MAX_PREFIX_SEARCH_TEXT_CACHE_ENTRIES = 64
        private val ISO_DATE_REGEX = Regex("\\d{4}-\\d{2}-\\d{2}")

        internal fun parseJsonArrayElementRanges(json: String): List<IntRange>? {
            val start = json.indexOfFirst { !it.isWhitespace() }
            val end = json.indexOfLast { !it.isWhitespace() }
            if (start < 0 || end <= start || json[start] != '[' || json[end] != ']') {
                return null
            }

            val ranges = mutableListOf<IntRange>()
            var inString = false
            var escaped = false
            var depth = 0
            var elementStart = -1

            for (index in (start + 1) until end) {
                val char = json[index]

                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (char == '\\') {
                        escaped = true
                    } else if (char == '"') {
                        inString = false
                    }
                    continue
                }

                when (char) {
                    '"' -> {
                        if (elementStart < 0) {
                            elementStart = index
                        }
                        inString = true
                    }

                    '{', '[' -> {
                        if (elementStart < 0) {
                            elementStart = index
                        }
                        depth += 1
                    }

                    '}', ']' -> {
                        if (depth <= 0) {
                            return null
                        }
                        depth -= 1
                    }

                    ',' -> {
                        if (depth == 0) {
                            if (elementStart >= 0) {
                                var elementEnd = index - 1
                                while (elementEnd >= elementStart && json[elementEnd].isWhitespace()) {
                                    elementEnd -= 1
                                }
                                if (elementEnd >= elementStart) {
                                    ranges.add(elementStart..elementEnd)
                                }
                            }
                            elementStart = -1
                        }
                    }

                    else -> {
                        if (!char.isWhitespace() && elementStart < 0) {
                            elementStart = index
                        }
                    }
                }
            }

            if (inString || depth != 0) {
                return null
            }

            if (elementStart >= 0) {
                var elementEnd = end - 1
                while (elementEnd >= elementStart && json[elementEnd].isWhitespace()) {
                    elementEnd -= 1
                }
                if (elementEnd >= elementStart) {
                    ranges.add(elementStart..elementEnd)
                }
            }

            return ranges
        }

        internal fun spliceRawNodesJson(
            existingNodesJson: String,
            loadedNodeStartIndex: Int,
            windowNodesJson: String,
            windowNodeCount: Int,
        ): RawNodesSpliceResult? {
            val ranges = parseJsonArrayElementRanges(existingNodesJson) ?: return null
            val safePrefixEnd = loadedNodeStartIndex.coerceIn(0, ranges.size)
            val windowOpen = windowNodesJson.indexOf('[')
            val windowClose = windowNodesJson.lastIndexOf(']')
            if (windowOpen < 0 || windowClose <= windowOpen) {
                return null
            }

            val windowInnerStart = windowOpen + 1
            val windowInnerEnd = windowClose
            var windowHasContent = false
            for (i in windowInnerStart until windowInnerEnd) {
                if (!windowNodesJson[i].isWhitespace()) {
                    windowHasContent = true
                    break
                }
            }

            if (safePrefixEnd == 0) {
                return RawNodesSpliceResult(
                    mergedNodesJson = windowNodesJson,
                    prefixRanges = emptyList(),
                    prefixEndExclusive = 0,
                    totalNodeCount = windowNodeCount,
                )
            }

            var prefixChars = safePrefixEnd - 1
            for (i in 0 until safePrefixEnd) {
                val range = ranges[i]
                prefixChars += (range.last - range.first + 1)
            }
            val estimatedCapacity = prefixChars + (if (windowHasContent) (windowInnerEnd - windowInnerStart + 1) else 0) + 2
            val builder = StringBuilder(estimatedCapacity)
            builder.append('[')
            for (i in 0 until safePrefixEnd) {
                if (i > 0) {
                    builder.append(',')
                }
                val range = ranges[i]
                builder.append(existingNodesJson, range.first, range.last + 1)
            }
            if (windowHasContent) {
                builder.append(',')
                builder.append(windowNodesJson, windowInnerStart, windowInnerEnd)
            }
            builder.append(']')

            return RawNodesSpliceResult(
                mergedNodesJson = builder.toString(),
                prefixRanges = ranges.subList(0, safePrefixEnd),
                prefixEndExclusive = safePrefixEnd,
                totalNodeCount = safePrefixEnd + windowNodeCount,
            )
        }

        internal fun extractVisibleSearchTextFromRawNodesJson(
            nodesJson: String,
            prefixRanges: List<IntRange>,
        ): String? {
            if (prefixRanges.isEmpty()) return ""
            val lines = ArrayList<String>(prefixRanges.size)
            for (range in prefixRanges) {
                val slice = nodesJson.substring(range.first, range.last + 1)
                val nodeObj = runCatching {
                    JsonInstant.parseToJsonElement(slice) as? JsonObject
                }.getOrNull() ?: return null
                val messages = nodeObj["messages"] as? JsonArray ?: continue
                val selectIndex = nodeObj["selectIndex"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
                val selected = messages.getOrNull(selectIndex) as? JsonObject ?: continue
                val parts = selected["parts"] as? JsonArray ?: continue

                val textBuilder = StringBuilder()
                var textPartCount = 0
                for (partElement in parts) {
                    val partObj = partElement as? JsonObject ?: continue
                    val type = partObj["type"]?.jsonPrimitiveOrNull?.contentOrNull
                    if (type == "me.rerere.ai.ui.UIMessagePart.Text") {
                        val partText = partObj["text"]?.jsonPrimitiveOrNull?.contentOrNull ?: continue
                        if (textPartCount > 0) {
                            textBuilder.append('\n')
                        }
                        textBuilder.append(partText)
                        textPartCount += 1
                    }
                }
                val visibleText = textBuilder.toString().trim()
                if (visibleText.isBlank()) continue

                val prefix = when (selected["role"]?.jsonPrimitiveOrNull?.contentOrNull?.lowercase()) {
                    "user" -> "[user]"
                    "assistant" -> "[assistant]"
                    "system" -> "[system]"
                    "tool" -> "[tool]"
                    else -> continue
                }
                lines.add("$prefix $visibleText")
            }
            return lines.joinToString(separator = "\n")
        }

        internal fun combineSearchTexts(prefixText: String, windowText: String): String {
            return when {
                prefixText.isEmpty() -> windowText
                windowText.isEmpty() -> prefixText
                else -> "$prefixText\n$windowText"
            }
        }

        /**
         * 把 [raw]（`explicit_skill_context_ids` 列的 JSON 数组串）里不在 [validNames] 中的条目移除。
         * 返回新的 JSON 数组串；无变化或解析失败时返回 null（表示该行无需更新）。
         *
         * 放 companion 便于单测直接调用（纯 JVM，不依赖 DAO / Android）。
         */
        internal fun rewriteSkillContextsColumnKeepValid(raw: String, validNames: Set<String>): String? {
            val arr = runCatching {
                kotlinx.serialization.json.Json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonArray
            }.getOrNull() ?: return null
            val kept = mutableListOf<String>()
            var changed = false
            for (el in arr) {
                val s = el.jsonPrimitiveOrNull?.contentOrNull ?: continue
                if (s in validNames) {
                    kept.add(s)
                } else {
                    changed = true
                }
            }
            if (!changed) return null
            return JsonInstant.encodeToString(kept)
        }
    }

    data class MessageNodeChunk(
        val nodes: List<MessageNode>,
        val startIndex: Int,
        val endExclusive: Int,
        val totalCount: Int,
    )

    private data class DecodedNodeWindow(
        val nodes: List<MessageNode>,
        val startIndex: Int,
        val totalCount: Int,
    )

    suspend fun getRecentConversations(assistantId: Uuid, limit: Int = 10): List<Conversation> {
        return conversationDAO.getRecentConversationsOfAssistant(
            assistantId = assistantId.toString(),
            limit = limit
        ).map { conversationEntityToConversation(it) }
    }

    suspend fun getTopConversationIdOfAssistant(assistantId: Uuid): Uuid? {
        val id = conversationDAO.getTopConversationIdOfAssistant(assistantId.toString()) ?: return null
        return runCatching { Uuid.parse(id) }.getOrNull()
    }

    fun getConversationsOfAssistant(assistantId: Uuid): Flow<List<Conversation>> {
        return conversationDAO
            .getConversationsOfAssistant(assistantId.toString())
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity)
                }
            }
    }

    fun observePendingConsolidationCount(assistantId: Uuid): Flow<Int> {
        return conversationDAO
            .getUnconsolidatedConversationsOfAssistantFlow(assistantId.toString())
            .map { list ->
                list.count { entity ->
                    val conversation = conversationEntityToConversation(entity)
                    conversation.hasMessagesForConsolidation()
                }
            }
    }

    fun getAllLightConversations(): Flow<List<Conversation>> {
        return conversationDAO.getAllLight()
            .map { list ->
                list.map { conversationSummaryToConversation(it) }
            }
    }

    fun getConversationsOfAssistantPaging(assistantId: Uuid, projectId: Uuid? = null): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.getConversationsOfAssistantPaging(assistantId.toString(), projectId?.toString()) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    suspend fun moveConversationToProject(conversationId: Uuid, projectId: Uuid?) = withContext(Dispatchers.IO) {
        conversationWriteMutex.withLock {
            conversationDAO.updateProjectId(conversationId.toString(), projectId?.toString())
        }
    }

    fun searchConversations(titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversations(titleKeyword)
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity)
                }
            }
    }

    fun searchConversationsPaging(titleKeyword: String): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.searchConversationsPaging(titleKeyword) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun searchConversationsOfAssistant(assistantId: Uuid, titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversationsOfAssistant(assistantId.toString(), titleKeyword)
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity)
                }
            }
    }

    fun searchConversationsOfAssistantPaging(assistantId: Uuid, titleKeyword: String, projectId: Uuid? = null): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.searchConversationsOfAssistantPaging(assistantId.toString(), titleKeyword, projectId?.toString()) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    suspend fun searchChatContentOfAssistant(
        assistantId: Uuid,
        searchText: String,
        limit: Int,
    ): List<ChatSearchResultRow> {
        return conversationDAO.searchChatContentOfAssistant(assistantId.toString(), searchText, limit)
    }

    suspend fun getConversationByIdCatching(uuid: Uuid): Result<Conversation?> {
        return try {
            val entity = conversationDAO.getConversationById(uuid.toString())
            Result.success(entity?.let { conversationEntityToConversation(it) })
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun getConversationById(uuid: Uuid): Conversation? {
        return getConversationByIdCatching(uuid).getOrNull()
    }

    /**
     * 轻量存在性检查：只判断行是否存在，不读取整行、不解码消息 JSON。
     * 保存路径判断 insert/update 用它替代 [getConversationById]，
     * 长对话每次保存可省去一遍全量解码。
     */
    suspend fun conversationExists(uuid: Uuid): Boolean {
        return conversationDAO.exists(uuid.toString())
    }

    suspend fun exportConversationRawJson(conversationId: Uuid): String? = withContext(Dispatchers.IO) {
        val entity = conversationDAO.getConversationById(conversationId.toString()) ?: return@withContext null
        val payload = ConversationRawJsonExport(
            conversation = RawConversationEntity(
                id = entity.id,
                assistantId = entity.assistantId,
                title = entity.title,
                nodes = entity.nodes,
                searchText = entity.searchText,
                searchTextVersion = entity.searchTextVersion,
                createAt = entity.createAt,
                updateAt = entity.updateAt,
                truncateIndex = entity.truncateIndex,
                chatSuggestions = entity.chatSuggestions,
                isPinned = entity.isPinned,
                isConsolidated = entity.isConsolidated,
                enabledModeIds = entity.enabledModeIds,
                explicitSkillContextIds = entity.explicitSkillContextIds,
                contextSummary = entity.contextSummary,
                contextSummaryUpToIndex = entity.contextSummaryUpToIndex,
                lastPruneTime = entity.lastPruneTime,
                lastPruneMessageCount = entity.lastPruneMessageCount,
                lastRefreshTime = entity.lastRefreshTime,
                contextSummaryBoundaries = entity.contextSummaryBoundaries,
                sessionMemories = entity.sessionMemories,
                workspaceOverrideId = entity.workspaceOverrideId,
                workspaceCwd = entity.workspaceCwd,
            )
        )
        JsonInstantPretty.encodeToString(payload)
    }

    suspend fun getPinAndBranchById(conversationId: Uuid): ConversationPinAndBranchRow? = withContext(Dispatchers.IO) {
        conversationDAO.getPinAndBranchById(conversationId.toString())
    }

    suspend fun updatePinStatus(
        conversationId: Uuid,
        isPinned: Boolean,
        updateAt: Instant = Instant.now(),
    ) = withContext(Dispatchers.IO) {
        conversationWriteMutex.withLock {
            conversationDAO.updatePinStatusWithTime(
                id = conversationId.toString(),
                isPinned = isPinned,
                updateAt = updateAt.toEpochMilli(),
            )
        }
    }

    suspend fun updateTitleAndBranch(
        conversationId: Uuid,
        title: String,
        rootId: Uuid,
        branchNumber: Int?,
        updateAt: Instant = Instant.now(),
    ) = withContext(Dispatchers.IO) {
        conversationWriteMutex.withLock {
            conversationDAO.updateTitleAndBranch(
                id = conversationId.toString(),
                title = title,
                rootId = rootId.toString(),
                branchNumber = branchNumber,
                updateAt = updateAt.toEpochMilli(),
            )
        }
    }

    /**
     * 按列更新会话所属助手；若原会话已整合且助手确有变更，则按与 [updateConversation] 一致的域谓词失效并清理旧整合记录。
     * @return 是否触发了记忆整合失效清理。
     */
    suspend fun updateAssistantId(
        conversationId: Uuid,
        assistantId: Uuid,
        updateAt: Instant = Instant.now(),
    ): Boolean = withContext(Dispatchers.IO) {
        conversationWriteMutex.withLock {
            val id = conversationId.toString()
            val newAssistantId = assistantId.toString()
            val meta = conversationDAO.getConsolidationMetaById(id)
            val persistedConsolidated = meta?.isConsolidated == true
            val hasConsolidationHistory = memoryConsolidationDao.hasRecordsOfConversation(id)
            val assistantChanged = meta != null && meta.assistantId != newAssistantId
            val shouldInvalidate = assistantChanged && (persistedConsolidated || hasConsolidationHistory)

            conversationDAO.updateAssistantId(
                id = id,
                assistantId = newAssistantId,
                updateAt = updateAt.toEpochMilli(),
            )
            if (shouldInvalidate) {
                conversationDAO.updateConsolidatedStatus(id, false)
                invalidateConsolidationLocked(
                    conversationId = id,
                    assistantId = newAssistantId,
                    createAtMs = meta.createAt,
                )
            }
            shouldInvalidate
        }
    }

    suspend fun updateEnabledModeIds(
        conversationId: Uuid,
        enabledModeIds: Set<Uuid>,
        updateAt: Instant = Instant.now(),
    ) = withContext(Dispatchers.IO) {
        val enabledModeIdsJson = JsonInstant.encodeToString(enabledModeIds.map { it.toString() })
        conversationWriteMutex.withLock {
            conversationDAO.updateEnabledModeIds(
                id = conversationId.toString(),
                enabledModeIdsJson = enabledModeIdsJson,
                updateAt = updateAt.toEpochMilli(),
            )
        }
    }

    suspend fun updateChatSuggestions(
        conversationId: Uuid,
        suggestions: List<String>,
    ) = withContext(Dispatchers.IO) {
        val suggestionsJson = JsonInstant.encodeToString(suggestions)
        conversationWriteMutex.withLock {
            conversationDAO.updateSuggestions(
                id = conversationId.toString(),
                suggestionsJson = suggestionsJson,
            )
        }
    }

    suspend fun updateContextSummaryMetadata(
        conversationId: Uuid,
        contextSummary: String?,
        contextSummaryUpToIndex: Int,
        lastRefreshTime: Long,
        contextSummaryBoundaries: List<Int>,
    ) = withContext(Dispatchers.IO) {
        val normalizedBoundaries = normalizeContextSummaryBoundaries(contextSummaryBoundaries)
        val boundariesJson = JsonInstant.encodeToString(normalizedBoundaries)
        conversationWriteMutex.withLock {
            conversationDAO.updateContextSummaryMetadata(
                id = conversationId.toString(),
                summary = contextSummary.orEmpty(),
                upToIndex = contextSummaryUpToIndex,
                lastRefreshTime = lastRefreshTime,
                boundariesJson = boundariesJson,
            )
        }
    }

    suspend fun insertConversation(conversation: Conversation) {
        conversationWriteMutex.withLock {
            val conversationToStore = sanitizeWorkspaceOverride(conversation)
            val payload = resolveStoragePayloadLocked(
                conversation = conversationToStore,
                deferSearchTextRebuild = false,
            )
            conversationDAO.insert(
                buildConversationEntity(
                    conversation = conversationToStore,
                    nodesJson = payload.nodesJson,
                    searchText = payload.searchText.orEmpty(),
                )
            )
        }
    }

    suspend fun updateConversation(
        conversation: Conversation,
        preserveConsolidation: Boolean = false,
        contentChanged: Boolean? = null,
        deferSearchTextRebuild: Boolean = false,
    ) {
        conversationWriteMutex.withLock {
            val conversationToStore = sanitizeWorkspaceOverride(conversation)
            val conversationId = conversationToStore.id.toString()
            val meta = conversationDAO.getConsolidationMetaById(conversationId)
            val persistedConsolidated = meta?.isConsolidated == true
            val hasConsolidationHistory = memoryConsolidationDao.hasRecordsOfConversation(conversationId)
            val payload = resolveStoragePayloadLocked(
                conversation = conversationToStore,
                deferSearchTextRebuild = deferSearchTextRebuild,
            )

            // A worker updates the database directly. Any later UI snapshot may still
            // carry false, so consult persisted state before deciding whether it changed.
            val shouldInvalidateConsolidation = if (!preserveConsolidation && (persistedConsolidated || hasConsolidationHistory)) {
                when {
                    contentChanged != null -> contentChanged
                    meta == null -> false
                    meta.assistantId != conversationToStore.assistantId.toString() -> true
                    meta.truncateIndex != conversationToStore.truncateIndex -> true
                    meta.nodesLength != payload.nodesJson.length -> true
                    else -> {
                        val existingNodes = payload.existingNodesJson ?: conversationDAO.getNodesById(conversationId)
                        when {
                            existingNodes == null -> false
                            existingNodes == payload.nodesJson -> false
                            else -> {
                                val previousNodes = decodeMessageNodesFromJson(existingNodes)
                                val currentNodes = payload.fallbackFullNodes
                                    ?: if (conversationToStore.loadedNodeStartIndex > 0) {
                                        decodeMessageNodesFromJson(payload.nodesJson)
                                    } else {
                                        conversationToStore.messageNodes
                                    }
                                previousNodes != currentNodes
                            }
                        }
                    }
                }
            } else {
                false
            }

            val finalIsConsolidated = when {
                shouldInvalidateConsolidation -> false
                (persistedConsolidated || hasConsolidationHistory) && !conversationToStore.isConsolidated -> true
                else -> conversationToStore.isConsolidated
            }

            val entityConversation = if (finalIsConsolidated == conversationToStore.isConsolidated) {
                conversationToStore
            } else {
                conversationToStore.copy(isConsolidated = finalIsConsolidated)
            }

            if (deferSearchTextRebuild) {
                updateConversationWithoutSearchTextLocked(
                    conversation = entityConversation,
                    nodesJson = payload.nodesJson,
                )
            } else {
                conversationDAO.update(
                    buildConversationEntity(
                        conversation = entityConversation,
                        nodesJson = payload.nodesJson,
                        searchText = payload.searchText.orEmpty(),
                    )
                )
            }

            // Invalidation Logic: If a consolidated conversation is updated (e.g. new message),
            // we must invalidate the old memory episode to allow re-consolidation.
            if (shouldInvalidateConsolidation) {
                invalidateConsolidationLocked(
                    conversationId = conversationId,
                    assistantId = conversationToStore.assistantId.toString(),
                    createAtMs = conversationToStore.createAt.toEpochMilli(),
                )
            }
        }
    }

    private suspend fun invalidateConsolidationLocked(
        conversationId: String,
        assistantId: String,
        createAtMs: Long,
    ) {
        // Delete the old episode based on conversation ID if possible.
        // If deletion by ID returns 0 (e.g. legacy episode without conversationId),
        // fallback to best-effort deletion based on time range.
        val removedEpisodes = chatEpisodeDAO.getEpisodesByConversationId(conversationId)
        val deletedCount = chatEpisodeDAO.deleteEpisodeByConversationId(conversationId)
        removedEpisodes.forEach { episode ->
            embeddingCacheDAO.deleteByMemoryId(episode.id, MemoryType.EPISODIC)
            decodedEmbeddingCache.evictByMemoryId(MemoryType.EPISODIC, episode.id)
            memorySummaryRepository?.recordChange(
                episode.assistantId,
                MemoryType.EPISODIC,
                episode.id,
                me.rerere.rikkahub.data.db.entity.MemorySummaryChangeType.DELETED,
            )
        }
        if (deletedCount == 0) {
            val fallbackEpisodes = chatEpisodeDAO.getEpisodesByTimeRange(
                assistantId = assistantId,
                startTime = createAtMs,
                endTime = Long.MAX_VALUE,
            )
            chatEpisodeDAO.deleteEpisodeByTimeRange(
                assistantId = assistantId,
                startTime = createAtMs,
                endTime = Long.MAX_VALUE,
            )
            fallbackEpisodes.forEach { episode ->
                embeddingCacheDAO.deleteByMemoryId(episode.id, MemoryType.EPISODIC)
                decodedEmbeddingCache.evictByMemoryId(MemoryType.EPISODIC, episode.id)
                memorySummaryRepository?.recordChange(
                    episode.assistantId,
                    MemoryType.EPISODIC,
                    episode.id,
                    me.rerere.rikkahub.data.db.entity.MemorySummaryChangeType.DELETED,
                )
            }
        }
        memoryConsolidationDao.deleteRecordsOfConversation(conversationId)
    }

    private suspend fun updateConversationWithoutSearchTextLocked(
        conversation: Conversation,
        nodesJson: String,
    ) {
        val normalizedSummaryBoundaries = normalizeContextSummaryBoundaries(
            conversation.contextSummaryBoundaries
        )
        conversationDAO.updateWithoutSearchText(
            id = conversation.id.toString(),
            assistantId = conversation.assistantId.toString(),
            title = conversation.title,
            nodes = nodesJson,
            createAt = conversation.createAt.toEpochMilli(),
            updateAt = conversation.updateAt.toEpochMilli(),
            truncateIndex = conversation.truncateIndex,
            chatSuggestions = JsonInstant.encodeToString(conversation.chatSuggestions),
            isPinned = conversation.isPinned,
            isConsolidated = conversation.isConsolidated,
            enabledModeIds = JsonInstant.encodeToString(conversation.enabledModeIds.map { it.toString() }),
            explicitSkillContextIds = JsonInstant.encodeToString(conversation.explicitSkillContexts.toList()),
            rootId = conversation.rootId.toString(),
            branchNumber = conversation.branchNumber,
            contextSummary = conversation.contextSummary.orEmpty(),
            contextSummaryUpToIndex = conversation.contextSummaryUpToIndex,
            lastPruneTime = conversation.lastPruneTime,
            lastPruneMessageCount = conversation.lastPruneMessageCount,
            lastRefreshTime = conversation.lastRefreshTime,
            contextSummaryBoundaries = JsonInstant.encodeToString(normalizedSummaryBoundaries),
            sessionMemories = JsonInstant.encodeToString(conversation.sessionMemories),
            workspaceOverrideId = conversation.workspaceOverrideId,
            workspaceCwd = me.rerere.rikkahub.data.model.normalizeWorkspaceCwd(conversation.workspaceCwd),
            projectId = conversation.projectId?.toString(),
        )
    }

    /**
     * 工作区删除后，阻止任何已取得的旧会话快照把该覆写重新写回。
     *
     * 标记与列清理和完整会话写入共用同一把锁：清理前完成的写入会被随后清掉，
     * 清理后到达的旧写入则会先经 [sanitizeWorkspaceOverride] 移除失效值。
     */
    suspend fun clearWorkspaceOverrideByWorkspaceId(workspaceId: String) {
        conversationWriteMutex.withLock {
            unavailableWorkspaceOverrideIds.add(workspaceId)
            conversationDAO.clearWorkspaceOverrideByWorkspaceId(workspaceId)
        }
    }

    /** 供内存会话更新复用同一份失效工作区判定，避免旧快照在内存中恢复已删除的覆写。 */
    fun sanitizeWorkspaceOverride(conversation: Conversation): Conversation {
        val workspaceOverrideUnavailable = conversation.workspaceOverrideId
            ?.let(unavailableWorkspaceOverrideIds::contains)
            ?: false
        return if (workspaceOverrideUnavailable) {
            conversation.copy(workspaceOverrideId = null, workspaceCwd = null)
        } else {
            conversation
        }
    }

    private fun hasConversationContentChanged(
        previous: Conversation,
        current: Conversation,
    ): Boolean {
        return previous.assistantId != current.assistantId ||
            previous.messageNodes != current.messageNodes ||
            previous.truncateIndex != current.truncateIndex
    }

    /**
     * 从持久计数器领取分支编号，再写入新分支。编号领取后只增不减。
     */
    suspend fun insertForkConversation(
        rootId: Uuid,
        buildConversation: (branchNumber: Int) -> Conversation,
    ): Conversation = withContext(Dispatchers.IO) {
        val branchNumber = conversationDAO.reserveNextBranchNumber(rootId.toString())
        val preparedConversation = prepareConversationForStorage(buildConversation(branchNumber))
        conversationWriteMutex.withLock {
            val conversationToStore = sanitizeWorkspaceOverride(preparedConversation)
            conversationDAO.insert(conversationToConversationEntity(conversationToStore))
            conversationToStore
        }
    }

    /**
     * 取某棵分支树根会话的标题（干净标题，不带「分支N · 」前缀），供子分支创建时继承后缀用。
     * 根会话 title 本就不含前缀，直接返回; 找不到根时返回 null（调用方回退到源会话标题）。
     */
    suspend fun getRootTitle(rootId: Uuid): String? = withContext(Dispatchers.IO) {
        conversationDAO.getTitleById(rootId.toString())
    }

    /**
     * 重命名脱离: 把某条会话提升为独立树的根(rootId 改为自身、清空 branchNumber)。
     * 用于手动改名 / AI 重新生成标题后, 使其不再属于原分支树; 之后从它分叉视为开新树、从 1 开始计数。
     */
    suspend fun detachBranch(conversationId: Uuid) = withContext(Dispatchers.IO) {
        conversationDAO.detachBranch(conversationId.toString(), conversationId.toString())
    }

    suspend fun deleteConversation(conversation: Conversation, deleteFiles: Boolean = true) {
        val conversationId = conversation.id.toString()
        prefixSearchTextCache.remove(conversationId)
        conversationDAO.deleteById(conversationId)
        val removedEpisodes = chatEpisodeDAO.getEpisodesByConversationId(conversationId)
        chatEpisodeDAO.deleteEpisodeByConversationId(conversationId)
        removedEpisodes.forEach { episode ->
            embeddingCacheDAO.deleteByMemoryId(episode.id, MemoryType.EPISODIC)
            decodedEmbeddingCache.evictByMemoryId(MemoryType.EPISODIC, episode.id)
            memorySummaryRepository?.recordChange(
                episode.assistantId,
                MemoryType.EPISODIC,
                episode.id,
                me.rerere.rikkahub.data.db.entity.MemorySummaryChangeType.DELETED,
            )
        }
        memoryConsolidationDao.deleteRecordsOfConversation(conversationId)

        val toolResultIds = toolResultArchiveDao.getIdsByConversationId(conversationId)
        toolResultArchiveDao.deleteByConversationId(conversationId)
        if (toolResultIds.isNotEmpty()) {
            embeddingCacheDAO.deleteByMemoryIds(MemoryType.TOOL_RESULT, toolResultIds)
            decodedEmbeddingCache.evictByMemoryIds(MemoryType.TOOL_RESULT, toolResultIds)
        }

        val toolResultChunkIds = toolResultArchiveChunkDao.getIdsByConversationId(conversationId)
        toolResultArchiveChunkDao.deleteByConversationId(conversationId)
        if (toolResultChunkIds.isNotEmpty()) {
            embeddingCacheDAO.deleteByMemoryIds(MemoryType.TOOL_RESULT_CHUNK, toolResultChunkIds)
            decodedEmbeddingCache.evictByMemoryIds(MemoryType.TOOL_RESULT_CHUNK, toolResultChunkIds)
        }

        if (deleteFiles) {
            context.deleteChatFiles(conversation.files)
        }
    }

    suspend fun deleteConversationById(conversationId: String, deleteFiles: Boolean = true) {
        prefixSearchTextCache.remove(conversationId)
        val entity = if (deleteFiles) {
            conversationDAO.getConversationById(conversationId)
        } else {
            null
        }

        conversationDAO.deleteById(conversationId)
        val removedEpisodes = chatEpisodeDAO.getEpisodesByConversationId(conversationId)
        chatEpisodeDAO.deleteEpisodeByConversationId(conversationId)
        removedEpisodes.forEach { episode ->
            embeddingCacheDAO.deleteByMemoryId(episode.id, MemoryType.EPISODIC)
            decodedEmbeddingCache.evictByMemoryId(MemoryType.EPISODIC, episode.id)
            memorySummaryRepository?.recordChange(
                episode.assistantId,
                MemoryType.EPISODIC,
                episode.id,
                me.rerere.rikkahub.data.db.entity.MemorySummaryChangeType.DELETED,
            )
        }
        memoryConsolidationDao.deleteRecordsOfConversation(conversationId)

        val toolResultIds = toolResultArchiveDao.getIdsByConversationId(conversationId)
        toolResultArchiveDao.deleteByConversationId(conversationId)
        if (toolResultIds.isNotEmpty()) {
            embeddingCacheDAO.deleteByMemoryIds(MemoryType.TOOL_RESULT, toolResultIds)
            decodedEmbeddingCache.evictByMemoryIds(MemoryType.TOOL_RESULT, toolResultIds)
        }

        val toolResultChunkIds = toolResultArchiveChunkDao.getIdsByConversationId(conversationId)
        toolResultArchiveChunkDao.deleteByConversationId(conversationId)
        if (toolResultChunkIds.isNotEmpty()) {
            embeddingCacheDAO.deleteByMemoryIds(MemoryType.TOOL_RESULT_CHUNK, toolResultChunkIds)
            decodedEmbeddingCache.evictByMemoryIds(MemoryType.TOOL_RESULT_CHUNK, toolResultChunkIds)
        }

        if (deleteFiles && entity != null) {
            val conversation = conversationEntityToConversation(entity)
            context.deleteChatFiles(conversation.files)
        }
    }

    suspend fun deleteConversationOfAssistant(assistantId: Uuid, deleteFiles: Boolean = true) {
        getConversationsOfAssistant(assistantId).first().forEach { conversation ->
            deleteConversation(conversation, deleteFiles = deleteFiles)
        }
    }

    fun conversationToConversationEntity(conversation: Conversation): ConversationEntity {
        persistenceMetrics?.conversationToConversationEntityCount?.incrementAndGet()
        val nodesJson = encodeMessageNodes(conversation.messageNodes)
        val searchText = buildVisibleSearchText(conversation.messageNodes)
        return buildConversationEntity(
            conversation = conversation,
            nodesJson = nodesJson,
            searchText = searchText,
        )
    }

    private fun buildConversationEntity(
        conversation: Conversation,
        nodesJson: String,
        searchText: String,
    ): ConversationEntity {
        val normalizedSummaryBoundaries = normalizeContextSummaryBoundaries(
            conversation.contextSummaryBoundaries
        )
        return ConversationEntity(
            id = conversation.id.toString(),
            title = conversation.title,
            nodes = nodesJson,
            searchText = searchText,
            searchTextVersion = CONVERSATION_SEARCH_TEXT_VERSION,
            createAt = conversation.createAt.toEpochMilli(),
            updateAt = conversation.updateAt.toEpochMilli(),
            assistantId = conversation.assistantId.toString(),
            truncateIndex = conversation.truncateIndex,
            chatSuggestions = JsonInstant.encodeToString(conversation.chatSuggestions),
            isPinned = conversation.isPinned,
            isConsolidated = conversation.isConsolidated,
            enabledModeIds = JsonInstant.encodeToString(conversation.enabledModeIds.map { it.toString() }),
            explicitSkillContextIds = JsonInstant.encodeToString(conversation.explicitSkillContexts.toList()),
            rootId = conversation.rootId.toString(),
            branchNumber = conversation.branchNumber,
            contextSummary = conversation.contextSummary.orEmpty(),
            contextSummaryUpToIndex = conversation.contextSummaryUpToIndex,
            lastPruneTime = conversation.lastPruneTime,
            lastPruneMessageCount = conversation.lastPruneMessageCount,
            lastRefreshTime = conversation.lastRefreshTime,
            contextSummaryBoundaries = JsonInstant.encodeToString(normalizedSummaryBoundaries),
            sessionMemories = JsonInstant.encodeToString(conversation.sessionMemories),
            workspaceOverrideId = conversation.workspaceOverrideId,
            workspaceCwd = me.rerere.rikkahub.data.model.normalizeWorkspaceCwd(conversation.workspaceCwd),
            projectId = conversation.projectId?.toString(),
        )
    }

    private fun encodeMessageNodes(nodes: List<MessageNode>): String {
        persistenceMetrics?.messageNodesEncodeCount?.incrementAndGet()
        return JsonInstant.encodeToString(nodes)
    }

    private fun buildVisibleSearchText(nodes: List<MessageNode>): String {
        persistenceMetrics?.searchTextBuildCount?.incrementAndGet()
        return buildConversationVisibleSearchText(nodes)
    }

    fun conversationEntityToConversation(conversationEntity: ConversationEntity): Conversation {
        val decodedWindow = decodeMessageNodesSafely(conversationEntity.nodes)
        val messageNodes = decodedWindow.nodes
        val enabledModeIds = try {
            JsonInstant.decodeFromString<List<String>>(conversationEntity.enabledModeIds)
                .map { Uuid.parse(it) }
                .toSet()
        } catch (_: Exception) {
            emptySet()
        }
        val explicitSkillContexts = try {
            JsonInstant.decodeFromString<List<String>>(conversationEntity.explicitSkillContextIds).toSet()
        } catch (_: Exception) {
            emptySet()
        }
        val parsedSummaryBoundaries = try {
            JsonInstant.decodeFromString<List<Int>>(conversationEntity.contextSummaryBoundaries)
        } catch (_: Exception) {
            emptyList()
        }
        val summaryBoundaries = normalizeContextSummaryBoundaries(parsedSummaryBoundaries)
        val sessionMemories = decodeSessionMemories(conversationEntity.sessionMemories)
        return Conversation(
            id = Uuid.parse(conversationEntity.id),
            title = conversationEntity.title,
            messageNodes = messageNodes,
            createAt = Instant.ofEpochMilli(conversationEntity.createAt),
            updateAt = Instant.ofEpochMilli(conversationEntity.updateAt),
            assistantId = Uuid.parse(conversationEntity.assistantId),
            truncateIndex = conversationEntity.truncateIndex,
            chatSuggestions = JsonInstant.decodeFromString(conversationEntity.chatSuggestions),
            isPinned = conversationEntity.isPinned,
            isConsolidated = conversationEntity.isConsolidated,
            enabledModeIds = enabledModeIds,
            explicitSkillContexts = explicitSkillContexts,
            rootId = runCatching { Uuid.parse(conversationEntity.rootId) }.getOrElse { Uuid.parse(conversationEntity.id) },
            branchNumber = conversationEntity.branchNumber,
            contextSummary = conversationEntity.contextSummary.takeIf { it.isNotBlank() },
            contextSummaryUpToIndex = conversationEntity.contextSummaryUpToIndex,
            lastPruneTime = conversationEntity.lastPruneTime,
            lastPruneMessageCount = conversationEntity.lastPruneMessageCount,
            lastRefreshTime = conversationEntity.lastRefreshTime,
            contextSummaryBoundaries = summaryBoundaries,
            sessionMemories = sessionMemories,
            workspaceOverrideId = conversationEntity.workspaceOverrideId,
            workspaceCwd = me.rerere.rikkahub.data.model.normalizeWorkspaceCwd(conversationEntity.workspaceCwd),
            loadedNodeStartIndex = decodedWindow.startIndex,
            totalMessageNodeCount = decodedWindow.totalCount,
            projectId = conversationEntity.projectId?.let { runCatching { Uuid.parse(it) }.getOrNull() },
        )
    }

    private fun decodeSessionMemories(raw: String): List<SessionMemory> {
        return runCatching {
            JsonInstant.decodeFromString<List<SessionMemory>>(raw)
        }.getOrElse {
            val array = runCatching { JsonInstant.parseToJsonElement(raw) as? JsonArray }
                .getOrNull()
                ?: return emptyList()
            array.mapIndexedNotNull { index, element ->
                val obj = element as? JsonObject ?: return@mapIndexedNotNull null
                val content = obj["content"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?: return@mapIndexedNotNull null
                if (content.isBlank()) return@mapIndexedNotNull null
                val createdAt = obj["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L
                SessionMemory(
                    id = index + 1,
                    content = content,
                    createdAt = createdAt,
                    updatedAt = obj["updatedAt"]?.jsonPrimitive?.longOrNull ?: createdAt,
                    placement = SessionMemoryPlacement.fromToolValue(
                        obj["placement"]?.jsonPrimitive?.contentOrNull
                    ),
                )
            }
        }
    }

    suspend fun loadOlderMessageNodeChunk(
        conversationId: Uuid,
        beforeIndexExclusive: Int,
        limit: Int,
    ): MessageNodeChunk? {
        val safeLimit = limit.coerceAtLeast(1)
        val safeBefore = beforeIndexExclusive.coerceAtLeast(0)
        val start = (safeBefore - safeLimit).coerceAtLeast(0)
        return loadMessageNodeChunk(
            conversationId = conversationId,
            startInclusive = start,
            endExclusive = safeBefore,
        )
    }

    suspend fun loadMessageNodeChunk(
        conversationId: Uuid,
        startInclusive: Int,
        endExclusive: Int,
    ): MessageNodeChunk? = withContext(Dispatchers.IO) {
        val nodesJson = conversationDAO.getNodesById(conversationId.toString()) ?: return@withContext null
        val ranges = parseJsonArrayElementRanges(nodesJson)
        if (ranges != null) {
            val total = ranges.size
            val safeStart = startInclusive.coerceIn(0, total)
            val safeEnd = endExclusive.coerceIn(safeStart, total)
            val selectedRanges = if (safeStart < safeEnd) {
                ranges.subList(safeStart, safeEnd)
            } else {
                emptyList()
            }
            val sliceJson = buildJsonArrayFromRanges(nodesJson, selectedRanges)
            val nodes = decodeMessageNodesFromJson(sliceJson)
            return@withContext MessageNodeChunk(
                nodes = nodes,
                startIndex = safeStart,
                endExclusive = safeEnd,
                totalCount = total,
            )
        }

        val allNodes = decodeMessageNodesFromJson(nodesJson)
        val total = allNodes.size
        val safeStart = startInclusive.coerceIn(0, total)
        val safeEnd = endExclusive.coerceIn(safeStart, total)
        val slicedNodes = if (safeStart < safeEnd) {
            allNodes.subList(safeStart, safeEnd)
        } else {
            emptyList()
        }
        return@withContext MessageNodeChunk(
            nodes = slicedNodes,
            startIndex = safeStart,
            endExclusive = safeEnd,
            totalCount = total,
        )
    }

    fun getPinnedConversations(): Flow<List<Conversation>> {
        return conversationDAO
            .getPinnedConversations()
            .map { flow ->
                flow.map { entity ->
                    conversationEntityToConversation(entity)
                }
            }
    }

    suspend fun togglePinStatus(conversationId: Uuid, currentIsPinned: Boolean) {
        conversationDAO.updatePinStatus(
            id = conversationId.toString(),
            isPinned = !currentIsPinned
        )
    }

    suspend fun markAsConsolidated(conversationId: Uuid) {
        conversationDAO.updateConsolidatedStatus(
            id = conversationId.toString(),
            isConsolidated = true
        )
    }

    suspend fun markAsNotConsolidated(conversationId: Uuid) {
        conversationDAO.updateConsolidatedStatus(
            id = conversationId.toString(),
            isConsolidated = false
        )
    }

    suspend fun getEpisodeCount(): Int {
        return chatEpisodeDAO.getCount()
    }

    fun getEpisodeCountFlow(): Flow<Int> {
        return chatEpisodeDAO.getCountFlow()
    }

    fun getAllConversations(): Flow<List<Conversation>> {
        return conversationDAO.getAll()
            .map { list ->
                list.map { conversationEntityToConversation(it) }
            }
    }

    // Optimized stats queries - delegate to SQL for performance
    fun getConversationCountFlow(): Flow<Int> = conversationDAO.getConversationCountFlow()

    fun getDistinctUpdateDatesFlow(): Flow<List<String>> = conversationDAO.getDistinctUpdateDatesFlow()

    fun getMostActiveAssistantIdFlow(): Flow<String?> = conversationDAO.getMostActiveAssistantFlow()
        .map { it?.assistantId }

    // ===== Daily Activity Tracking (for persistent streaks) =====

    /**
     * Record that the user was active today (sent a message).
     * This persists independently of conversations, so streak data
     * is preserved even when chats are deleted.
     */
    suspend fun recordDailyActivity() = withContext(Dispatchers.IO) {
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        dailyActivityDAO.recordActivity(today)
    }

    /**
     * Get all activity dates for streak calculation.
     * Returns dates in ISO format (YYYY-MM-DD), ordered most recent first.
     */
    fun getDailyActivityDatesFlow(): Flow<List<String>> = dailyActivityDAO.getAllDatesFlow()

    /**
     * Get all daily activity entries (most recent first).
     */
    fun getDailyActivitiesFlow(): Flow<List<DailyActivityEntity>> = dailyActivityDAO.getAllActivitiesFlow()

    /**
     * Reconstruct missing historical activity days from conversation history.
     * This is safe to run repeatedly and fills gaps caused by imports/restores.
     */
    suspend fun backfillDailyActivityFromConversationHistoryIfNeeded() {
        val total = conversationDAO.getConversationCount()
        if (total <= 0) return

        val existingDates = dailyActivityDAO.getAllDatesFlow().first().toHashSet()
        val dateCounts = mutableMapOf<String, Int>()
        val formatter = DateTimeFormatter.ISO_LOCAL_DATE

        var offset = 0
        while (offset < total) {
            val batch = conversationDAO.getHistoryBatchForStats(
                limit = HISTORY_STATS_SCAN_BATCH_SIZE,
                offset = offset,
                maxNodeChars = HISTORY_STATS_MAX_NODE_CHARS
            )
            if (batch.isEmpty()) break

            batch.forEach { entity ->
                val fallbackDate = Instant.ofEpochMilli(entity.createAt)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()
                    .format(formatter)

                val selectedDates = extractSelectedMessageDates(entity.nodes)
                if (selectedDates.isEmpty()) {
                    dateCounts[fallbackDate] = (dateCounts[fallbackDate] ?: 0) + 1
                } else {
                    selectedDates.forEach { date ->
                        dateCounts[date] = (dateCounts[date] ?: 0) + 1
                    }
                }
            }

            offset += batch.size
        }

        if (dateCounts.isEmpty()) return
        if (dateCounts.keys.all { it in existingDates }) return

        dateCounts.forEach { (date, count) ->
            val timestamp = runCatching {
                LocalDate.parse(date, formatter)
                    .atStartOfDay()
                    .toEpochSecond(java.time.ZoneOffset.UTC) * 1000
            }.getOrDefault(System.currentTimeMillis())
            dailyActivityDAO.insertBackfilledActivityIfMissing(
                date = date,
                count = count,
                timestamp = timestamp
            )
            dailyActivityDAO.mergeBackfilledActivity(
                date = date,
                count = count,
                timestamp = timestamp
            )
        }
    }

    // ===== Persistent Usage Stats =====

    suspend fun initUsageStats() {
        usageStatsDAO.initIfEmpty()
    }

    fun getUsageStatsFlow(): Flow<UsageStatsEntity?> = usageStatsDAO.getStatsFlow()

    fun getUsageStatsLast12MonthsFlow(): Flow<UsageStatsEntity> {
        val today = LocalDate.now()
        val windowStart = today.withDayOfMonth(1).minusMonths(11)
        val zoneId = ZoneId.systemDefault()
        val windowStartMs = windowStart.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val windowEndMs = today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val formatter = DateTimeFormatter.ISO_LOCAL_DATE

        return combine(
            conversationDAO.getConversationCountCreatedBetweenFlow(windowStartMs, windowEndMs),
            dailyActivityDAO.getAllActivityFlow(),
            usageStatsDAO.getStatsFlow()
        ) { conversationCountInWindow, allActivity, persistedStats ->
            val messagesFromActivityInWindow = allActivity.sumOf { entity ->
                val date = runCatching { LocalDate.parse(entity.date, formatter) }.getOrNull()
                if (date != null && !date.isBefore(windowStart) && !date.isAfter(today)) {
                    entity.messageCount.toLong()
                } else {
                    0L
                }
            }

            val fallbackMessageCount = persistedStats?.totalMessages ?: 0L
            val messageCount = if (messagesFromActivityInWindow > 0L) {
                messagesFromActivityInWindow
            } else {
                fallbackMessageCount
            }

            // Avoid parsing all conversation JSON on stats page entry. Large histories can exceed
            // CursorWindow or heap limits, so token cards use the persistent accumulator instead.
            UsageStatsEntity(
                id = 1,
                totalConversations = conversationCountInWindow.toLong(),
                totalMessages = messageCount,
                inputTokens = persistedStats?.inputTokens ?: 0L,
                outputTokens = persistedStats?.outputTokens ?: 0L,
                cachedTokens = persistedStats?.cachedTokens ?: 0L,
                appLaunches = persistedStats?.appLaunches ?: 0L
            )
        }
    }

    suspend fun backfillUsageStatsFromHistoryIfNeeded() {
        usageStatsDAO.initIfEmpty()
        val currentStats = usageStatsDAO.getStats() ?: return
        val conversationCount = conversationDAO.getConversationCountFlow().first().toLong()

        if (conversationCount <= 0L) return

        val needsConversationBackfill = currentStats.totalConversations < conversationCount
        val hasNoTokenHistory = currentStats.inputTokens <= 0L &&
            currentStats.outputTokens <= 0L &&
            currentStats.cachedTokens <= 0L

        if (!needsConversationBackfill && !hasNoTokenHistory) return

        var historicalTotals = HistoricalUsageTotals()
        var offset = 0
        while (offset.toLong() < conversationCount) {
            val batch = conversationDAO.getHistoryBatchForStats(
                limit = HISTORY_STATS_SCAN_BATCH_SIZE,
                offset = offset,
                maxNodeChars = HISTORY_STATS_MAX_NODE_CHARS
            )
            if (batch.isEmpty()) break

            batch.forEach { entity ->
                historicalTotals += extractHistoricalUsage(entity.nodes)
            }

            offset += batch.size
        }

        val messagesFromActivity = runCatching { dailyActivityDAO.getTotalMessageCountFlow().first() }
            .getOrDefault(0L)
        val bestMessageCount = maxOf(messagesFromActivity, historicalTotals.selectedMessageCount.toLong())

        usageStatsDAO.overwriteCoreStats(
            totalConversations = maxOf(currentStats.totalConversations, conversationCount),
            totalMessages = maxOf(currentStats.totalMessages, bestMessageCount),
            inputTokens = maxOf(currentStats.inputTokens, historicalTotals.inputTokens),
            outputTokens = maxOf(currentStats.outputTokens, historicalTotals.outputTokens),
            cachedTokens = maxOf(currentStats.cachedTokens, historicalTotals.cachedTokens)
        )
    }

    fun getAllDailyActivityFlow() = dailyActivityDAO.getAllActivityFlow()

    suspend fun incrementConversationCount() {
        usageStatsDAO.incrementConversations()
    }

    suspend fun addTokenUsage(inputTokens: Long, outputTokens: Long, cachedTokens: Long) {
        usageStatsDAO.addTokenUsage(inputTokens, outputTokens, cachedTokens)
    }

    suspend fun incrementMessageCount(count: Int = 1) {
        usageStatsDAO.incrementMessages(count)
    }

    suspend fun incrementAppLaunches() {
        usageStatsDAO.incrementAppLaunches()
    }

    private fun extractHistoricalUsage(
        nodesJson: String,
        windowStart: LocalDate? = null,
        windowEnd: LocalDate? = null,
        fallbackDate: LocalDate? = null
    ): HistoricalUsageTotals {
        val root = runCatching { JsonInstant.parseToJsonElement(nodesJson) }.getOrNull()
        if (root !is JsonArray) return HistoricalUsageTotals()

        var inputTokens = 0L
        var outputTokens = 0L
        var cachedTokens = 0L
        var selectedMessageCount = 0

        root.forEach { nodeElement ->
            val node = nodeElement as? JsonObject ?: return@forEach
            val messages = node["messages"] as? JsonArray ?: return@forEach
            if (messages.isEmpty()) return@forEach

            val selectedIndex = node["selectIndex"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
            val selectedMessage = (messages.getOrNull(selectedIndex) ?: messages.lastOrNull()) as? JsonObject
                ?: return@forEach

            val messageDate = parseDateString(
                selectedMessage["createdAt"]?.jsonPrimitiveOrNull?.contentOrNull
            )?.let { runCatching { LocalDate.parse(it, DateTimeFormatter.ISO_LOCAL_DATE) }.getOrNull() }
                ?: fallbackDate
            if (windowStart != null) {
                if (messageDate == null || messageDate.isBefore(windowStart)) return@forEach
            }
            if (windowEnd != null) {
                if (messageDate == null || messageDate.isAfter(windowEnd)) return@forEach
            }

            selectedMessageCount += 1

            val usage = selectedMessage["usage"] as? JsonObject ?: return@forEach
            inputTokens += usage.readUsageValue("promptTokens", "inputTokens", "prompt_tokens", "input_tokens")
            outputTokens += usage.readUsageValue(
                "completionTokens",
                "outputTokens",
                "completion_tokens",
                "output_tokens"
            )
            cachedTokens += usage.readUsageValue("cachedTokens", "cached_tokens")
        }

        return HistoricalUsageTotals(
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            cachedTokens = cachedTokens,
            selectedMessageCount = selectedMessageCount
        )
    }

    private fun JsonObject.readUsageValue(vararg keys: String): Long {
        keys.forEach { key ->
            val value = this[key]?.jsonPrimitiveOrNull?.contentOrNull?.toLongOrNull()
            if (value != null) return value
        }
        return 0L
    }

    private fun extractSelectedMessageDates(nodesJson: String): List<String> {
        val root = runCatching { JsonInstant.parseToJsonElement(nodesJson) }.getOrNull()
        if (root !is JsonArray) return emptyList()

        return root.mapNotNull { nodeElement ->
            val node = nodeElement as? JsonObject ?: return@mapNotNull null
            val messages = node["messages"] as? JsonArray ?: return@mapNotNull null
            if (messages.isEmpty()) return@mapNotNull null

            val selectedIndex = node["selectIndex"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
            val selectedMessage = (messages.getOrNull(selectedIndex) ?: messages.lastOrNull()) as? JsonObject
                ?: return@mapNotNull null
            parseDateString(selectedMessage["createdAt"]?.jsonPrimitiveOrNull?.contentOrNull)
        }
    }

    private fun parseDateString(raw: String?): String? {
        val match = raw?.let { ISO_DATE_REGEX.find(it)?.value } ?: return null
        return runCatching { LocalDate.parse(match, DateTimeFormatter.ISO_LOCAL_DATE).format(DateTimeFormatter.ISO_LOCAL_DATE) }
            .getOrNull()
    }

    /**
     * Migrate existing conversation dates to the daily activity table.
     * Called once during app initialization to preserve existing streaks.
     */
    suspend fun migrateConversationDatesToActivity() = withContext(Dispatchers.IO) {
        val existingDates = conversationDAO.getDistinctUpdateDatesFlow().first()
        for (dateStr in existingDates) {
            try {
                val date = LocalDate.parse(dateStr, DateTimeFormatter.ISO_LOCAL_DATE)
                val isoDate = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val timestamp = date.atStartOfDay().toEpochSecond(ZoneOffset.UTC) * 1000
                dailyActivityDAO.insertDateIfNotExists(isoDate, timestamp)
            } catch (e: Exception) {
                // Skip invalid dates
            }
        }
    }

    suspend fun backfillConversationSearchTextIfNeeded(batchSize: Int = 50) = withContext(Dispatchers.IO) {
        while (true) {
            val rows = conversationDAO.getSearchIndexBackfillBatch(
                version = CONVERSATION_SEARCH_TEXT_VERSION,
                limit = batchSize.coerceAtLeast(1),
            )
            if (rows.isEmpty()) break

            rows.forEach { row ->
                val searchText = runCatching {
                    buildConversationVisibleSearchText(decodeMessageNodesFromJson(row.nodes))
                }.onFailure { error ->
                    Log.w(TAG, "Failed to rebuild conversation search text for ${row.id}", error)
                }.getOrDefault("")

                conversationDAO.updateSearchText(
                    id = row.id,
                    searchText = searchText,
                    version = CONVERSATION_SEARCH_TEXT_VERSION,
                )
            }
        }
    }

    /**
     * 一致性检查：把所有会话的 [explicitSkillContexts] 里不在 [validNames] 中的引用移除。
     *
     * 用于删除技能 / 一致性检查时，清理会话侧残留的失效技能名引用（每条会话单独存了一份）。
     * 直接走 DAO 的列读写，避免把整条会话解码再写回（nodes 等字段不动）。
     *
     * @return 实际改写的会话条数。
     */
    suspend fun removeInvalidSkillContexts(validNames: Set<String>): Int = withContext(Dispatchers.IO) {
        if (validNames.isEmpty()) {
            // 没有任何有效技能：所有会话的技能引用都是无效的，逐条写回空数组。
        }
        var changed = 0
        val rows = runCatching { conversationDAO.getAllExplicitSkillContexts() }.getOrNull() ?: return@withContext 0
        for (row in rows) {
            val rewritten = rewriteSkillContextsColumnKeepValid(row.explicitSkillContextIds, validNames + BuiltInSkills.ids) ?: continue
            runCatching { conversationDAO.updateExplicitSkillContexts(row.id, rewritten) }
            changed += 1
        }
        changed
    }

    private fun conversationSummaryToConversation(entity: LightConversationEntity): Conversation {
        return Conversation(
            id = Uuid.parse(entity.id),
            assistantId = Uuid.parse(entity.assistantId),
            title = entity.title,
            isPinned = entity.isPinned,
            createAt = Instant.ofEpochMilli(entity.createAt),
            updateAt = Instant.ofEpochMilli(entity.updateAt),
            messageNodes = emptyList(),
            isConsolidated = entity.isConsolidated,
            rootId = runCatching { Uuid.parse(entity.rootId) }.getOrElse { Uuid.parse(entity.id) },
            branchNumber = entity.branchNumber,
            projectId = entity.projectId?.let { runCatching { Uuid.parse(it) }.getOrNull() },
        )
    }
    fun getAverageMessageLength(assistantId: Uuid): Flow<Int> {
        return conversationDAO.getLightConversationsOfAssistant(assistantId.toString())
            .map { list ->
                when {
                    list.isEmpty() -> 100
                    list.size < 5 -> 120
                    else -> 150
                }
            }
    }

    private fun normalizeContextSummaryBoundaries(boundaries: List<Int>): List<Int> {
        return boundaries.asSequence()
            .filter { it >= 0 }
            .distinct()
            .sorted()
            .toList()
    }

    private suspend fun resolveStoragePayloadLocked(
        conversation: Conversation,
        deferSearchTextRebuild: Boolean,
    ): StorageNodesPayload {
        val conversationId = conversation.id.toString()
        if (conversation.loadedNodeStartIndex <= 0) {
            prefixSearchTextCache.remove(conversationId)
            val nodesJson = encodeMessageNodes(conversation.messageNodes)
            val searchText = if (deferSearchTextRebuild) {
                null
            } else {
                buildVisibleSearchText(conversation.messageNodes)
            }
            return StorageNodesPayload(
                nodesJson = nodesJson,
                searchText = searchText,
                existingNodesJson = null,
                fallbackFullNodes = null,
            )
        }

        val existingNodesJson = conversationDAO.getNodesById(conversationId)
        if (existingNodesJson == null) {
            val nodesJson = encodeMessageNodes(conversation.messageNodes)
            val searchText = if (deferSearchTextRebuild) {
                null
            } else {
                buildVisibleSearchText(conversation.messageNodes)
            }
            return StorageNodesPayload(
                nodesJson = nodesJson,
                searchText = searchText,
                existingNodesJson = null,
                fallbackFullNodes = null,
            )
        }

        val windowNodesJson = encodeMessageNodes(conversation.messageNodes)
        val spliced = spliceRawNodesJson(
            existingNodesJson = existingNodesJson,
            loadedNodeStartIndex = conversation.loadedNodeStartIndex,
            windowNodesJson = windowNodesJson,
            windowNodeCount = conversation.messageNodes.size,
        )
        if (spliced != null) {
            persistenceMetrics?.rawPrefixSpliceCount?.incrementAndGet()
            val searchText = if (deferSearchTextRebuild) {
                null
            } else {
                val prefixText = getOrComputePrefixSearchText(
                    conversationId = conversationId,
                    existingNodesJson = existingNodesJson,
                    prefixRanges = spliced.prefixRanges,
                    prefixNodeCount = spliced.prefixEndExclusive,
                )
                val windowText = buildVisibleSearchText(conversation.messageNodes)
                combineSearchTexts(prefixText, windowText)
            }
            return StorageNodesPayload(
                nodesJson = spliced.mergedNodesJson,
                searchText = searchText,
                existingNodesJson = existingNodesJson,
                fallbackFullNodes = null,
            )
        }

        persistenceMetrics?.rawPrefixSpliceFallbackCount?.incrementAndGet()
        val fallbackPrepared = prepareConversationForStorageFromRaw(conversation, existingNodesJson)
        val nodesJson = encodeMessageNodes(fallbackPrepared.messageNodes)
        val searchText = if (deferSearchTextRebuild) {
            null
        } else {
            buildVisibleSearchText(fallbackPrepared.messageNodes)
        }
        return StorageNodesPayload(
            nodesJson = nodesJson,
            searchText = searchText,
            existingNodesJson = existingNodesJson,
            fallbackFullNodes = fallbackPrepared.messageNodes,
        )
    }

    private fun getOrComputePrefixSearchText(
        conversationId: String,
        existingNodesJson: String,
        prefixRanges: List<IntRange>,
        prefixNodeCount: Int,
    ): String {
        if (prefixNodeCount <= 0 || prefixRanges.isEmpty()) return ""
        val cached = prefixSearchTextCache[conversationId]
        if (cached != null && cached.prefixNodeCount == prefixNodeCount) {
            return cached.prefixSearchText
        }
        val extracted = extractVisibleSearchTextFromRawNodesJson(existingNodesJson, prefixRanges)
            ?: buildVisibleSearchText(
                decodeMessageNodesFromJson(buildJsonArrayFromRanges(existingNodesJson, prefixRanges))
            )
        if (prefixSearchTextCache.size >= MAX_PREFIX_SEARCH_TEXT_CACHE_ENTRIES) {
            prefixSearchTextCache.clear()
        }
        prefixSearchTextCache[conversationId] = CachedPrefixSearchText(
            prefixNodeCount = prefixNodeCount,
            prefixSearchText = extracted,
        )
        return extracted
    }

    private fun prepareConversationForStorageFromRaw(
        conversation: Conversation,
        existingNodesJson: String,
    ): Conversation {
        val allNodes = decodeMessageNodesFromJson(existingNodesJson)
        val total = allNodes.size
        val safeEnd = conversation.loadedNodeStartIndex.coerceIn(0, total)
        if (safeEnd <= 0) return conversation
        val mergedNodes = allNodes.subList(0, safeEnd) + conversation.messageNodes
        return conversation.copy(
            messageNodes = mergedNodes,
            loadedNodeStartIndex = 0,
            totalMessageNodeCount = maxOf(total, mergedNodes.size),
        )
    }

    private suspend fun prepareConversationForStorage(conversation: Conversation): Conversation {
        if (conversation.loadedNodeStartIndex <= 0) return conversation
        val prefixChunk = loadMessageNodeChunk(
            conversationId = conversation.id,
            startInclusive = 0,
            endExclusive = conversation.loadedNodeStartIndex,
        ) ?: return conversation
        if (prefixChunk.endExclusive <= 0) return conversation

        val mergedNodes = prefixChunk.nodes + conversation.messageNodes
        return conversation.copy(
            messageNodes = mergedNodes,
            loadedNodeStartIndex = 0,
            totalMessageNodeCount = maxOf(prefixChunk.totalCount, mergedNodes.size),
        )
    }

    private fun decodeMessageNodesSafely(nodesJson: String): DecodedNodeWindow {
        val ranges = parseJsonArrayElementRanges(nodesJson)
        if (ranges != null) {
            val total = ranges.size
            val start = (total - MAX_LOADED_MESSAGE_NODES_FOR_HUGE_CHAT).coerceAtLeast(0)
            if (start <= 0) {
                val nodes = decodeMessageNodesFromJson(nodesJson)
                return DecodedNodeWindow(
                    nodes = nodes,
                    startIndex = 0,
                    totalCount = maxOf(total, nodes.size),
                )
            }

            val selectedRanges = ranges.subList(start, total)
            val safeJson = buildJsonArrayFromRanges(nodesJson, selectedRanges)
            val nodes = decodeMessageNodesFromJson(safeJson)
            return DecodedNodeWindow(
                nodes = nodes,
                startIndex = start,
                totalCount = total,
            )
        } else {
            val nodes = decodeMessageNodesFromJson(nodesJson)
            val total = nodes.size
            if (total <= MAX_LOADED_MESSAGE_NODES_FOR_HUGE_CHAT) {
                return DecodedNodeWindow(
                    nodes = nodes,
                    startIndex = 0,
                    totalCount = total,
                )
            }
            val start = total - MAX_LOADED_MESSAGE_NODES_FOR_HUGE_CHAT
            return DecodedNodeWindow(
                nodes = nodes.subList(start, total),
                startIndex = start,
                totalCount = total,
            )
        }
    }

    private fun decodeMessageNodesFromJson(nodesJson: String): List<MessageNode> {
        persistenceMetrics?.decodeMessageNodesFromJsonCount?.incrementAndGet()
        val migrated = migrateLegacyNodesJson(nodesJson)
        val decoded = JsonInstant.decodeFromString<List<MessageNode>>(migrated)
        return decoded.mapNotNull { node ->
            if (node.messages.isEmpty()) return@mapNotNull null
            val safeSelectIndex = node.selectIndex.coerceIn(0, node.messages.lastIndex)
            if (safeSelectIndex == node.selectIndex) {
                node
            } else {
                node.copy(selectIndex = safeSelectIndex)
            }
        }
    }

    private fun buildJsonArrayFromRanges(json: String, ranges: List<IntRange>): String {
        if (ranges.isEmpty()) return "[]"

        val builder = StringBuilder()
        builder.append('[')
        ranges.forEachIndexed { index, range ->
            if (index > 0) {
                builder.append(',')
            }
            builder.append(json, range.first, range.last + 1)
        }
        builder.append(']')
        return builder.toString()
    }

    private fun migrateLegacyNodesJson(json: String): String {
        // Fast path: most conversations are already in the new format.
        // Avoid parsing + rebuilding huge JSON blobs on every load.
        if (!json.contains("me.rerere.ai.ui.UIMessagePart.Thinking")) return json

        try {
            val element = JsonInstant.parseToJsonElement(json)
            if (element !is JsonArray) return json

            val newArray = buildJsonArray {
                element.jsonArray.forEach { node ->
                    if (node !is JsonObject) {
                        add(node)
                        return@forEach
                    }
                    add(buildJsonObject {
                        node.entries.forEach { (key, value) ->
                            if (key == "messages" && value is JsonArray) {
                                put("messages", buildJsonArray {
                                    value.jsonArray.forEach { message ->
                                        if (message !is JsonObject) {
                                            add(message)
                                            return@forEach
                                        }
                                        add(buildJsonObject {
                                            message.entries.forEach { (msgKey, msgValue) ->
                                                if (msgKey == "parts" && msgValue is JsonArray) {
                                                    put("parts", buildJsonArray {
                                                        msgValue.jsonArray.forEach { part ->
                                                            if (part !is JsonObject) {
                                                                add(part)
                                                                return@forEach
                                                            }
                                                            val type = part["type"]?.jsonPrimitive?.content
                                                            if (type == "me.rerere.ai.ui.UIMessagePart.Thinking") {
                                                                add(buildJsonObject {
                                                                    put("type", "me.rerere.ai.ui.UIMessagePart.Reasoning")
                                                                    part.entries.forEach { (partKey, partValue) ->
                                                                        when (partKey) {
                                                                            "type" -> { /* skip, already added */ }
                                                                            "thinking" -> put("reasoning", partValue)
                                                                            else -> put(partKey, partValue)
                                                                        }
                                                                    }
                                                                })
                                                            } else {
                                                                add(part)
                                                            }
                                                        }
                                                    })
                                                } else {
                                                    put(msgKey, msgValue)
                                                }
                                            }
                                        })
                                    }
                                })
                            } else {
                                put(key, value)
                            }
                        }
                    })
                }
            }
            return newArray.toString()
        } catch (e: Exception) {
            e.printStackTrace()
            return json
        }
    }
}

@Serializable
private data class ConversationRawJsonExport(
    @SerialName("export_type")
    val exportType: String = "lastchat_conversation_raw",
    @SerialName("export_version")
    val exportVersion: Int = 1,
    @SerialName("exported_at")
    val exportedAt: Long = System.currentTimeMillis(),
    val conversation: RawConversationEntity,
)

@Serializable
private data class RawConversationEntity(
    val id: String,
    @SerialName("assistant_id")
    val assistantId: String,
    val title: String,
    val nodes: String,
    @SerialName("search_text")
    val searchText: String,
    @SerialName("search_text_version")
    val searchTextVersion: Int,
    @SerialName("create_at")
    val createAt: Long,
    @SerialName("update_at")
    val updateAt: Long,
    @SerialName("truncate_index")
    val truncateIndex: Int,
    @SerialName("suggestions")
    val chatSuggestions: String,
    @SerialName("is_pinned")
    val isPinned: Boolean,
    @SerialName("is_consolidated")
    val isConsolidated: Boolean,
    @SerialName("enabled_mode_ids")
    val enabledModeIds: String,
    @SerialName("explicit_skill_context_ids")
    val explicitSkillContextIds: String = "[]",
    @SerialName("context_summary")
    val contextSummary: String,
    @SerialName("context_summary_up_to_index")
    val contextSummaryUpToIndex: Int,
    @SerialName("last_prune_time")
    val lastPruneTime: Long,
    @SerialName("last_prune_message_count")
    val lastPruneMessageCount: Int,
    @SerialName("last_refresh_time")
    val lastRefreshTime: Long,
    @SerialName("context_summary_boundaries")
    val contextSummaryBoundaries: String,
    @SerialName("session_memories")
    val sessionMemories: String = "[]",
    @SerialName("workspace_override_id")
    val workspaceOverrideId: String? = null,
    @SerialName("workspace_cwd")
    val workspaceCwd: String? = null,
)

/**
 * 轻量级的会话查询结果，不包含 nodes 和 suggestions 字段
 */
private data class HistoricalUsageTotals(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val selectedMessageCount: Int = 0
) {
    operator fun plus(other: HistoricalUsageTotals): HistoricalUsageTotals {
        return HistoricalUsageTotals(
            inputTokens = inputTokens + other.inputTokens,
            outputTokens = outputTokens + other.outputTokens,
            cachedTokens = cachedTokens + other.cachedTokens,
            selectedMessageCount = selectedMessageCount + other.selectedMessageCount
        )
    }
}

data class LightConversationEntity(
    val id: String,
    val assistantId: String,
    val title: String,
    val isPinned: Boolean,
    val createAt: Long,
    val updateAt: Long,
    val isConsolidated: Boolean,
    val rootId: String = "",
    val branchNumber: Int? = null,
    val projectId: String? = null,
)
