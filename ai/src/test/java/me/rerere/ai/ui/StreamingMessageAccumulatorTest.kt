package me.rerere.ai.ui

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class StreamingMessageAccumulatorTest {

    @Test
    fun `equivalence for text, reasoning, google thought signatures, web search, images, tool calls, and tool results`() {
        val initial = listOf(
            UIMessage.system("system prompt"),
            UIMessage.user("hello"),
        )
        val t0 = Instant.fromEpochMilliseconds(1_700_000_000_000L)
        val chunks = listOf(
            // 1. OpenAI-style reasoning block 1
            deltaChunk(
                UIMessagePart.Reasoning(
                    reasoning = "Thinking step 1",
                    createdAt = t0,
                    finishedAt = null,
                    metadata = buildJsonObject { put("openai_reasoning_id", "rs_1") },
                )
            ),
            deltaChunk(
                UIMessagePart.Reasoning(
                    reasoning = " and more",
                    createdAt = t0,
                    finishedAt = null,
                    metadata = buildJsonObject { put("openai_reasoning_id", "rs_1") },
                )
            ),
            // 2. Standalone Google thoughtSignature attaches to open reasoning without closing it
            deltaChunk(
                UIMessagePart.Text(
                    text = "",
                    metadata = GoogleThoughtMetadata(thoughtSignature = "sig-r1").toMetadata(),
                )
            ),
            // 3. WebSearch arrives and finalizes prior reasoning with ws.createdAt
            deltaChunk(
                UIMessagePart.WebSearch(
                    callId = "ws_1",
                    status = WebSearchStatus.Searching,
                    action = WebSearchAction.Search,
                    queries = listOf("kotlin stringbuilder"),
                    createdAt = t0 + 2.seconds,
                )
            ),
            // 4. output_item.done metadata-only chunk for rs_1 must keep it finished
            deltaChunk(
                UIMessagePart.Reasoning(
                    reasoning = "",
                    createdAt = t0,
                    finishedAt = null,
                    metadata = buildJsonObject {
                        put("openai_reasoning_id", "rs_1")
                        put("encrypted_content", "enc_123")
                    },
                )
            ),
            // 5. WebSearch completion update
            deltaChunk(
                UIMessagePart.WebSearch(
                    callId = "ws_1",
                    status = WebSearchStatus.Completed,
                    sources = listOf(UIMessageAnnotation.UrlCitation("Kotlin", "https://kotlinlang.org")),
                    createdAt = t0 + 2.seconds,
                    finishedAt = t0 + 3.seconds,
                )
            ),
            // 6. Second reasoning block
            deltaChunk(
                UIMessagePart.Reasoning(
                    reasoning = "After search",
                    createdAt = t0 + 4.seconds,
                    finishedAt = null,
                    metadata = buildJsonObject { put("openai_reasoning_id", "rs_2") },
                )
            ),
            // 7. Text chunks (also finalizes rs_2)
            deltaChunk(
                UIMessagePart.Text("Hello "),
                annotations = listOf(UIMessageAnnotation.UrlCitation("Kotlin", "https://kotlinlang.org")),
            ),
            deltaChunk(
                UIMessagePart.Text("world!"),
                annotations = listOf(
                    UIMessageAnnotation.UrlCitation("Kotlin", "https://kotlinlang.org"),
                    UIMessageAnnotation.UrlCitation("Android", "https://developer.android.com"),
                ),
            ),
            // 8. Standalone thoughtSignature attaches to unsigned text
            deltaChunk(
                UIMessagePart.Text(
                    text = "",
                    metadata = GoogleThoughtMetadata(thoughtSignature = "sig-t1").toMetadata(),
                )
            ),
            // 9. Second standalone thoughtSignature does not overwrite sig-t1
            deltaChunk(
                UIMessagePart.Text(
                    text = "",
                    metadata = GoogleThoughtMetadata(thoughtSignature = "sig-t2").toMetadata(),
                )
            ),
            // 10. Fragmented indexed tool calls + duplicate resend + trailing echo + new call on reused index
            deltaChunk(UIMessagePart.ToolCall("", "write_file", "", index = 0)),
            deltaChunk(UIMessagePart.ToolCall("", "write_file", """{"path":"a.txt",""", index = 0)),
            deltaChunk(UIMessagePart.ToolCall("", "", """"content":"hi"}""", index = 0)),
            // Duplicate resend and trailing name echo should be ignored
            deltaChunk(UIMessagePart.ToolCall("", "write_file", """{"path":"a.txt","content":"hi"}""", index = 0)),
            deltaChunk(UIMessagePart.ToolCall("", "write_file", "", index = 0)),
            // New call reusing index 0 after previous is complete JSON
            deltaChunk(UIMessagePart.ToolCall("", "read_file", "", index = 0)),
            deltaChunk(UIMessagePart.ToolCall("", "", """{"path":"b.txt"}""", index = 0)),
            // 11. Streamed image (append then cumulative snapshot then padded)
            deltaChunk(UIMessagePart.Image("QUJD")),
            deltaChunk(UIMessagePart.Image("REVG")),
            deltaChunk(UIMessagePart.Image("QUJDREVGR0hJ", metadata = buildJsonObject { put("thoughtSignature", "img-sig") })),
            deltaChunk(UIMessagePart.Image("QUJDREVGR0hJ==")),
            deltaChunk(UIMessagePart.Image("IGNORED")),
            // 12. ToolResult insert + replace
            deltaChunk(
                UIMessagePart.ToolResult(
                    toolCallId = "tc_1",
                    toolName = "read_file",
                    content = JsonPrimitive("partial"),
                    arguments = JsonObject(emptyMap()),
                    metadata = buildJsonObject { put("k", "v1") },
                )
            ),
            deltaChunk(
                UIMessagePart.ToolResult(
                    toolCallId = "tc_1",
                    toolName = "read_file",
                    content = JsonPrimitive("final"),
                    arguments = JsonObject(emptyMap()),
                    metadata = null,
                )
            ),
            // 13. Empty choices chunk (no-op)
            MessageChunk(id = "empty", model = "test", choices = emptyList()),
        )

        var reference = initial
        val accumulator = StreamingMessageAccumulator(initial)

        for ((step, chunk) in chunks.withIndex()) {
            reference = reference.handleMessageChunk(chunk)
            accumulator.appendChunk(chunk)

            val snap = accumulator.snapshot()
            // Normalize dynamic Clock.System.now() finishedAt timestamps for exact comparison
            assertEquals(
                "Messages diverged at step $step",
                reference.normalizeReasoningFinishedAt(),
                snap.normalizeReasoningFinishedAt(),
            )
            // Signature must match snapshot's signature at every step
            assertEquals(
                "Signature diverged at step $step",
                snap.toStreamingMessageSignature(),
                accumulator.toSignature(),
            )
        }
    }

    @Test
    fun `equivalence for google interactionSteps text reordering and reasoning`() {
        val initial = listOf(UIMessage.user("hi"))
        val step1Meta = GoogleThoughtMetadata(
            interactionSteps = listOf(
                GoogleInteractionStep("turn-1", 0, buildJsonObject { put("type", "text") }, revision = 1),
            ),
        ).toMetadata()
        val step1TextMeta = buildJsonObject {
            step1Meta.forEach { (k, v) -> put(k, v) }
            put("google_interactions_text_id", "txt-1")
        }
        val chunks = listOf(
            deltaChunk(UIMessagePart.Text(text = "", metadata = step1Meta)),
            deltaChunk(
                UIMessagePart.WebSearch(
                    callId = "google_interactions:turn-1:1",
                    status = WebSearchStatus.Searching,
                    queries = listOf("q"),
                )
            ),
            deltaChunk(UIMessagePart.Text(text = "Answer ", metadata = step1TextMeta)),
            deltaChunk(UIMessagePart.Text(text = "part 2", metadata = step1TextMeta)),
        )

        var reference = initial
        val accumulator = StreamingMessageAccumulator(initial)
        for (chunk in chunks) {
            reference = reference.handleMessageChunk(chunk)
            accumulator.appendChunk(chunk)
            assertEquals(reference, accumulator.snapshot())
            assertEquals(reference.toStreamingMessageSignature(), accumulator.toSignature())
        }
    }

    @Test
    fun `equivalence for claude blank-id tool call fragments and google blank-id complete tool calls`() {
        val initial = listOf(UIMessage.user("run tools"))
        val claudeChunks = listOf(
            deltaChunk(UIMessagePart.ToolCall("toolu_1", "search_web", "")),
            deltaChunk(UIMessagePart.ToolCall("", "", """{"query":""")),
            deltaChunk(UIMessagePart.ToolCall("", "", """"hello"}""")),
        )
        var refClaude = initial
        val accClaude = StreamingMessageAccumulator(initial)
        for (chunk in claudeChunks) {
            refClaude = refClaude.handleMessageChunk(chunk)
            accClaude.appendChunk(chunk)
            assertEquals(refClaude, accClaude.snapshot())
            assertEquals(refClaude.toStreamingMessageSignature(), accClaude.toSignature())
        }

        val googleChunks = listOf(
            deltaChunk(UIMessagePart.ToolCall("", "tool_a", """{"a":1}""")),
            deltaChunk(UIMessagePart.ToolCall("", "tool_b", """{"b":2}""")),
        )
        var refGoogle = initial
        val accGoogle = StreamingMessageAccumulator(initial)
        for (chunk in googleChunks) {
            refGoogle = refGoogle.handleMessageChunk(chunk)
            accGoogle.appendChunk(chunk)
            assertEquals(refGoogle, accGoogle.snapshot())
            assertEquals(refGoogle.toStreamingMessageSignature(), accGoogle.toSignature())
        }
    }

    @Test
    fun `mergeUsage updates active message in place including usage-only final chunk`() {
        val initial = listOf(UIMessage.user("hi"))
        val accumulator = StreamingMessageAccumulator(initial)

        accumulator.appendChunk(
            chunk = deltaChunk(UIMessagePart.Text("Hello")).copy(
                usage = TokenUsage(promptTokens = 10, completionTokens = 5, totalTokens = 15),
            ),
            mergeUsage = true,
        )
        accumulator.appendChunk(
            chunk = MessageChunk(
                id = "usage-only",
                model = "test",
                choices = emptyList(),
                usage = TokenUsage(promptTokens = 10, completionTokens = 12, totalTokens = 22),
            ),
            mergeUsage = true,
        )

        val snap = accumulator.snapshot()
        assertEquals(2, snap.size)
        assertEquals(TokenUsage(promptTokens = 10, completionTokens = 12, totalTokens = 22), snap.last().usage)
    }

    @Test
    fun `snapshot is immutable and cached until next mutation`() {
        val initial = listOf(UIMessage.user("hi"))
        val accumulator = StreamingMessageAccumulator(initial)
        accumulator.appendChunk(deltaChunk(UIMessagePart.Text("Hello")))

        val snap1 = accumulator.snapshot()
        val snap1Again = accumulator.snapshot()
        assertSame(snap1, snap1Again)

        accumulator.appendChunk(deltaChunk(UIMessagePart.Text(" world")))
        val snap2 = accumulator.snapshot()

        assertNotSame(snap1, snap2)
        assertEquals("Hello", snap1.last().toContentText())
        assertEquals("Hello world", snap2.last().toContentText())
        assertEquals("Hello world", accumulator.lastContentText())
        assertFalse(accumulator.hasUnfinishedReasoning())
    }

    @Test
    fun `reset cleanly restores initial messages`() {
        val initial = listOf(UIMessage.user("hi"))
        val accumulator = StreamingMessageAccumulator(initial)
        accumulator.appendChunk(deltaChunk(UIMessagePart.Reasoning("thinking", finishedAt = null)))
        assertTrue(accumulator.hasUnfinishedReasoning())
        assertEquals(2, accumulator.messageCount)

        accumulator.reset(initial)
        assertEquals(1, accumulator.messageCount)
        assertFalse(accumulator.hasUnfinishedReasoning())
        assertEquals(initial, accumulator.snapshot())
    }

    @Test
    fun `microbenchmark 2000 chunks on 100-message history achieves over 80 percent reduction in time and allocations`() {
        val history = buildHistory(100)
        val chunks = buildBenchmarkChunks(2_000)

        // Warmup JVM JIT on all chunk types (reasoning, text, tool calls) for both paths
        val warmupChunks = buildBenchmarkChunks(300)
        repeat(5) {
            runBaselineWithGate(history, warmupChunks)
            runAccumulatorWithGate(history, warmupChunks)
        }

        val getAllocatedBytes: () -> Long = createThreadAllocatedBytesReader()

        // Measure baseline (handleMessageChunk + StreamUiUpdateGate signature on every chunk)
        val baseAllocBefore = getAllocatedBytes()
        val baseStartNs = System.nanoTime()
        val (baseResult, baseEmits) = runBaselineWithGate(history, chunks)
        val baseElapsedNs = System.nanoTime() - baseStartNs
        val baseAllocAfter = getAllocatedBytes()
        val baseAllocBytes = if (baseAllocBefore >= 0 && baseAllocAfter >= 0) baseAllocAfter - baseAllocBefore else -1L

        // Measure accumulator (appendChunk + lightweight signature on every chunk, snapshot only on emit/completion)
        val accAllocBefore = getAllocatedBytes()
        val accStartNs = System.nanoTime()
        val (accResult, accEmits) = runAccumulatorWithGate(history, chunks)
        val accElapsedNs = System.nanoTime() - accStartNs
        val accAllocAfter = getAllocatedBytes()
        val accAllocBytes = if (accAllocBefore >= 0 && accAllocAfter >= 0) accAllocAfter - accAllocBefore else -1L

        // Verify exact output and emit-count equivalence
        assertEquals(baseEmits, accEmits)
        assertEquals(
            baseResult.normalizeReasoningFinishedAt(),
            accResult.normalizeReasoningFinishedAt(),
        )

        val timeReductionPct = (1.0 - accElapsedNs.toDouble() / baseElapsedNs.toDouble()) * 100.0
        val allocReductionPct = if (baseAllocBytes > 0 && accAllocBytes >= 0) {
            (1.0 - accAllocBytes.toDouble() / baseAllocBytes.toDouble()) * 100.0
        } else {
            -1.0
        }

        println(
            "StreamingMessageAccumulator Benchmark (M=100, T=2000, uiEmits=$accEmits): " +
                "baseline=${"%.2f".format(baseElapsedNs / 1_000_000.0)}ms (${baseAllocBytes / 1024}KB) vs " +
                "accumulator=${"%.2f".format(accElapsedNs / 1_000_000.0)}ms (${accAllocBytes / 1024}KB) | " +
                "timeReduction=${"%.1f".format(timeReductionPct)}%, allocReduction=${"%.1f".format(allocReductionPct)}%"
        )

        assertTrue(
            "Expected >= 80% wall-clock reduction, got ${"%.1f".format(timeReductionPct)}% " +
                "(baseline=${baseElapsedNs / 1e6}ms, accumulator=${accElapsedNs / 1e6}ms)",
            timeReductionPct >= 80.0,
        )
        if (baseAllocBytes > 0 && accAllocBytes >= 0) {
            assertTrue(
                "Expected >= 80% heap allocation reduction, got ${"%.1f".format(allocReductionPct)}% " +
                    "(baseline=${baseAllocBytes / 1024}KB, accumulator=${accAllocBytes / 1024}KB)",
                allocReductionPct >= 80.0,
            )
        }
    }

    @Test
    fun `accumulation scales linearly with chunk count and is independent of history size`() {
        val getAllocatedBytes = createThreadAllocatedBytesReader()
        val smallHistory = buildHistory(10)
        val largeHistory = buildHistory(200)
        val chunks500 = buildBenchmarkChunks(500)
        val chunks2000 = buildBenchmarkChunks(2_000)

        // Warmup
        repeat(3) {
            runPureAccumulation(smallHistory, chunks500)
            runPureAccumulation(largeHistory, chunks500)
        }

        val allocSmallBefore = getAllocatedBytes()
        runPureAccumulation(smallHistory, chunks2000)
        val allocSmall = getAllocatedBytes() - allocSmallBefore

        val allocLargeBefore = getAllocatedBytes()
        runPureAccumulation(largeHistory, chunks2000)
        val allocLarge = getAllocatedBytes() - allocLargeBefore

        val alloc500Before = getAllocatedBytes()
        runPureAccumulation(largeHistory, chunks500)
        val alloc500 = getAllocatedBytes() - alloc500Before

        if (allocSmall > 0 && allocLarge > 0 && alloc500 > 0) {
            // Increasing history size 20x (10 -> 200 messages) must NOT scale per-chunk allocations
            val historyRatio = allocLarge.toDouble() / allocSmall.toDouble()
            assertTrue(
                "Expected history-independent allocations (M=200 vs M=10 ratio < 1.5x), got ${"%.2f".format(historyRatio)}x " +
                    "(M=10: ${allocSmall / 1024}KB, M=200: ${allocLarge / 1024}KB)",
                historyRatio < 1.5,
            )
            // Increasing chunk count 4x (500 -> 2000) should scale roughly linearly (< 6x, far below quadratic 16x)
            val chunkRatio = allocLarge.toDouble() / alloc500.toDouble()
            assertTrue(
                "Expected linear allocation scaling (T=2000 vs T=500 ratio < 6.0x), got ${"%.2f".format(chunkRatio)}x " +
                    "(T=500: ${alloc500 / 1024}KB, T=2000: ${allocLarge / 1024}KB)",
                chunkRatio < 6.0,
            )
        }
    }

    private fun runPureAccumulation(history: List<UIMessage>, chunks: List<MessageChunk>): List<UIMessage> {
        val accumulator = StreamingMessageAccumulator(history)
        for (chunk in chunks) {
            accumulator.appendChunk(chunk)
        }
        return accumulator.snapshot()
    }

    @Suppress("DEPRECATION")
    private fun createThreadAllocatedBytesReader(): () -> Long {
        return runCatching<() -> Long> {
            val mgmtFactory = Class.forName("java.lang.management.ManagementFactory")
            val bean = mgmtFactory.getMethod("getThreadMXBean").invoke(null)
            val sunThreadBeanClass = Class.forName("com.sun.management.ThreadMXBean")
            if (!sunThreadBeanClass.isInstance(bean)) return { -1L }
            val isSupported = sunThreadBeanClass.getMethod("isThreadAllocatedMemorySupported").invoke(bean) as Boolean
            if (!isSupported) return { -1L }
            sunThreadBeanClass.getMethod("setThreadAllocatedMemoryEnabled", Boolean::class.javaPrimitiveType)
                .invoke(bean, true)
            val getBytesMethod = sunThreadBeanClass.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)
            val threadId = Thread.currentThread().id
            return { getBytesMethod.invoke(bean, threadId) as Long }
        }.getOrElse { { -1L } }
    }

    private fun runBaselineWithGate(
        history: List<UIMessage>,
        chunks: List<MessageChunk>,
    ): Pair<List<UIMessage>, Int> {
        var messages = history
        var lastEmitAtMs: Long? = null
        var lastSignature: StreamingMessageSignature? = null
        var nowMs = 0L
        var emits = 0
        for (chunk in chunks) {
            nowMs += 5L
            messages = messages.handleMessageChunk(chunk)
            val sig = messages.toStreamingMessageSignature()
            val intervalMs = computeBenchmarkIntervalMs(sig.visibleChars)
            val shouldEmit = lastEmitAtMs == null ||
                lastSignature?.hasSameStructure(sig) != true ||
                intervalMs == 0L ||
                nowMs - lastEmitAtMs >= intervalMs
            if (shouldEmit) {
                lastEmitAtMs = nowMs
                lastSignature = sig
                emits++
            }
        }
        return messages to emits
    }

    private fun runAccumulatorWithGate(
        history: List<UIMessage>,
        chunks: List<MessageChunk>,
    ): Pair<List<UIMessage>, Int> {
        val accumulator = StreamingMessageAccumulator(history)
        var lastEmitAtMs: Long? = null
        var lastSignature: StreamingMessageSignature? = null
        var nowMs = 0L
        var emits = 0
        var lastSnapshot = history

        for (chunk in chunks) {
            nowMs += 5L
            accumulator.appendChunk(chunk)
            val sig = accumulator.toSignature()
            val intervalMs = computeBenchmarkIntervalMs(sig.visibleChars)
            val shouldEmit = lastEmitAtMs == null ||
                lastSignature?.hasSameStructure(sig) != true ||
                intervalMs == 0L ||
                nowMs - lastEmitAtMs >= intervalMs
            if (shouldEmit) {
                lastEmitAtMs = nowMs
                lastSignature = sig
                lastSnapshot = accumulator.snapshot()
                emits++
            }
        }
        return accumulator.snapshot() to emits
    }

    private fun computeBenchmarkIntervalMs(visibleChars: Int): Long = when {
        visibleChars <= 1_000 -> 0L
        visibleChars <= 2_500 -> 120L
        visibleChars <= 5_000 -> 180L
        visibleChars <= 10_000 -> 260L
        else -> 360L
    }

    private fun buildHistory(count: Int): List<UIMessage> = (0 until count).map { i ->
        UIMessage(
            role = if (i % 2 == 0) MessageRole.USER else MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("Historical message #$i with some conversation context.")),
        )
    }.let { list ->
        // Ensure last message is USER so streaming starts a new ASSISTANT message
        if (list.last().role == MessageRole.USER) list
        else list.dropLast(1) + UIMessage.user("Final user prompt")
    }

    private fun buildBenchmarkChunks(totalChunks: Int): List<MessageChunk> {
        val reasoningCount = (totalChunks * 0.25).toInt()
        val toolCount = (totalChunks * 0.05).toInt().coerceAtLeast(3)
        val textCount = totalChunks - reasoningCount - toolCount
        val chunks = ArrayList<MessageChunk>(totalChunks)
        val t0 = Instant.fromEpochMilliseconds(1_700_000_000_000L)

        for (i in 0 until reasoningCount) {
            chunks.add(
                deltaChunk(
                    UIMessagePart.Reasoning(
                        reasoning = "reasoning token $i ",
                        createdAt = t0,
                        finishedAt = null,
                    )
                )
            )
        }
        for (i in 0 until textCount) {
            chunks.add(deltaChunk(UIMessagePart.Text("response chunk $i with markdown content. ")))
        }
        for (i in 0 until toolCount) {
            val part = when (i) {
                0 -> UIMessagePart.ToolCall("call_bench", "write_file", "{\"data\":\"", index = 0)
                toolCount - 1 -> UIMessagePart.ToolCall("", "", "end\"}", index = 0)
                else -> UIMessagePart.ToolCall("", "", "payload_fragment_${i}_", index = 0)
            }
            chunks.add(deltaChunk(part))
        }
        return chunks
    }

    private fun deltaChunk(
        vararg parts: UIMessagePart,
        annotations: List<UIMessageAnnotation> = emptyList(),
    ): MessageChunk {
        return MessageChunk(
            id = "chunk",
            model = "test-model",
            choices = listOf(
                UIMessageChoice(
                    index = 0,
                    delta = UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = parts.toList(),
                        annotations = annotations,
                    ),
                    message = null,
                    finishReason = null,
                )
            ),
        )
    }

    private fun List<UIMessage>.normalizeReasoningFinishedAt(): List<UIMessage> {
        val fixed = Instant.fromEpochMilliseconds(1_700_000_123_456L)
        return map { msg ->
            msg.copy(
                parts = msg.parts.map { part ->
                    if (part is UIMessagePart.Reasoning && part.finishedAt != null) {
                        part.copy(finishedAt = fixed)
                    } else {
                        part
                    }
                }
            )
        }
    }
}
