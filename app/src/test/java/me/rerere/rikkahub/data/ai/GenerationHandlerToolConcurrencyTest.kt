package me.rerere.rikkahub.data.ai

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.core.ToolCallContext
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.AskUserState
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.SearchTools
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.SessionMemory
import me.rerere.rikkahub.data.model.SessionMemoryPlacement
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlin.system.measureTimeMillis
import kotlin.uuid.Uuid

class GenerationHandlerToolConcurrencyTest {

    private val testModel = Model(
        modelId = "test-model",
        displayName = "Test Model",
    )

    private val testJson: Json = JsonInstant

    @Test
    fun `Tool isConcurrencySafe defaults to false and read-only search tools opt in`() {
        val defaultTool = Tool(
            name = "default_tool",
            description = "default sequential tool",
            execute = { JsonPrimitive("ok") },
        )
        assertFalse(defaultTool.isConcurrencySafe)

        val searchTools = SearchTools.createSearchTools(Settings())
        assertTrue(searchTools.isNotEmpty())
        assertTrue(searchTools.all { it.isConcurrencySafe })
    }

    @Test
    fun `four safe tool calls run concurrently and preserve exact input order and ToolCallContext`() = runBlocking {
        val active = AtomicInteger(0)
        val peakConcurrency = AtomicInteger(0)
        val delaysByIndex = mapOf(0 to 180L, 1 to 130L, 2 to 80L, 3 to 30L)
        val completionOrder = Collections.synchronizedList(mutableListOf<Int>())

        val tool = Tool(
            name = "search_web",
            description = "fake search",
            isConcurrencySafe = true,
            execute = { args ->
                val current = active.incrementAndGet()
                peakConcurrency.accumulateAndGet(current, ::maxOf)
                try {
                    val idx = args.jsonObject["index"]!!.jsonPrimitive.int
                    val callIdFromContext = kotlin.coroutines.coroutineContext[ToolCallContext]?.toolCallId.orEmpty()
                    delay(delaysByIndex.getValue(idx))
                    completionOrder.add(idx)
                    buildJsonObject {
                        put("index", idx)
                        put("context_call_id", callIdFromContext)
                    }
                } finally {
                    active.decrementAndGet()
                }
            },
        )

        val calls = (0..3).map { idx ->
            UIMessagePart.ToolCall(
                toolCallId = "call-$idx",
                toolName = "search_web",
                arguments = """{"index":$idx}""",
            )
        }

        val results = executeGenerationToolCalls(
            resolvedToolCalls = calls,
            tools = listOf(tool),
            json = testJson,
            model = testModel,
            debugLog = {},
        )

        assertTrue("Expected concurrent execution, peak=$peakConcurrency", peakConcurrency.get() >= 2)
        assertEquals(4, results.size)
        // Results must stay in exact input order [0, 1, 2, 3] even though call 3 finishes before call 0
        assertEquals(listOf("call-0", "call-1", "call-2", "call-3"), results.map { it.toolCallId })
        results.forEachIndexed { idx, result ->
            val obj = result.content.jsonObject
            assertEquals(idx, obj["index"]?.jsonPrimitive?.int)
            assertEquals("call-$idx", obj["context_call_id"]?.jsonPrimitive?.contentOrNull)
        }
        assertEquals(3, completionOrder.first())
    }

    @Test
    fun `benchmark four 200ms search_web calls complete under 400ms in parallel vs over 800ms sequential`() = runBlocking {
        val slowSearchTool = Tool(
            name = "search_web",
            description = "simulated 200ms search",
            isConcurrencySafe = true,
            execute = { args ->
                delay(200L)
                buildJsonObject {
                    put("query", args.jsonObject["query"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }
            },
        )

        val calls = (1..4).map { idx ->
            UIMessagePart.ToolCall(
                toolCallId = "bench-$idx",
                toolName = "search_web",
                arguments = """{"query":"topic-$idx"}""",
            )
        }

        val sequentialBaselineMs = measureTimeMillis {
            val sequentialResults = executeGenerationToolCalls(
                resolvedToolCalls = calls,
                tools = listOf(slowSearchTool),
                json = testJson,
                model = testModel,
                maxConcurrency = 1,
                debugLog = {},
            )
            assertEquals(4, sequentialResults.size)
        }

        val parallelElapsedMs = measureTimeMillis {
            val parallelResults = executeGenerationToolCalls(
                resolvedToolCalls = calls,
                tools = listOf(slowSearchTool),
                json = testJson,
                model = testModel,
                debugLog = {},
            )
            assertEquals(listOf("bench-1", "bench-2", "bench-3", "bench-4"), parallelResults.map { it.toolCallId })
        }

        println("[Benchmark][GenerationHandler] sequential=${sequentialBaselineMs}ms parallel=${parallelElapsedMs}ms")
        assertTrue("Expected sequential baseline >= 800ms, got ${sequentialBaselineMs}ms", sequentialBaselineMs >= 800L)
        assertTrue(
            "Expected parallel batch of 4x200ms safe calls to finish in < 400ms (got ${parallelElapsedMs}ms, baseline ${sequentialBaselineMs}ms)",
            parallelElapsedMs < 400L,
        )
    }

    @Test
    fun `mixed batch flushes safe calls before approval and ask_user barriers and runs trailing safe calls after`() = runBlocking {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val interactiveActive = AtomicInteger(0)
        val interactivePeak = AtomicInteger(0)

        val safeTool = Tool(
            name = "search_web",
            description = "safe search",
            isConcurrencySafe = true,
            execute = { args ->
                val tag = args.jsonObject["tag"]!!.jsonPrimitive.content
                events.add("start:$tag")
                delay(60L)
                events.add("end:$tag")
                buildJsonObject { put("tag", tag) }
            },
        )
        val gatedTool = Tool(
            name = "workspace_read_file",
            description = "approval gated",
            requiresUserApproval = true,
            isConcurrencySafe = true, // Even if marked safe, requiresUserApproval must force sequential barrier
            execute = {
                events.add("exec:gated")
                buildJsonObject { put("ok", true) }
            },
        )
        val askUserTool = Tool(
            name = "ask_user",
            description = "ask user",
            isConcurrencySafe = true, // Even if marked safe, ask_user must force sequential barrier
            execute = { JsonPrimitive("unused") },
        )

        val calls = listOf(
            UIMessagePart.ToolCall("c0", "search_web", """{"tag":"safe0"}"""),
            UIMessagePart.ToolCall("c1", "search_web", """{"tag":"safe1"}"""),
            UIMessagePart.ToolCall("c2", "workspace_read_file", """{"path":"a.txt"}"""),
            UIMessagePart.ToolCall("c3", "search_web", """{"tag":"safe2"}"""),
            UIMessagePart.ToolCall("c4", "ask_user", """{"question":"Proceed?"}"""),
            UIMessagePart.ToolCall("c5", "search_web", """{"tag":"safe3"}"""),
        )

        val results = executeGenerationToolCalls(
            resolvedToolCalls = calls,
            tools = listOf(safeTool, gatedTool, askUserTool),
            json = testJson,
            model = testModel,
            conversationId = Uuid.random(),
            toolApprovalHandler = ToolApprovalHandler {
                val cur = interactiveActive.incrementAndGet()
                interactivePeak.accumulateAndGet(cur, ::maxOf)
                events.add("approval:request")
                delay(30L)
                interactiveActive.decrementAndGet()
                true
            },
            askUserHandler = AskUserHandler {
                val cur = interactiveActive.incrementAndGet()
                interactivePeak.accumulateAndGet(cur, ::maxOf)
                events.add("ask_user:request")
                delay(30L)
                interactiveActive.decrementAndGet()
                "Yes"
            },
            updateToolApproval = { _, _, state ->
                events.add("approval:${state.name}")
            },
            updateAskUser = { _, _, _, state, _, _, _ ->
                events.add("ask_user:${state.name}")
            },
            debugLog = {},
        )

        assertEquals(listOf("c0", "c1", "c2", "c3", "c4", "c5"), results.map { it.toolCallId })
        assertEquals(1, interactivePeak.get())

        val safe0End = events.indexOf("end:safe0")
        val safe1End = events.indexOf("end:safe1")
        val approvalPending = events.indexOf("approval:${ToolApprovalState.Pending.name}")
        val gatedExec = events.indexOf("exec:gated")
        val safe2Start = events.indexOf("start:safe2")
        val safe2End = events.indexOf("end:safe2")
        val askPending = events.indexOf("ask_user:${AskUserState.Pending.name}")
        val askAnswered = events.indexOf("ask_user:${AskUserState.Answered.name}")
        val safe3Start = events.indexOf("start:safe3")

        assertTrue("safe0 and safe1 must finish before approval barrier", safe0End < approvalPending && safe1End < approvalPending)
        assertTrue("gated tool must execute before safe2 starts", gatedExec < safe2Start)
        assertTrue("safe2 must finish before ask_user barrier", safe2End < askPending)
        assertTrue("ask_user must finish before trailing safe3 starts", askAnswered < safe3Start)
        assertEquals("Yes", results[4].content.jsonObject["answer"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `two create_session_memory calls run sequentially without ID collisions or lost writes`() = runBlocking {
        var memories = emptyList<SessionMemory>()
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)

        // Mirrors GenerationHandler.buildSessionMemoryTools non-atomic read-modify-write semantics
        val createSessionMemoryTool = Tool(
            name = "create_session_memory",
            description = "create session memory",
            isConcurrencySafe = false,
            execute = { args ->
                val cur = active.incrementAndGet()
                peak.accumulateAndGet(cur, ::maxOf)
                try {
                    val content = args.jsonObject["content"]!!.jsonPrimitive.content
                    val snapshot = memories
                    delay(60L)
                    val nextId = (snapshot.maxOfOrNull { it.id } ?: 0) + 1
                    val created = SessionMemory(
                        id = nextId,
                        content = content,
                        createdAt = 1L,
                        updatedAt = 1L,
                        placement = SessionMemoryPlacement.BEFORE_LATEST_MESSAGE,
                    )
                    memories = snapshot + created
                    buildJsonObject {
                        put("id", created.id)
                        put("content", created.content)
                    }
                } finally {
                    active.decrementAndGet()
                }
            },
        )

        val calls = listOf(
            UIMessagePart.ToolCall("m1", "create_session_memory", """{"content":"likes coffee"}"""),
            UIMessagePart.ToolCall("m2", "create_session_memory", """{"content":"lives in Tokyo"}"""),
        )

        val results = executeGenerationToolCalls(
            resolvedToolCalls = calls,
            tools = listOf(createSessionMemoryTool),
            json = testJson,
            model = testModel,
            debugLog = {},
        )

        assertEquals(1, peak.get())
        assertEquals(2, memories.size)
        assertEquals(listOf(1, 2), memories.map { it.id })
        assertEquals(listOf("likes coffee", "lives in Tokyo"), memories.map { it.content })
        assertEquals(1, results[0].content.jsonObject["id"]?.jsonPrimitive?.int)
        assertEquals(2, results[1].content.jsonObject["id"]?.jsonPrimitive?.int)
    }

    @Test
    fun `semaphore bounds peak concurrency across large safe batches`() = runBlocking {
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)

        val safeTool = Tool(
            name = "search_web",
            description = "bounded safe search",
            isConcurrencySafe = true,
            execute = { args ->
                val cur = active.incrementAndGet()
                peak.accumulateAndGet(cur, ::maxOf)
                try {
                    delay(50L)
                    args
                } finally {
                    active.decrementAndGet()
                }
            },
        )

        val calls = (0 until 10).map { idx ->
            UIMessagePart.ToolCall("b-$idx", "search_web", """{"i":$idx}""")
        }

        val results = executeGenerationToolCalls(
            resolvedToolCalls = calls,
            tools = listOf(safeTool),
            json = testJson,
            model = testModel,
            maxConcurrency = 4,
            debugLog = {},
        )

        assertEquals(10, results.size)
        assertTrue("Expected peak concurrency <= 4, got ${peak.get()}", peak.get() in 2..4)
    }

    @Test
    fun `invalid tool input acts as sequential barrier and preserves ToolCallInputException formatting`() = runBlocking {
        val requiredTool = Tool(
            name = "search_web",
            description = "requires query",
            isConcurrencySafe = true,
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject { put("query", buildJsonObject { put("type", "string") }) },
                    required = listOf("query"),
                )
            },
            execute = { args -> buildJsonObject { put("ok", args.jsonObject["query"]!!.jsonPrimitive.content) } },
        )

        val calls = listOf(
            UIMessagePart.ToolCall("ok-1", "search_web", """{"query":"hello"}"""),
            UIMessagePart.ToolCall("bad-empty", "search_web", ""),
            UIMessagePart.ToolCall("bad-json", "search_web", "{truncated"),
            UIMessagePart.ToolCall("missing-tool", "nonexistent", "{}"),
        )

        val results = executeGenerationToolCalls(
            resolvedToolCalls = calls,
            tools = listOf(requiredTool),
            json = testJson,
            model = testModel,
            debugLog = {},
        )

        assertEquals(listOf("ok-1", "bad-empty", "bad-json", "missing-tool"), results.map { it.toolCallId })
        assertEquals("hello", results[0].content.jsonObject["ok"]?.jsonPrimitive?.contentOrNull)
        val emptyErr = results[1].content.jsonObject["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(emptyErr.contains("requires: query"))
        assertFalse("ToolCallInputException should not include stack trace", emptyErr.contains("\n\tat "))
        val jsonErr = results[2].content.jsonObject["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertTrue(jsonErr.contains("not valid JSON"))
        val missingErr = results[3].content.jsonObject["error"]?.jsonPrimitive?.contentOrNull.orEmpty()
        assertEquals("Tool nonexistent not found", missingErr)
    }
}
