package me.rerere.rikkahub.service

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.MESSAGE_INTERRUPTED_APP_CONTEXT
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class HiddenContinueRequestTest {
    @Test
    fun `appendHiddenContinueRequest appends hidden user message`() {
        val messages = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("hello"))),
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("world"))),
        )

        val updated = appendHiddenContinueRequest(messages, "continue please")

        assertEquals(messages.size + 1, updated.size)
        val last = updated.last()
        assertEquals(MessageRole.USER, last.role)
        assertEquals("continue please", (last.parts.first() as UIMessagePart.Text).text)
    }

    @Test
    fun `appendHiddenContinueRequest keeps messages when prompt is blank`() {
        val messages = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("hello"))),
        )

        val updated = appendHiddenContinueRequest(messages, "   ")

        assertEquals(messages, updated)
    }

    @Test
    fun `dedupeContinuationText trims repeated prefix when overlap is large enough`() {
        val original = "0123456789".repeat(8)
        val overlap = original.takeLast(24)
        val full = original + overlap + "NEW_CONTENT"

        val deduped = dedupeContinuationText(
            originalText = original,
            generatedFullText = full,
            minOverlap = 20,
            maxOverlap = 64,
        )

        assertEquals(original + "NEW_CONTENT", deduped)
    }

    @Test
    fun `dedupeContinuationText keeps text when overlap is below threshold`() {
        val original = "abcdefghij".repeat(8)
        val overlap = original.takeLast(10)
        val full = original + overlap + "TAIL"

        val deduped = dedupeContinuationText(
            originalText = original,
            generatedFullText = full,
            minOverlap = 20,
            maxOverlap = 64,
        )

        assertEquals(full, deduped)
    }

    @Test
    fun `applyContinuationDedupe only modifies text parts and keeps other parts`() {
        val messageId = Uuid.random()
        val original = "0123456789".repeat(8)
        val overlap = original.takeLast(24)
        val full = original + overlap + "NEW"

        val message = UIMessage(
            id = messageId,
            role = MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Reasoning(reasoning = "thinking..."),
                UIMessagePart.Text(full),
                UIMessagePart.Image(url = "file://image.png"),
            ),
        )
        val conversation = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(message.toMessageNode()),
        )

        val updated = applyContinuationDedupe(
            conversation = conversation,
            config = ContinuationDedupeConfig(
                targetMessageId = messageId,
                originalText = original,
                minOverlap = 20,
                maxOverlap = 64,
            )
        )

        val updatedMessage = updated.currentMessages.first()
        val textParts = updatedMessage.parts.filterIsInstance<UIMessagePart.Text>()
        assertEquals(1, textParts.size)
        assertEquals(original + "NEW", textParts.first().text)
        assertTrue(updatedMessage.parts.any { it is UIMessagePart.Reasoning })
        assertTrue(updatedMessage.parts.any { it is UIMessagePart.Image })
    }

    @Test
    fun `isTrailingTurnInterrupted detects hidden marker, trailing tool result, and reasoning only tails`() {
        val user = UIMessage.user("帮我查一下")
        val normalAssistant = UIMessage.assistant("已经查好了。")
        assertFalse(isTrailingTurnInterrupted(listOf(user.toMessageNode(), normalAssistant.toMessageNode())))

        val marker = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("<app_context>$MESSAGE_INTERRUPTED_APP_CONTEXT</app_context>")),
        )
        assertTrue(
            isTrailingTurnInterrupted(
                listOf(user.toMessageNode(), normalAssistant.toMessageNode(), marker.toMessageNode())
            )
        )

        val toolCallAssistant = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.ToolCall("call_1", "search_web", """{"q":"a"}""")),
        )
        val toolResult = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult(
                    toolCallId = "call_1",
                    toolName = "search_web",
                    content = JsonPrimitive("ok"),
                    arguments = JsonPrimitive("{}"),
                )
            ),
        )
        assertTrue(
            isTrailingTurnInterrupted(
                listOf(user.toMessageNode(), toolCallAssistant.toMessageNode(), toolResult.toMessageNode())
            )
        )

        val reasoningOnly = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Reasoning("思考到一半")),
        )
        assertTrue(
            isTrailingTurnInterrupted(
                listOf(user.toMessageNode(), reasoningOnly.toMessageNode())
            )
        )
    }

    @Test
    fun `resolveResumePlan continues half written text and strips trailing interrupted marker`() {
        val user = UIMessage.user("写一篇文章")
        val partialAssistant = UIMessage.assistant("第一段写到这里")
        val marker = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("<app_context>$MESSAGE_INTERRUPTED_APP_CONTEXT</app_context>")),
        )
        val conversation = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(user.toMessageNode(), partialAssistant.toMessageNode(), marker.toMessageNode()),
        )

        val plan = resolveResumePlan(conversation, partialAssistant)

        assertEquals(
            ResumePlan.ContinueAssistantText(
                targetMessageId = partialAssistant.id,
                keepNodeEndIndex = 1,
                originalText = "第一段写到这里",
                stripTrailingNodes = true,
                stripUnexecutedToolCalls = false,
            ),
            plan,
        )
    }

    @Test
    fun `resolveResumePlan preserves completed multi round tool results when next step failed`() {
        val user = UIMessage.user("帮我分析代码")
        val call1 = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.ToolCall("call_1", "read_file", """{"path":"a.kt"}""")),
        )
        val result1 = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult("call_1", "read_file", JsonPrimitive("file A"), JsonPrimitive("{}"))
            ),
        )
        val call2 = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.ToolCall("call_2", "read_file", """{"path":"b.kt"}""")),
        )
        val result2 = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult("call_2", "read_file", JsonPrimitive("file B"), JsonPrimitive("{}"))
            ),
        )
        val marker = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("<app_context>$MESSAGE_INTERRUPTED_APP_CONTEXT</app_context>")),
        )
        val conversation = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(user, call1, result1, call2, result2, marker).map { it.toMessageNode() },
        )

        val plan = resolveResumePlan(conversation, call2)

        assertEquals(
            ResumePlan.ResumeNextStep(
                keepNodeEndIndex = 4,
                trimConversationToKeepEnd = true,
            ),
            plan,
        )
        // 旧轮次的助手消息不可直接作为末尾断点继续
        assertNull(resolveResumePlan(conversation, call1))
    }

    @Test
    fun `resolveResumePlan rolls back only failed interrupted tool call step while keeping earlier rounds`() {
        val user = UIMessage.user("查一下")
        val call1 = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.ToolCall("call_1", "search_web", """{"q":"1"}""")),
        )
        val result1 = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult("call_1", "search_web", JsonPrimitive("real result"), JsonPrimitive("{}"))
            ),
        )
        val brokenCall2 = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.ToolCall("call_2", "search_web", "{}")),
        )
        val interruptedResult2 = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult(
                    toolCallId = "call_2",
                    toolName = "search_web",
                    content = buildJsonObject {
                        put("status", "interrupted")
                        put("reason", "generation_failed")
                        put("message", "stream was reset: CANCEL")
                    },
                    arguments = JsonPrimitive("{}"),
                )
            ),
        )
        val marker = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text("<app_context>$MESSAGE_INTERRUPTED_APP_CONTEXT</app_context>")),
        )
        val conversation = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(user, call1, result1, brokenCall2, interruptedResult2, marker).map { it.toMessageNode() },
        )

        val plan = resolveResumePlan(conversation, brokenCall2)

        // 只回滚 brokenCall2 + interruptedResult2 + marker，保留 index 0..2（第 1 轮真实工具结果）
        assertEquals(
            ResumePlan.ResumeNextStep(
                keepNodeEndIndex = 2,
                trimConversationToKeepEnd = true,
            ),
            plan,
        )
    }

    @Test
    fun `resolveResumePlan rolls back reasoning only assistant message and strips unexecuted tool calls on text continue`() {
        val user = UIMessage.user("你好")
        val reasoningOnly = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Reasoning("先想一下")),
        )
        val reasoningConv = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(user.toMessageNode(), reasoningOnly.toMessageNode()),
        )
        assertEquals(
            ResumePlan.ResumeNextStep(keepNodeEndIndex = 0, trimConversationToKeepEnd = true),
            resolveResumePlan(reasoningConv, reasoningOnly),
        )

        val textWithPartialToolCall = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Text("我先说明一点"),
                UIMessagePart.ToolCall("call_x", "search_web", "{\"q\":"),
            ),
        )
        val mixedConv = Conversation(
            assistantId = Uuid.random(),
            messageNodes = listOf(user.toMessageNode(), textWithPartialToolCall.toMessageNode()),
        )
        val mixedPlan = resolveResumePlan(mixedConv, textWithPartialToolCall)
        assertEquals(
            ResumePlan.ContinueAssistantText(
                targetMessageId = textWithPartialToolCall.id,
                keepNodeEndIndex = 1,
                originalText = "我先说明一点",
                stripTrailingNodes = false,
                stripUnexecutedToolCalls = true,
            ),
            mixedPlan,
        )
        val cleaned = stripUnexecutedToolCallsFromMessage(mixedConv, textWithPartialToolCall.id)
        assertTrue(cleaned.currentMessages.last().getToolCalls().isEmpty())
        assertEquals("我先说明一点", cleaned.currentMessages.last().toContentText())
    }
}
