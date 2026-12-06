package me.rerere.rikkahub.ui.components.message

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.WebSearchStatus
import me.rerere.rikkahub.data.model.WorkspaceFileReferenceContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMessageDisplayStateTest {
    @Test
    fun `scopes workspace file cards by assistant message`() {
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("[报告](/workspace/output/report.pdf)")),
        )

        val group = buildChatMessageDisplayState(
            message = message,
            leadingDisplaySegments = emptyList(),
            workspaceFileReferenceContext = WorkspaceFileReferenceContext("workspace-1"),
        ).renderBlocks.filterIsInstance<MessageRenderBlock.WorkspaceFileReferenceGroup>().single()

        assertEquals(message.id.toString(), group.entryScope)
    }

    @Test
    fun `build display state merges prefixed process parts into visible copy text`() {
        val reasoning = UIMessagePart.Reasoning("先思考")
        val toolCall = UIMessagePart.ToolCall(
            toolCallId = "call_1",
            toolName = "search_web",
            arguments = """{"query":"LastChat"}""",
        )
        val toolResult = UIMessagePart.ToolResult(
            toolCallId = "call_1",
            toolName = "search_web",
            content = JsonPrimitive("ok"),
            arguments = JsonPrimitive("""{"query":"LastChat"}"""),
        )
        val message = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("这是最终答案")),
        )

        val state = buildChatMessageDisplayState(
            message = message,
            leadingDisplaySegments = listOf(listOf(reasoning, toolCall, toolResult)),
        )

        assertEquals(4, state.message.parts.size)
        assertEquals(listOf(reasoning, toolCall, toolResult), state.message.parts.take(3))
        assertTrue(state.copyText.contains("先思考"))
        assertTrue(state.copyText.contains("这是最终答案"))
        assertFalse(state.copyText.contains("search_web"))
        assertEquals(listOf("这是最终答案"), state.selectionCopyBlocks)
        assertEquals("这是最终答案", state.selectionCopyText)
    }

    @Test
    fun `build display state follows render order when reasoning arrives after text`() {
        val state = buildChatMessageDisplayState(
            message = UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Text("先回答"),
                    UIMessagePart.ToolCall(
                        toolCallId = "call_1",
                        toolName = "search_web",
                        arguments = """{"query":"新闻"}""",
                    ),
                    UIMessagePart.Reasoning("补上的思考"),
                ),
            ),
            leadingDisplaySegments = emptyList(),
        )

        assertEquals("补上的思考", state.copyBlocks[0])
        assertEquals("先回答", state.copyBlocks[1])
    }

    @Test
    fun `build display state keeps message segment order when previous assistant content is prefixed`() {
        val state = buildChatMessageDisplayState(
            message = UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Reasoning("第二段推理"),
                    UIMessagePart.Text("第二段正文"),
                ),
            ),
            leadingDisplaySegments = listOf(
                listOf(
                    UIMessagePart.Reasoning("第一段推理"),
                    UIMessagePart.Text("第一段正文"),
                    UIMessagePart.ToolCall(
                        toolCallId = "call_1",
                        toolName = "search_web",
                        arguments = """{"query":"LastChat"}""",
                    ),
                )
            ),
        )

        assertTrue(state.copyText.contains("第一段推理\n\n第一段正文\n\n第二段推理\n\n第二段正文"))
        assertEquals("第一段正文\n\n第二段正文", state.selectionCopyText)
        val textBlocks = state.renderBlocks.filterIsInstance<MessageRenderBlock.TextBlock>()
        assertEquals("第一段正文", textBlocks[0].part.text)
        assertEquals("第二段正文", textBlocks[1].part.text)
    }

    @Test
    fun `build display state merges leading and trailing process segments into one process group`() {
        val reasoning = UIMessagePart.Reasoning("第一步思考")
        val call1 = UIMessagePart.ToolCall("call_1", "search_web", """{"query":"a"}""")
        val result1 = UIMessagePart.ToolResult("call_1", "search_web", JsonPrimitive("ok"), JsonPrimitive("{}"))
        val call2 = UIMessagePart.ToolCall("call_2", "workspace_read_file", "{}")
        val result2 = UIMessagePart.ToolResult("call_2", "workspace_read_file", JsonPrimitive("interrupted"), JsonPrimitive("{}"))

        val state = buildChatMessageDisplayState(
            message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(call2)),
            leadingDisplaySegments = listOf(listOf(reasoning, call1), listOf(result1)),
            trailingDisplaySegments = listOf(listOf(result2)),
        )

        assertEquals(1, state.renderBlocks.size)
        val group = state.renderBlocks.single() as MessageRenderBlock.ProcessGroup
        assertEquals(listOf(reasoning, call1, result1, call2, result2), group.parts)
    }

    @Test
    fun `hasVisibleMessageContent treats tool and process-only assistant messages as visible`() {
        val toolCallOnly = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.ToolCall("call_1", "search_web", "{}")),
        )
        val toolCallState = buildChatMessageDisplayState(toolCallOnly, emptyList())
        assertTrue(hasVisibleMessageContent(toolCallState.message.parts, toolCallState.renderBlocks))
        assertFalse(
            hasVisibleMessageContent(
                toolCallState.message.parts,
                toolCallState.renderBlocks,
                hiddenToolCallIds = setOf("call_1"),
            )
        )

        val webSearchOnly = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.WebSearch(callId = "ws_1", status = WebSearchStatus.Failed)),
        )
        val webSearchState = buildChatMessageDisplayState(webSearchOnly, emptyList())
        assertTrue(hasVisibleMessageContent(webSearchState.message.parts, webSearchState.renderBlocks))

        val emptyAssistant = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text("")),
        )
        val emptyState = buildChatMessageDisplayState(emptyAssistant, emptyList())
        assertFalse(hasVisibleMessageContent(emptyState.message.parts, emptyState.renderBlocks))
    }

    @Test
    fun `extractToolResultStatusSubtitle recognizes interrupted and error payloads safely`() {
        val interrupted = buildJsonObject {
            put("status", "interrupted")
            put("reason", "user_cancelled")
        }
        assertEquals(ToolResultStatusSubtitle.Interrupted, extractToolResultStatusSubtitle(interrupted))

        val failed = buildJsonObject {
            put("error", "Tool call arguments are not valid JSON\nstack trace")
        }
        assertEquals(
            ToolResultStatusSubtitle.Error("Tool call arguments are not valid JSON"),
            extractToolResultStatusSubtitle(failed),
        )

        assertNull(extractToolResultStatusSubtitle(JsonPrimitive("plain")))
        assertNull(extractToolResultStatusSubtitle(buildJsonObject { put("ok", true) }))
    }
}
