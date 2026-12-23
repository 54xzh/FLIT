package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.InterruptedGenerationReason
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.finalizeInterruptedGenerationMessages
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatGenerationErrorTest {

    @Test
    fun `formatGenerationErrorSummary strips stack trace lines and truncates long text`() {
        val raw = """
            HTTP 429 Too Many Requests: Rate limit exceeded for model gpt-4o.
            at me.rerere.ai.provider.OpenAIProvider.streamText(OpenAIProvider.kt:142)
            at kotlinx.coroutines.flow.FlowKt.collect(Flow.kt:99)
            ... 24 more
        """.trimIndent()

        val summary = formatGenerationErrorSummary(raw)
        assertEquals("HTTP 429 Too Many Requests: Rate limit exceeded for model gpt-4o.", summary)

        val longText = "Provider timeout error. ".repeat(30)
        val truncated = formatGenerationErrorSummary(longText, maxChars = 80)
        assertTrue(truncated.length <= 80)
        assertTrue(truncated.endsWith("…"))
    }

    @Test
    fun `toActiveGenerationErrorOrNull returns error only for GenerationFailed`() {
        val convId = Uuid.random()
        val failedConv = Conversation.ofId(id = convId).copy(
            interruptionReason = InterruptedGenerationReason.GenerationFailed,
            interruptionDetail = "Connection timed out",
        )
        val activeError = failedConv.toActiveGenerationErrorOrNull()
        assertNotNull(activeError)
        assertEquals(convId, activeError?.conversationId)
        assertEquals("Connection timed out", activeError?.message)

        val userCancelledConv = failedConv.copy(
            interruptionReason = InterruptedGenerationReason.UserCancelled,
            interruptionDetail = null,
        )
        assertNull(userCancelledConv.toActiveGenerationErrorOrNull())

        val replacedConv = failedConv.copy(
            interruptionReason = InterruptedGenerationReason.ReplacedByNewRequest,
            interruptionDetail = null,
        )
        assertNull(replacedConv.toActiveGenerationErrorOrNull())

        val normalConv = failedConv.copy(
            interruptionReason = null,
            interruptionDetail = null,
        )
        assertNull(normalConv.toActiveGenerationErrorOrNull())
    }

    @Test
    fun `resolveRetryTargetMessage supports failure before any assistant output`() {
        val userMessage = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("Explain coroutines")),
        )
        val conversation = Conversation.ofId(
            id = Uuid.random(),
            messages = listOf(userMessage.toMessageNode()),
        ).copy(
            interruptionReason = InterruptedGenerationReason.GenerationFailed,
            interruptionDetail = "Network unreachable",
        )

        val retryTarget = resolveRetryTargetMessage(conversation)
        assertEquals(userMessage.id, retryTarget?.id)
        assertNull(resolveContinueTargetMessage(conversation))

        // Error state must never inject visible error prose into prompt history
        val promptTexts = conversation.currentMessages
            .flatMap { it.parts }
            .filterIsInstance<UIMessagePart.Text>()
            .map { it.text }
        assertFalse(promptTexts.any { it.contains("Network unreachable") })
    }

    @Test
    fun `resolveRetryTargetMessage and resolveContinueTargetMessage work after partial assistant output`() {
        val userMessage = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("Write a poem")),
        )
        val partialAssistant = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("Roses are red,")),
        )
        val finalizedMessages = listOf(userMessage, partialAssistant)
            .finalizeInterruptedGenerationMessages(
                reason = InterruptedGenerationReason.GenerationFailed,
                detail = "Stream closed unexpectedly",
            )
        val conversation = Conversation.ofId(
            id = Uuid.random(),
            messages = finalizedMessages.map { it.toMessageNode() },
        ).copy(
            interruptionReason = InterruptedGenerationReason.GenerationFailed,
            interruptionDetail = "Stream closed unexpectedly",
        )

        val retryTarget = resolveRetryTargetMessage(conversation)
        assertEquals(partialAssistant.id, retryTarget?.id)

        val continueTarget = resolveContinueTargetMessage(conversation)
        assertEquals(partialAssistant.id, continueTarget?.id)
    }

    @Test
    fun `InterruptedGenerationReason wireValue round-trips cleanly`() {
        InterruptedGenerationReason.entries.forEach { reason ->
            assertEquals(reason, InterruptedGenerationReason.fromWireValue(reason.wireValue))
        }
        assertNull(InterruptedGenerationReason.fromWireValue(null))
        assertNull(InterruptedGenerationReason.fromWireValue("unknown_reason"))
    }
}
