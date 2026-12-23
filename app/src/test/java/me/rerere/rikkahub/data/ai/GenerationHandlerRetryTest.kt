package me.rerere.rikkahub.data.ai

import java.io.IOException
import java.net.SocketException
import kotlinx.coroutines.CancellationException
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.MessageChunk
import me.rerere.ai.ui.StreamingMessageAccumulator
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageChoice
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.handleMessageChunk
import me.rerere.ai.util.HttpStatusException
import me.rerere.ai.util.RawResponseException
import me.rerere.rikkahub.ui.activity.applyTextSelectionChunk
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationHandlerRetryTest {
    @Test
    fun shouldRetryHttpRequest_retriesTemporaryHttpErrors() {
        val retryableCodes = listOf(408, 429, 500, 502, 503, 504)

        retryableCodes.forEach { code ->
            assertTrue(
                "HTTP $code should be retried",
                shouldRetryHttpRequest(
                    throwable = HttpStatusException(code, "temporary error"),
                    attempt = 1,
                    maxRetries = 2,
                )
            )
        }
    }

    @Test
    fun shouldRetryHttpRequest_ignoresPermanentHttpErrors() {
        val permanentCodes = listOf(400, 401, 403, 404, 422)

        permanentCodes.forEach { code ->
            assertFalse(
                "HTTP $code should not be retried",
                shouldRetryHttpRequest(
                    throwable = HttpStatusException(code, "permanent error"),
                    attempt = 1,
                    maxRetries = 2,
                )
            )
        }
    }

    @Test
    fun shouldRetryHttpRequest_retriesNetworkErrors() {
        assertTrue(
            shouldRetryHttpRequest(
                throwable = IOException("timeout"),
                attempt = 1,
                maxRetries = 2,
            )
        )
    }

    @Test
    fun shouldRetryHttpRequest_doesNotRetryAfterStreamOutputOrCancellation() {
        assertFalse(
            shouldRetryHttpRequest(
                throwable = HttpStatusException(503, "temporary error"),
                attempt = 1,
                maxRetries = 2,
                emittedAnyChunk = true,
            )
        )
        assertFalse(
            shouldRetryHttpRequest(
                throwable = IOException("canceled", CancellationException("user canceled")),
                attempt = 1,
                maxRetries = 2,
            )
        )
    }

    @Test
    fun shouldAutoContinueOnNetworkError_returnsTrueForNetworkIOException() {
        assertTrue(IOException("socket closed").shouldAutoContinueOnNetworkError())
    }

    @Test
    fun shouldAutoContinueOnNetworkError_walksCauseChainForIOException() {
        val wrapped = RuntimeException("request failed", IOException("connection reset"))
        assertTrue(wrapped.shouldAutoContinueOnNetworkError())
    }

    @Test
    fun shouldAutoContinueOnNetworkError_excludesSseCanceledIOException() {
        assertFalse(IOException("canceled").shouldAutoContinueOnNetworkError())
        assertFalse(IOException("cancelled").shouldAutoContinueOnNetworkError())
    }

    @Test
    fun shouldAutoContinueOnNetworkError_excludesCancellationException() {
        assertFalse(CancellationException("user stopped").shouldAutoContinueOnNetworkError())
    }

    @Test
    fun shouldAutoContinueOnNetworkError_excludesCancellationInCauseChain() {
        val wrapped = RuntimeException("wrap", CancellationException("user stopped"))
        assertFalse(wrapped.shouldAutoContinueOnNetworkError())
    }

    @Test
    fun shouldAutoContinueOnNetworkError_excludesHttpStatusErrors() {
        // 网络续写只覆盖 IO 错误，不覆盖 5xx/429 等 HTTP 状态码错
        listOf(408, 429, 500, 502, 503, 504).forEach { code ->
            assertFalse(
                "HTTP $code should not trigger network auto-continue",
                HttpStatusException(code, "server error").shouldAutoContinueOnNetworkError(),
            )
        }
    }

    @Test
    fun shouldAutoContinueOnNetworkError_excludesGenericExceptions() {
        assertFalse(IllegalStateException("bad state").shouldAutoContinueOnNetworkError())
        assertFalse(RuntimeException("other").shouldAutoContinueOnNetworkError())
    }

    @Test
    fun shouldAutoContinueOnNetworkError_matchesWrappedStreamResetCancelAndConnectionReset() {
        val streamReset = RawResponseException(
            message = "stream was reset: CANCEL",
            rawResponse = "",
            cause = HttpStatusException(
                statusCode = 200,
                message = "stream was reset: CANCEL",
                cause = StreamResetException(ErrorCode.CANCEL),
            ),
        )
        val connectionReset = RawResponseException(
            message = "Connection reset",
            rawResponse = "",
            cause = SocketException("Connection reset"),
        )

        assertTrue(streamReset.shouldAutoContinueOnNetworkError())
        assertTrue(connectionReset.shouldAutoContinueOnNetworkError())
    }

    @Test
    fun shouldRetryStreamStep_retriesNetworkErrorsEvenWhenDefaultHttpRetriesIsZeroAndEmptyChunkArrived() {
        val error = StreamResetException(ErrorCode.CANCEL)

        assertTrue(
            shouldRetryStreamStep(
                throwable = error,
                attempt = 1,
                configuredMaxHttpRetries = 0,
                stepProducedVisibleContent = false,
                emittedAnyChunk = true,
            )
        )
        assertTrue(
            shouldRetryStreamStep(
                throwable = error,
                attempt = 2,
                configuredMaxHttpRetries = 0,
                stepProducedVisibleContent = false,
                emittedAnyChunk = true,
            )
        )
        assertFalse(
            shouldRetryStreamStep(
                throwable = error,
                attempt = 3,
                configuredMaxHttpRetries = 0,
                stepProducedVisibleContent = false,
                emittedAnyChunk = true,
            )
        )
    }

    @Test
    fun shouldRetryStreamStep_stopsWhenStepAlreadyProducedVisibleContentOrUserCancelled() {
        assertFalse(
            shouldRetryStreamStep(
                throwable = SocketException("Connection reset"),
                attempt = 1,
                configuredMaxHttpRetries = 3,
                stepProducedVisibleContent = true,
                emittedAnyChunk = true,
            )
        )
        assertFalse(
            shouldRetryStreamStep(
                throwable = CancellationException("user stopped"),
                attempt = 1,
                configuredMaxHttpRetries = 3,
                stepProducedVisibleContent = false,
                emittedAnyChunk = false,
            )
        )
        assertFalse(
            shouldRetryStreamStep(
                throwable = IOException("canceled"),
                attempt = 1,
                configuredMaxHttpRetries = 3,
                stepProducedVisibleContent = false,
                emittedAnyChunk = false,
            )
        )
    }

    @Test
    fun computeStreamStepRetryDelayMs_appliesExponentialBackoffForNetworkErrors() {
        val networkError = SocketException("Connection reset")
        assertEquals(1_500L, computeStreamStepRetryDelayMs(networkError, attempt = 1, configuredRetryDelaySeconds = 1))
        assertEquals(3_000L, computeStreamStepRetryDelayMs(networkError, attempt = 2, configuredRetryDelaySeconds = 1))
        assertEquals(6_000L, computeStreamStepRetryDelayMs(networkError, attempt = 3, configuredRetryDelaySeconds = 1))
        assertEquals(30_000L, computeStreamStepRetryDelayMs(networkError, attempt = 5, configuredRetryDelaySeconds = 10))

        val http503 = HttpStatusException(503, "Service Unavailable")
        assertEquals(2_000L, computeStreamStepRetryDelayMs(http503, attempt = 2, configuredRetryDelaySeconds = 2))
    }

    @Test
    fun computeHttpRetryDelayMs_usesFixedConfiguredDelay() {
        assertEquals(1_000L, computeHttpRetryDelayMs(0))
        assertEquals(12_000L, computeHttpRetryDelayMs(12))
        assertEquals(30_000L, computeHttpRetryDelayMs(99))
    }

    @Test
    fun computeStreamUiUpdateIntervalMs_usesLengthBasedBuckets() {
        assertEquals(0L, computeStreamUiUpdateIntervalMs(1_000))
        assertEquals(120L, computeStreamUiUpdateIntervalMs(1_001))
        assertEquals(120L, computeStreamUiUpdateIntervalMs(2_500))
        assertEquals(180L, computeStreamUiUpdateIntervalMs(2_501))
        assertEquals(180L, computeStreamUiUpdateIntervalMs(5_000))
        assertEquals(260L, computeStreamUiUpdateIntervalMs(5_001))
        assertEquals(260L, computeStreamUiUpdateIntervalMs(10_000))
        assertEquals(360L, computeStreamUiUpdateIntervalMs(10_001))
    }

    @Test
    fun streamUiUpdateGate_throttlesOnlyLongTextUpdates() {
        var now = 0L
        val gate = StreamUiUpdateGate(nowMs = { now })
        val message = UIMessage.assistant("x".repeat(1_001))

        assertTrue(gate.shouldEmit(listOf(message), emptySet()))

        now = 60L
        assertFalse(
            gate.shouldEmit(
                listOf(message.withText("x".repeat(1_100))),
                emptySet(),
            )
        )

        now = 120L
        assertTrue(
            gate.shouldEmit(
                listOf(message.withText("x".repeat(1_200))),
                emptySet(),
            )
        )
    }

    @Test
    fun streamUiUpdateGate_keepsShortTextImmediate() {
        var now = 0L
        val gate = StreamUiUpdateGate(nowMs = { now })
        val message = UIMessage.assistant("x")

        assertTrue(gate.shouldEmit(listOf(message), emptySet()))

        now = 1L
        assertTrue(
            gate.shouldEmit(
                listOf(message.withText("x".repeat(900))),
                emptySet(),
            )
        )
    }

    @Test
    fun streamUiUpdateGate_emitsFinishAndStructuralChangesImmediately() {
        var now = 0L
        val gate = StreamUiUpdateGate(nowMs = { now })
        val message = UIMessage.assistant("x".repeat(10_001))

        assertTrue(gate.shouldEmit(listOf(message), emptySet()))

        now = 1L
        assertTrue(
            gate.shouldEmit(
                listOf(message.withText("x".repeat(10_100))),
                setOf("stop"),
            )
        )

        val gateForToolCall = StreamUiUpdateGate(nowMs = { now })
        val toolMessage = message.copy(
            parts = message.parts + UIMessagePart.ToolCall(
                toolCallId = "call-1",
                toolName = "search_web",
                arguments = "{}",
            )
        )

        assertTrue(gateForToolCall.shouldEmit(listOf(message), emptySet()))

        now = 2L
        assertTrue(gateForToolCall.shouldEmit(listOf(toolMessage), emptySet()))
    }

    @Test
    fun streamUiUpdateGate_accumulatorMatchesListEmitDecisionsAcrossAllScenarios() {
        var nowList = 0L
        var nowAcc = 0L
        val listGate = StreamUiUpdateGate(nowMs = { nowList })
        val accGate = StreamUiUpdateGate(nowMs = { nowAcc })

        val history = (0 until 50).map { i ->
            UIMessage.user("history $i")
        }
        var messages = history
        val accumulator = StreamingMessageAccumulator(history)

        val steps = listOf(
            // Short text: immediate emits
            0L to (textChunk("hello") to emptySet<String>()),
            1L to (textChunk(" ".repeat(500)) to emptySet()),
            // Cross 1,000 chars: throttled to 120ms
            10L to (textChunk("x".repeat(600)) to emptySet()),
            60L to (textChunk("y".repeat(200)) to emptySet()),
            130L to (textChunk("z".repeat(200)) to emptySet()),
            // Structural change (tool call): immediate emit even within throttle interval
            140L to (
                MessageChunk(
                    id = "tc",
                    model = "m",
                    choices = listOf(
                        UIMessageChoice(
                            index = 0,
                            delta = UIMessage(
                                role = MessageRole.ASSISTANT,
                                parts = listOf(UIMessagePart.ToolCall("call-1", "search_web", "{\"q\":\"a\"}")),
                            ),
                            message = null,
                            finishReason = null,
                        )
                    ),
                ) to emptySet()
            ),
            // Finish reason: immediate emit even within throttle interval
            145L to (textChunk("done") to setOf("stop")),
        )

        var snapshotMaterializations = 0
        for ((timestamp, pair) in steps) {
            val (chunk, finishReasons) = pair
            nowList = timestamp
            nowAcc = timestamp
            messages = messages.handleMessageChunk(chunk)
            accumulator.appendChunk(chunk)

            val listEmit = listGate.shouldEmit(messages, finishReasons)
            val accEmit = accGate.shouldEmit(accumulator, finishReasons)
            assertEquals("Emit decision diverged at t=$timestamp", listEmit, accEmit)
            if (accEmit) {
                snapshotMaterializations++
                assertEquals(messages, accumulator.snapshot())
            }
        }
        // Step at t=60ms was throttled, so fewer snapshots than chunks were materialized
        assertTrue(snapshotMaterializations < steps.size)
    }

    @Test
    fun retryRollback_resetsAccumulatorAndChecksVisibleContentOnCurrentState() {
        val stepInitial = listOf(UIMessage.user("prompt"))
        val accumulator = StreamingMessageAccumulator(stepInitial)

        // Reasoning-only chunk should not count as visible content
        accumulator.appendChunk(
            MessageChunk(
                id = "r1",
                model = "m",
                choices = listOf(
                    UIMessageChoice(
                        index = 0,
                        delta = UIMessage(
                            role = MessageRole.ASSISTANT,
                            parts = listOf(UIMessagePart.Reasoning("thinking...", finishedAt = null)),
                        ),
                        message = null,
                        finishReason = null,
                    )
                ),
            )
        )
        assertFalse(
            hasStepProducedVisibleContent(
                stepStartMessages = stepInitial,
                currentMessages = accumulator.snapshot(),
            )
        )

        // Reset cleanly rolls back to stepInitial
        accumulator.reset(stepInitial)
        assertEquals(stepInitial, accumulator.snapshot())

        // Once text arrives, visible content is detected even if throttled (before any UI emit)
        accumulator.appendChunk(textChunk("visible answer"))
        assertTrue(
            hasStepProducedVisibleContent(
                stepStartMessages = stepInitial,
                currentMessages = accumulator.snapshot(),
            )
        )
    }

    @Test
    fun textSelectionAndTranslationAccumulators_streamWithoutCopyingHistoricalMessages() {
        val systemMsg = UIMessage.system("Translate to English")
        val userMsg = UIMessage.user("你好世界")
        val initial = listOf(systemMsg, userMsg)
        val accumulator = StreamingMessageAccumulator(initial)
        val model = Model(modelId = "test-model", displayName = "Test Model")

        val reasoningChunk = MessageChunk(
            id = "r1",
            model = "test-model",
            choices = listOf(
                UIMessageChoice(
                    index = 0,
                    delta = UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = listOf(UIMessagePart.Reasoning("Thinking about translation", finishedAt = null)),
                    ),
                    message = null,
                    finishReason = null,
                )
            ),
        )
        val stateDuringReasoning = applyTextSelectionChunk(accumulator, reasoningChunk, model)
        assertEquals("", stateDuringReasoning.responseText)
        assertTrue(stateDuringReasoning.isReasoning)
        assertTrue(stateDuringReasoning.isStreaming)

        val stateAfterText1 = applyTextSelectionChunk(accumulator, textChunk("Hello "), model)
        assertEquals("Hello", stateAfterText1.responseText)
        assertFalse(stateAfterText1.isReasoning)

        val stateAfterText2 = applyTextSelectionChunk(accumulator, textChunk("world!"), model)
        assertEquals("Hello world!", stateAfterText2.responseText)
        assertFalse(stateAfterText2.isReasoning)

        val snapshot = accumulator.snapshot()
        assertEquals(3, snapshot.size)
        // Historical prefix messages retain exact object identity (never copied/replaced)
        assertTrue(snapshot[0] === systemMsg)
        assertTrue(snapshot[1] === userMsg)
        assertEquals(model.id, snapshot[2].modelId)
    }

    @Test
    fun shouldIncludeCurrentDateSection_includesSearchAgentTool() {
        assertTrue(shouldIncludeCurrentDateSection(listOf("search_web")))
        assertTrue(shouldIncludeCurrentDateSection(listOf("search_agent")))
        assertFalse(shouldIncludeCurrentDateSection(listOf("memory_search")))
    }

    private fun textChunk(text: String): MessageChunk {
        return MessageChunk(
            id = "chunk",
            model = "test-model",
            choices = listOf(
                UIMessageChoice(
                    index = 0,
                    delta = UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = listOf(UIMessagePart.Text(text)),
                    ),
                    message = null,
                    finishReason = null,
                )
            ),
        )
    }

    private fun UIMessage.withText(text: String): UIMessage {
        return copy(parts = listOf(UIMessagePart.Text(text)))
    }
}
