package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.AssistantSearchMode
import me.rerere.rikkahub.utils.JsonInstant
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

class SearchAgentRunnerConcurrencyTest {

    private fun createRunner(
        progressStore: SearchAgentProgressStore,
        toolCallId: String = "agent-call-1",
        toolTimeoutMs: Long = 60_000L,
        maxConcurrency: Int = 5,
    ): SearchAgentRunner {
        return SearchAgentRunner(
            settings = Settings(),
            searchMode = AssistantSearchMode.Off,
            model = Model(modelId = "test-agent", displayName = "Test Agent"),
            providerManager = ProviderManager(OkHttpClient()),
            requestLogManager = null,
            json = JsonInstant,
            toolCallId = toolCallId,
            progressStore = progressStore,
            toolTimeoutMs = toolTimeoutMs,
            maxConcurrency = maxConcurrency,
        )
    }

    @Test
    fun `multi-tool step runs search_web and scrape_web in parallel, updates indexed steps cleanly, and records sources deterministically`() = runBlocking {
        val progressStore = SearchAgentProgressStore()
        val runner = createRunner(progressStore = progressStore, toolCallId = "agent-parallel")
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)

        val searchTool = Tool(
            name = "search_web",
            description = "fake search",
            isConcurrencySafe = true,
            execute = { args ->
                val cur = active.incrementAndGet()
                peak.accumulateAndGet(cur, ::maxOf)
                try {
                    val query = args.jsonObject["query"]!!.jsonPrimitive.content
                    // Make earlier query slower than later query to verify deterministic ordering
                    val sleepMs = if (query == "q1") 180L else 60L
                    delay(sleepMs)
                    buildJsonObject {
                        put("items", buildJsonArray {
                            add(buildJsonObject {
                                put("id", "src-$query")
                                put("title", "Title $query")
                                put("url", "https://example.com/$query")
                                put("snippet", "Snippet $query")
                            })
                        })
                    }
                } finally {
                    active.decrementAndGet()
                }
            },
        )

        val scrapeTool = Tool(
            name = "scrape_web",
            description = "fake scrape",
            isConcurrencySafe = true,
            execute = { args ->
                val cur = active.incrementAndGet()
                peak.accumulateAndGet(cur, ::maxOf)
                try {
                    val url = args.jsonObject["url"]!!.jsonPrimitive.content
                    delay(100L)
                    buildJsonObject {
                        put("urls", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(url)) })
                        put("content", "Scraped $url")
                    }
                } finally {
                    active.decrementAndGet()
                }
            },
        )

        val calls = listOf(
            UIMessagePart.ToolCall("t0", "search_web", """{"query":"q1"}"""),
            UIMessagePart.ToolCall("t1", "search_web", """{"query":"q2"}"""),
            UIMessagePart.ToolCall("t2", "scrape_web", """{"url":"https://example.com/a"}"""),
            UIMessagePart.ToolCall("t3", "scrape_web", """{"url":"https://example.com/b"}"""),
        )

        val results = runner.executeInternalToolCalls(
            resolvedToolCalls = calls,
            internalTools = listOf(searchTool, scrapeTool),
        )

        assertTrue("Expected concurrent execution, peak=${peak.get()}", peak.get() >= 2)
        assertEquals(listOf("t0", "t1", "t2", "t3"), results.map { it.toolCallId })

        val steps = progressStore.stateOf("agent-parallel").value?.steps.orEmpty()
        assertEquals(4, steps.size)
        val toolSteps = steps.map { it as SearchAgentStep.ToolCallStep }
        assertTrue(toolSteps.all { it.status == SearchAgentStep.ToolCallStep.Status.Done })
        assertEquals("搜索：q1", toolSteps[0].title)
        assertEquals("搜索：q2", toolSteps[1].title)
        assertEquals("读取网页", toolSteps[2].title)
        assertEquals(listOf("https://example.com/a"), toolSteps[2].urls)
        assertEquals("读取网页", toolSteps[3].title)
        assertEquals(listOf("https://example.com/b"), toolSteps[3].urls)

        // Observed sources must be recorded in deterministic original tool call order [q1, q2]
        val observedIds = runner.observedSourcesSnapshot().keys.toList()
        assertEquals(listOf("src-q1", "src-q2"), observedIds)
    }

    @Test
    fun `benchmark four 200ms calls in SearchAgentRunner finish under 400ms in parallel vs over 800ms sequential`() = runBlocking {
        val fakeSearchTool = Tool(
            name = "search_web",
            description = "simulated 200ms search",
            isConcurrencySafe = true,
            execute = { args ->
                delay(200L)
                val query = args.jsonObject["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                buildJsonObject {
                    put("items", buildJsonArray {
                        add(buildJsonObject {
                            put("id", "id-$query")
                            put("title", query)
                            put("url", "https://example.com/$query")
                            put("snippet", query)
                        })
                    })
                }
            },
        )

        val calls = (1..4).map { idx ->
            UIMessagePart.ToolCall("s-$idx", "search_web", """{"query":"q$idx"}""")
        }

        val sequentialRunner = createRunner(
            progressStore = SearchAgentProgressStore(),
            toolCallId = "agent-seq-bench",
            maxConcurrency = 1,
        )
        val sequentialBaselineMs = measureTimeMillis {
            val seqResults = sequentialRunner.executeInternalToolCalls(calls, listOf(fakeSearchTool))
            assertEquals(4, seqResults.size)
        }

        val parallelStore = SearchAgentProgressStore()
        val parallelRunner = createRunner(
            progressStore = parallelStore,
            toolCallId = "agent-par-bench",
        )
        val parallelElapsedMs = measureTimeMillis {
            val parResults = parallelRunner.executeInternalToolCalls(calls, listOf(fakeSearchTool))
            assertEquals(listOf("s-1", "s-2", "s-3", "s-4"), parResults.map { it.toolCallId })
        }

        println("[Benchmark][SearchAgentRunner] sequential=${sequentialBaselineMs}ms parallel=${parallelElapsedMs}ms")
        assertTrue("Expected sequential baseline >= 800ms, got ${sequentialBaselineMs}ms", sequentialBaselineMs >= 800L)
        assertTrue(
            "Expected SearchAgentRunner parallel batch to finish in < 400ms (got ${parallelElapsedMs}ms, baseline ${sequentialBaselineMs}ms)",
            parallelElapsedMs < 400L,
        )
        assertEquals(listOf("id-q1", "id-q2", "id-q3", "id-q4"), parallelRunner.observedSourcesSnapshot().keys.toList())
    }

    @Test
    fun `timeout in one concurrent internal tool cancels sibling coroutines and propagates TimeoutCancellationException`() = runBlocking {
        val progressStore = SearchAgentProgressStore()
        val runner = createRunner(
            progressStore = progressStore,
            toolCallId = "agent-timeout",
            toolTimeoutMs = 100L,
        )
        val siblingCancelled = AtomicBoolean(false)

        val searchTool = Tool(
            name = "search_web",
            description = "timeout test tool",
            isConcurrencySafe = true,
            execute = { args ->
                val mode = args.jsonObject["query"]!!.jsonPrimitive.content
                if (mode == "hang") {
                    delay(5_000L)
                } else {
                    try {
                        delay(5_000L)
                    } catch (e: CancellationException) {
                        siblingCancelled.set(true)
                        throw e
                    }
                }
                buildJsonObject { put("items", buildJsonArray {}) }
            },
        )

        val calls = listOf(
            UIMessagePart.ToolCall("t-hang", "search_web", """{"query":"hang"}"""),
            UIMessagePart.ToolCall("t-sibling", "search_web", """{"query":"sibling"}"""),
        )

        try {
            runner.executeInternalToolCalls(calls, listOf(searchTool))
            fail("Expected TimeoutCancellationException")
        } catch (_: TimeoutCancellationException) {
            // Expected
        }

        assertTrue("Expected sibling coroutine to be cancelled when peer timed out", siblingCancelled.get())
    }
}
