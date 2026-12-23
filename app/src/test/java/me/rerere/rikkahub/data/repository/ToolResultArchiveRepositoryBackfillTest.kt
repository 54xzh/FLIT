package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.rag.EmbeddingService
import me.rerere.rikkahub.data.db.dao.EmbeddingCacheDAO
import me.rerere.rikkahub.data.db.dao.ToolResultArchiveChunkDao
import me.rerere.rikkahub.data.db.dao.ToolResultArchiveDao
import me.rerere.rikkahub.data.db.entity.EmbeddingCacheEntity
import me.rerere.rikkahub.data.db.entity.ToolResultArchiveChunkEntity
import me.rerere.rikkahub.data.db.entity.ToolResultArchiveEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ToolResultArchiveRepositoryBackfillTest {

    @Test
    fun firstBackfillInsertsAllNonInternalToolResultsAndSecondBackfillSkipsViaCache() = runBlocking {
        val dao = FakeToolResultArchiveDao()
        val chunkDao = FakeToolResultArchiveChunkDao()
        val appScope = AppScope()
        try {
            val repo = createRepository(dao, chunkDao, appScope)
            val toolMsgId = Uuid.random()
            val messages = listOf(
                userMessage("turn 1"),
                UIMessage(
                    id = toolMsgId,
                    role = MessageRole.TOOL,
                    parts = listOf(
                        toolResult(
                            toolCallId = "call_1",
                            toolName = "search_web",
                            args = buildJsonObject { put("query", "kotlin coroutines") },
                            content = buildJsonObject {
                                put(
                                    "items",
                                    buildJsonArray {
                                        add(
                                            buildJsonObject {
                                                put("id", "1")
                                                put("title", "Coroutines")
                                                put("url", "https://kotlinlang.org")
                                                put("text", "Official guide")
                                            }
                                        )
                                    }
                                )
                            },
                        ),
                        toolResult(
                            toolCallId = "call_internal",
                            toolName = "create_memory",
                            args = buildJsonObject { put("content", "internal") },
                            content = buildJsonObject { put("ok", true) },
                        ),
                        toolResult(
                            toolCallId = "",
                            toolName = "custom_sandbox_tool",
                            args = buildJsonObject { put("cmd", "ls -la") },
                            content = buildJsonObject { put("stdout", "file1\nfile2") },
                            metadata = buildJsonObject { put("exitCode", 0) },
                        ),
                    ),
                ),
            )

            // First backfill: cold cache -> 1 covering-index query, 1 insertAll with 2 non-internal entities
            repo.backfillFromMessages(
                conversationId = "conv-1",
                assistantId = "assistant-1",
                messages = messages,
                enableRagIndexing = false,
            )

            assertEquals(1, dao.getToolCallIdsCalls)
            assertEquals(1, dao.insertAllCalls)
            assertEquals(2, dao.totalInsertedEntities)
            assertEquals(setOf("call_1", "msg_${toolMsgId}_2"), dao.storedToolCallIds("conv-1"))
            val genericEntity = dao.getByToolCallId("conv-1", "msg_${toolMsgId}_2")!!
            assertEquals("""{"cmd":"ls -la"}""", genericEntity.argumentsJson)
            assertEquals("""{"stdout":"file1\nfile2"}""", genericEntity.contentJson)
            assertEquals("""{"exitCode":0}""", genericEntity.metadataJson)
            assertEquals(1, genericEntity.userTurnIndex)
            assertTrue(genericEntity.extractText.contains("tool: custom_sandbox_tool"))
            assertTrue(genericEntity.extractText.contains("""{"cmd":"ls -la"}"""))
            assertTrue(genericEntity.extractText.contains("""{"stdout":"file1\nfile2"}"""))

            // enableRagIndexing = false must not touch chunkDao
            assertEquals(0, chunkDao.getToolCallIdsCalls)
            assertEquals(0, chunkDao.insertAllCalls)
            assertEquals(0, chunkDao.getByToolCallIdCalls)

            // Second backfill with an appended user turn -> cache hit: 0 extra DB queries, 0 insertAll
            val nextTurnMessages = messages + userMessage("turn 2 follow-up")
            repo.backfillFromMessages(
                conversationId = "conv-1",
                assistantId = "assistant-1",
                messages = nextTurnMessages,
                enableRagIndexing = false,
            )

            assertEquals(1, dao.getToolCallIdsCalls)
            assertEquals(1, dao.insertAllCalls)
            assertEquals(2, dao.totalInsertedEntities)
            assertEquals(0, chunkDao.getToolCallIdsCalls)
            assertEquals(0, chunkDao.insertAllCalls)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun incrementalArchiveToolResultsUpdatesCacheSoSubsequentBackfillSkipsThem() = runBlocking {
        val dao = FakeToolResultArchiveDao()
        val chunkDao = FakeToolResultArchiveChunkDao()
        val appScope = AppScope()
        try {
            val repo = createRepository(dao, chunkDao, appScope)

            val initialTool = toolResult(
                toolCallId = "call_1",
                toolName = "custom_tool",
                args = buildJsonObject { put("k", "v1") },
                content = buildJsonObject { put("res", "r1") },
            )
            val turn1Messages = listOf(
                userMessage("turn 1"),
                UIMessage(role = MessageRole.TOOL, parts = listOf(initialTool)),
            )

            // Warm cache via first backfill
            repo.backfillFromMessages("conv-2", "assistant-1", turn1Messages, enableRagIndexing = false)
            assertEquals(1, dao.getToolCallIdsCalls)
            assertEquals(1, dao.insertAllCalls)
            assertEquals(1, dao.totalInsertedEntities)

            // GenerationHandler incrementally archives turn 2 tool results
            val incrementalTool = toolResult(
                toolCallId = "call_2",
                toolName = "custom_tool",
                args = buildJsonObject { put("k", "v2") },
                content = buildJsonObject { put("res", "r2") },
            )
            repo.archiveToolResults(
                conversationId = "conv-2",
                assistantId = "assistant-1",
                userTurnIndex = 2,
                results = listOf(incrementalTool),
                enableRagIndexing = false,
            )
            assertEquals(2, dao.insertAllCalls)
            assertEquals(2, dao.totalInsertedEntities)

            // Turn 3 backfill includes both call_1 and call_2 -> both are already in memory cache!
            val turn3Messages = turn1Messages + listOf(
                userMessage("turn 2"),
                UIMessage(role = MessageRole.TOOL, parts = listOf(incrementalTool)),
                userMessage("turn 3"),
            )
            repo.backfillFromMessages("conv-2", "assistant-1", turn3Messages, enableRagIndexing = false)

            assertEquals(1, dao.getToolCallIdsCalls)
            assertEquals(2, dao.insertAllCalls)
            assertEquals(2, dao.totalInsertedEntities)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun invalidateConversationCacheAllowsReinsertingAfterConversationDelete() = runBlocking {
        val dao = FakeToolResultArchiveDao()
        val chunkDao = FakeToolResultArchiveChunkDao()
        val appScope = AppScope()
        try {
            val repo = createRepository(dao, chunkDao, appScope)
            val messages = listOf(
                userMessage("turn 1"),
                UIMessage(
                    role = MessageRole.TOOL,
                    parts = listOf(
                        toolResult(
                            toolCallId = "call_reimport",
                            toolName = "custom_tool",
                            args = buildJsonObject { put("a", 1) },
                            content = buildJsonObject { put("b", 2) },
                        )
                    ),
                ),
            )

            repo.backfillFromMessages("conv-del", "assistant-1", messages, enableRagIndexing = false)
            assertEquals(1, dao.insertAllCalls)
            assertEquals(1, dao.getToolCallIdsCalls)

            // Simulate conversation deletion clearing DB + invalidating memory cache
            dao.deleteByConversationId("conv-del")
            repo.invalidateConversationCache("conv-del")

            // Re-importing or recreating conversation with same ID must re-query and re-insert
            repo.backfillFromMessages("conv-del", "assistant-1", messages, enableRagIndexing = false)
            assertEquals(2, dao.getToolCallIdsCalls)
            assertEquals(2, dao.insertAllCalls)
            assertEquals(setOf("call_reimport"), dao.storedToolCallIds("conv-del"))
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun buildGenericExtractReusesPreSerializedJsonStrings() {
        val dao = FakeToolResultArchiveDao()
        val chunkDao = FakeToolResultArchiveChunkDao()
        val appScope = AppScope()
        try {
            val repo = createRepository(dao, chunkDao, appScope)
            val args = buildJsonObject { put("original", "args_value") }
            val content = buildJsonObject { put("original", "content_value") }

            // Exact equivalence when real serialized strings are passed
            val fromElements = repo.buildExtractText("custom_tool", args, content)
            val fromPreSerialized = repo.buildExtractText(
                toolName = "custom_tool",
                arguments = args,
                content = content,
                argumentsJson = args.toString(),
                contentJson = content.toString(),
            )
            assertEquals(fromElements, fromPreSerialized)

            // Verify pre-serialized strings are actually used instead of re-calling toString()
            val sentinelExtract = repo.buildExtractText(
                toolName = "custom_tool",
                arguments = args,
                content = content,
                argumentsJson = """{"sentinel":"args"}""",
                contentJson = """{"sentinel":"result"}""",
            )
            assertTrue(sentinelExtract.contains("""{"sentinel":"args"}"""))
            assertTrue(sentinelExtract.contains("""{"sentinel":"result"}"""))
            assertTrue(!sentinelExtract.contains("args_value"))
            assertTrue(!sentinelExtract.contains("content_value"))
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun boundedLruCacheEvictsLeastRecentlyUsedConversation() = runBlocking {
        val dao = FakeToolResultArchiveDao()
        val chunkDao = FakeToolResultArchiveChunkDao()
        val appScope = AppScope()
        try {
            val repo = createRepository(
                dao = dao,
                chunkDao = chunkDao,
                appScope = appScope,
                maxCachedConversations = 2,
            )

            fun singleToolMessages(callId: String) = listOf(
                userMessage("hi"),
                UIMessage(
                    role = MessageRole.TOOL,
                    parts = listOf(
                        toolResult(
                            toolCallId = callId,
                            toolName = "custom_tool",
                            args = buildJsonObject { put("id", callId) },
                            content = buildJsonObject { put("ok", true) },
                        )
                    ),
                ),
            )

            repo.backfillFromMessages("conv-1", "a", singleToolMessages("c1"), enableRagIndexing = false)
            repo.backfillFromMessages("conv-2", "a", singleToolMessages("c2"), enableRagIndexing = false)
            assertEquals(2, repo.cachedConversationCount())

            // Touch conv-1 so conv-2 becomes least recently used
            repo.backfillFromMessages("conv-1", "a", singleToolMessages("c1"), enableRagIndexing = false)
            assertEquals(2, dao.getToolCallIdsCalls)

            // Add conv-3 -> evicts conv-2
            repo.backfillFromMessages("conv-3", "a", singleToolMessages("c3"), enableRagIndexing = false)
            assertEquals(2, repo.cachedConversationCount())
            assertEquals(3, dao.getToolCallIdsCalls)

            // conv-1 is still cached (0 new DB query), conv-2 was evicted (1 new DB query, 0 new insertAll)
            repo.backfillFromMessages("conv-1", "a", singleToolMessages("c1"), enableRagIndexing = false)
            assertEquals(3, dao.getToolCallIdsCalls)
            repo.backfillFromMessages("conv-2", "a", singleToolMessages("c2"), enableRagIndexing = false)
            assertEquals(4, dao.getToolCallIdsCalls)
            assertEquals(3, dao.insertAllCalls)
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun benchmarkBackfillAcross20TurnsWith100And200ToolResults() = runBlocking {
        for (toolCount in listOf(100, 200)) {
            val messages = buildLargeToolConversation(toolCount = toolCount, payloadBytes = 8 * 1024)
            val turns = 20

            // Baseline: unfiltered serialization + double serialization for generic tool + insertAll every turn
            val baselineDao = FakeToolResultArchiveDao()
            val baselineLatenciesNs = LongArray(turns)
            var baselineSerializedEntities = 0
            // Warmup JIT
            repeat(2) {
                baselineUnfilteredBackfill(baselineDao, "warmup-$toolCount", "assistant-1", messages)
            }
            baselineDao.reset()

            for (turn in 0 until turns) {
                val start = System.nanoTime()
                baselineSerializedEntities += baselineUnfilteredBackfill(
                    dao = baselineDao,
                    conversationId = "bench-base-$toolCount",
                    assistantId = "assistant-1",
                    messages = messages,
                )
                baselineLatenciesNs[turn] = System.nanoTime() - start
            }

            // Optimized: ToolResultArchiveRepository.backfillFromMessages(..., enableRagIndexing = false)
            val optDao = FakeToolResultArchiveDao()
            val chunkDao = FakeToolResultArchiveChunkDao()
            val appScope = AppScope()
            val optLatenciesNs = LongArray(turns)
            try {
                val repo = createRepository(optDao, chunkDao, appScope)
                // Warmup JIT
                repo.backfillFromMessages("warmup-opt-$toolCount", "assistant-1", messages, enableRagIndexing = false)
                repo.backfillFromMessages("warmup-opt-$toolCount", "assistant-1", messages, enableRagIndexing = false)
                optDao.reset()
                repo.clearArchivedToolCallIdCache()

                for (turn in 0 until turns) {
                    val start = System.nanoTime()
                    repo.backfillFromMessages(
                        conversationId = "bench-opt-$toolCount",
                        assistantId = "assistant-1",
                        messages = messages,
                        enableRagIndexing = false,
                    )
                    optLatenciesNs[turn] = System.nanoTime() - start
                }

                val baseSubsequent = baselineLatenciesNs.drop(1)
                val optSubsequent = optLatenciesNs.drop(1)
                val baseMeanMs = baseSubsequent.average() / 1_000_000.0
                val optMeanMs = optSubsequent.average() / 1_000_000.0
                val baseP95Ms = percentile(baseSubsequent, 0.95) / 1_000_000.0
                val optP95Ms = percentile(optSubsequent, 0.95) / 1_000_000.0
                val reductionPct = (1.0 - optMeanMs / baseMeanMs) * 100.0

                println(
                    "BENCHMARK toolCount=$toolCount turns=$turns | " +
                        "baseline: mean=${"%.3f".format(baseMeanMs)}ms p95=${"%.3f".format(baseP95Ms)}ms " +
                        "insertAllCalls=${baselineDao.insertAllCalls} serializedEntities=$baselineSerializedEntities | " +
                        "optimized: mean=${"%.4f".format(optMeanMs)}ms p95=${"%.4f".format(optP95Ms)}ms " +
                        "insertAllCalls=${optDao.insertAllCalls} serializedEntities=${optDao.totalInsertedEntities} | " +
                        "reduction=${"%.2f".format(reductionPct)}%"
                )

                // Turns 2..20 must trigger 0 insertAll calls (total insertAllCalls == 1 for turn 1 only)
                assertEquals(turns, baselineDao.insertAllCalls)
                assertEquals(1, optDao.insertAllCalls)
                // Serialized entities reduced from O(T * turns) to O(T)
                assertEquals(toolCount * turns, baselineSerializedEntities)
                assertEquals(toolCount, optDao.totalInsertedEntities)
                // Subsequent-turn average latency reduced by > 95%
                assertTrue(
                    "Expected >95% latency reduction for toolCount=$toolCount, got ${"%.2f".format(reductionPct)}%",
                    reductionPct > 95.0,
                )
            } finally {
                appScope.cancel()
            }
        }
    }

    private suspend fun baselineUnfilteredBackfill(
        dao: ToolResultArchiveDao,
        conversationId: String,
        assistantId: String,
        messages: List<UIMessage>,
    ): Int = withContext(Dispatchers.IO) {
        var userTurnIndex = 0
        val entities = buildList {
            messages.forEach { message ->
                if (message.role == MessageRole.USER) userTurnIndex++
                if (message.role != MessageRole.TOOL) return@forEach
                message.getToolResults().forEachIndexed { index, result ->
                    val resolvedToolCallId = result.toolCallId.ifBlank { "msg_${message.id}_$index" }
                    val extract = buildString {
                        appendLine("tool: ${result.toolName}")
                        appendLine("arguments:")
                        appendLine(result.arguments.toString().take(2000))
                        appendLine("result:")
                        appendLine(result.content.toString().take(8000))
                    }.trim().take(12_000)
                    add(
                        ToolResultArchiveEntity(
                            conversationId = conversationId,
                            assistantId = assistantId,
                            toolCallId = resolvedToolCallId,
                            toolName = result.toolName,
                            argumentsJson = result.arguments.toString(),
                            contentJson = result.content.toString(),
                            metadataJson = result.metadata?.toString(),
                            extractText = extract,
                            userTurnIndex = userTurnIndex,
                        )
                    )
                }
            }
        }
        if (entities.isNotEmpty()) {
            dao.insertAll(entities)
        }
        entities.size
    }

    private fun buildLargeToolConversation(toolCount: Int, payloadBytes: Int): List<UIMessage> {
        val chunk = "x".repeat(payloadBytes / 2)
        val messages = ArrayList<UIMessage>(toolCount * 2)
        for (i in 0 until toolCount) {
            messages.add(userMessage("query $i"))
            messages.add(
                UIMessage(
                    role = MessageRole.TOOL,
                    parts = listOf(
                        toolResult(
                            toolCallId = "tool_call_$i",
                            toolName = "sandbox_exec",
                            args = buildJsonObject {
                                put("command", "analyze --item $i")
                                put("context", chunk.take(512))
                            },
                            content = buildJsonObject {
                                put("stdout", chunk)
                                put("details", chunk)
                                put("index", i)
                            },
                            metadata = buildJsonObject { put("durationMs", 42) },
                        )
                    ),
                )
            )
        }
        return messages
    }

    private fun percentile(values: List<Long>, p: Double): Double {
        val sorted = values.sorted()
        val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
        return sorted[idx].toDouble()
    }

    private fun userMessage(text: String): UIMessage = UIMessage(
        role = MessageRole.USER,
        parts = listOf(UIMessagePart.Text(text)),
    )

    private fun toolResult(
        toolCallId: String,
        toolName: String,
        args: JsonObject,
        content: JsonObject,
        metadata: JsonObject? = null,
    ): UIMessagePart.ToolResult = UIMessagePart.ToolResult(
        toolCallId = toolCallId,
        toolName = toolName,
        content = content,
        arguments = args,
        metadata = metadata,
    )

    private fun createRepository(
        dao: ToolResultArchiveDao,
        chunkDao: ToolResultArchiveChunkDao,
        appScope: AppScope,
        maxCachedConversations: Int = 64,
    ): ToolResultArchiveRepository = ToolResultArchiveRepository(
        dao = dao,
        chunkDao = chunkDao,
        embeddingService = allocateDummy(EmbeddingService::class.java),
        embeddingCacheDAO = FakeEmbeddingCacheDAO(),
        appScope = appScope,
        maxCachedConversations = maxCachedConversations,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateDummy(clazz: Class<T>): T {
        val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        val allocateInstance = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, clazz) as T
    }

    private class FakeToolResultArchiveDao : ToolResultArchiveDao {
        private val rows = LinkedHashMap<Pair<String, String>, ToolResultArchiveEntity>()
        private var nextId = 1
        var insertAllCalls = 0
            private set
        var totalInsertedEntities = 0
            private set
        var getToolCallIdsCalls = 0
            private set

        fun reset() {
            rows.clear()
            nextId = 1
            insertAllCalls = 0
            totalInsertedEntities = 0
            getToolCallIdsCalls = 0
        }

        fun storedToolCallIds(conversationId: String): Set<String> =
            rows.values.filter { it.conversationId == conversationId }.map { it.toolCallId }.toSet()

        override suspend fun insert(entity: ToolResultArchiveEntity): Long {
            val key = entity.conversationId to entity.toolCallId
            if (key in rows) return -1L
            val id = nextId++
            rows[key] = entity.copy(id = id)
            return id.toLong()
        }

        override suspend fun insertAll(entities: List<ToolResultArchiveEntity>): List<Long> {
            insertAllCalls++
            totalInsertedEntities += entities.size
            return entities.map { insert(it) }
        }

        override suspend fun getByConversationBeforeTurn(
            conversationId: String,
            maxUserTurnIndexExclusive: Int,
        ): List<ToolResultArchiveEntity> = rows.values.filter {
            it.conversationId == conversationId && it.userTurnIndex < maxUserTurnIndexExclusive
        }

        override suspend fun getByConversationId(conversationId: String): List<ToolResultArchiveEntity> =
            rows.values.filter { it.conversationId == conversationId }

        override suspend fun getIdsByConversationId(conversationId: String): List<Int> =
            rows.values.filter { it.conversationId == conversationId }.map { it.id }

        override suspend fun getToolCallIdsByConversationId(conversationId: String): List<String> {
            getToolCallIdsCalls++
            return rows.values.filter { it.conversationId == conversationId }.map { it.toolCallId }
        }

        override suspend fun getByToolCallId(
            conversationId: String,
            toolCallId: String,
        ): ToolResultArchiveEntity? = rows[conversationId to toolCallId]

        override suspend fun updateEmbedding(id: Int, embeddingJson: String?, modelId: String?) = Unit

        override suspend fun touch(ids: List<Int>, timestampMs: Long) = Unit

        override suspend fun deleteByConversationId(conversationId: String) {
            rows.keys.removeAll { it.first == conversationId }
        }

        override suspend fun countByConversationBeforeTurn(
            conversationId: String,
            maxUserTurnIndexExclusive: Int,
        ): Int = getByConversationBeforeTurn(conversationId, maxUserTurnIndexExclusive).size
    }

    private class FakeToolResultArchiveChunkDao : ToolResultArchiveChunkDao {
        var insertAllCalls = 0
            private set
        var getToolCallIdsCalls = 0
            private set
        var getByToolCallIdCalls = 0
            private set

        override suspend fun insertAll(entities: List<ToolResultArchiveChunkEntity>): List<Long> {
            insertAllCalls++
            return entities.mapIndexed { i, _ -> (i + 1).toLong() }
        }

        override suspend fun getByConversationBeforeTurn(
            conversationId: String,
            maxUserTurnIndexExclusive: Int,
        ): List<ToolResultArchiveChunkEntity> = emptyList()

        override suspend fun getByToolCallId(
            conversationId: String,
            toolCallId: String,
        ): List<ToolResultArchiveChunkEntity> {
            getByToolCallIdCalls++
            return emptyList()
        }

        override suspend fun getToolCallIdsByConversationId(conversationId: String): List<String> {
            getToolCallIdsCalls++
            return emptyList()
        }

        override suspend fun countByToolCallId(conversationId: String, toolCallId: String): Int = 0

        override suspend fun getIdsByConversationId(conversationId: String): List<Int> = emptyList()

        override suspend fun deleteByConversationId(conversationId: String) = Unit

        override suspend fun updateEmbedding(id: Int, embeddingJson: String?, modelId: String?) = Unit

        override suspend fun touch(ids: List<Int>, timestampMs: Long) = Unit
    }

    private class FakeEmbeddingCacheDAO : EmbeddingCacheDAO {
        override suspend fun getEmbedding(memoryId: Int, memoryType: Int, modelId: String): EmbeddingCacheEntity? = null
        override suspend fun getEmbeddings(memoryIds: List<Int>, memoryType: Int, modelId: String): List<EmbeddingCacheEntity> = emptyList()
        override suspend fun insertEmbedding(embedding: EmbeddingCacheEntity) = Unit
        override suspend fun hasEmbedding(memoryId: Int, memoryType: Int, modelId: String): Boolean = false
        override suspend fun getEmbeddingsByModel(modelId: String): List<EmbeddingCacheEntity> = emptyList()
        override suspend fun deleteByModelId(modelId: String) = Unit
        override suspend fun deleteByMemoryId(memoryId: Int, memoryType: Int) = Unit
        override suspend fun deleteByMemoryIds(memoryType: Int, memoryIds: List<Int>) = Unit
        override suspend fun countEmbeddingsByModel(modelId: String): Int = 0
        override suspend fun getAllEmbeddings(): List<EmbeddingCacheEntity> = emptyList()
    }
}
