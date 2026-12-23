package me.rerere.rikkahub.data.repository

import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationRawJsonSpliceTest {

    private fun sampleNode(index: Int, role: MessageRole, text: String): MessageNode {
        return MessageNode(
            messages = listOf(
                UIMessage(
                    role = role,
                    parts = listOf(
                        UIMessagePart.Reasoning("hidden reasoning #$index"),
                        UIMessagePart.Text(text),
                    ),
                )
            ),
            selectIndex = 0,
        )
    }

    @Test
    fun `parseJsonArrayElementRanges handles empty array and single element`() {
        val emptyRanges = ConversationRepository.parseJsonArrayElementRanges("[]")
        assertNotNull(emptyRanges)
        assertEquals(0, emptyRanges!!.size)

        val whitespaceEmpty = ConversationRepository.parseJsonArrayElementRanges("  [ \n\t ]  ")
        assertNotNull(whitespaceEmpty)
        assertEquals(0, whitespaceEmpty!!.size)

        val single = """[{"a":1}]"""
        val singleRanges = ConversationRepository.parseJsonArrayElementRanges(single)
        assertNotNull(singleRanges)
        assertEquals(1, singleRanges!!.size)
        assertEquals("""{"a":1}""", single.substring(singleRanges[0].first, singleRanges[0].last + 1))
    }

    @Test
    fun `parseJsonArrayElementRanges handles escaped quotes backslashes newlines and nested brackets`() {
        val raw = """
            [
              {"text": "quote \"inside\" and \\\\ backslash\nwith [brackets] and {braces}", "nested": {"arr": [1, 2, {"k": "v"}]}},
              {"text": "emoji 🚀 中文, comma inside string, ] }"}
            ]
        """.trimIndent()
        val ranges = ConversationRepository.parseJsonArrayElementRanges(raw)
        assertNotNull(ranges)
        assertEquals(2, ranges!!.size)
        assertEquals(
            """{"text": "quote \"inside\" and \\\\ backslash\nwith [brackets] and {braces}", "nested": {"arr": [1, 2, {"k": "v"}]}}""",
            raw.substring(ranges[0].first, ranges[0].last + 1),
        )
        assertEquals(
            """{"text": "emoji 🚀 中文, comma inside string, ] }"}""",
            raw.substring(ranges[1].first, ranges[1].last + 1),
        )
    }

    @Test
    fun `parseJsonArrayElementRanges returns null on malformed json`() {
        assertNull(ConversationRepository.parseJsonArrayElementRanges(""))
        assertNull(ConversationRepository.parseJsonArrayElementRanges("{}"))
        assertNull(ConversationRepository.parseJsonArrayElementRanges("""[{"a": 1"""))
        assertNull(ConversationRepository.parseJsonArrayElementRanges("""[{"a": "unterminated}]"""))
        assertNull(ConversationRepository.parseJsonArrayElementRanges("""[{"a": 1}}]"""))
        assertNull(ConversationRepository.parseJsonArrayElementRanges("""[{"a": [1, 2}]"""))
    }

    @Test
    fun `spliceRawNodesJson preserves prefix verbatim and merges edited tail window`() {
        val original = listOf(
            sampleNode(0, MessageRole.USER, "hello \"world\"\nline2 [1,2] {a:b}"),
            sampleNode(1, MessageRole.ASSISTANT, "reply \\ path\\to\\file 🚀"),
            sampleNode(2, MessageRole.USER, "old tail question"),
            sampleNode(3, MessageRole.ASSISTANT, "old tail answer"),
        )
        val existingJson = JsonInstant.encodeToString(original)
        val newWindow = listOf(
            sampleNode(2, MessageRole.USER, "edited tail question"),
            sampleNode(3, MessageRole.ASSISTANT, "edited tail answer"),
            sampleNode(4, MessageRole.USER, "newly appended question"),
        )
        val windowJson = JsonInstant.encodeToString(newWindow)

        val result = ConversationRepository.spliceRawNodesJson(
            existingNodesJson = existingJson,
            loadedNodeStartIndex = 2,
            windowNodesJson = windowJson,
            windowNodeCount = newWindow.size,
        )
        assertNotNull(result)
        assertEquals(2, result!!.prefixEndExclusive)
        assertEquals(5, result.totalNodeCount)

        val decoded = JsonInstant.decodeFromString<List<MessageNode>>(result.mergedNodesJson)
        assertEquals(original.subList(0, 2) + newWindow, decoded)
    }

    @Test
    fun `spliceRawNodesJson handles empty window empty prefix and out of bounds startIndex`() {
        val original = listOf(
            sampleNode(0, MessageRole.USER, "first"),
            sampleNode(1, MessageRole.ASSISTANT, "second"),
        )
        val existingJson = JsonInstant.encodeToString(original)

        // Empty window with non-empty prefix
        val emptyWindowResult = ConversationRepository.spliceRawNodesJson(
            existingNodesJson = existingJson,
            loadedNodeStartIndex = 1,
            windowNodesJson = "[]",
            windowNodeCount = 0,
        )
        assertNotNull(emptyWindowResult)
        assertEquals(
            listOf(original[0]),
            JsonInstant.decodeFromString<List<MessageNode>>(emptyWindowResult!!.mergedNodesJson),
        )

        // Empty existing array with non-empty window
        val newWindow = listOf(sampleNode(0, MessageRole.USER, "fresh"))
        val emptyPrefixResult = ConversationRepository.spliceRawNodesJson(
            existingNodesJson = "[]",
            loadedNodeStartIndex = 5,
            windowNodesJson = JsonInstant.encodeToString(newWindow),
            windowNodeCount = newWindow.size,
        )
        assertNotNull(emptyPrefixResult)
        assertEquals(0, emptyPrefixResult!!.prefixEndExclusive)
        assertEquals(
            newWindow,
            JsonInstant.decodeFromString<List<MessageNode>>(emptyPrefixResult.mergedNodesJson),
        )

        // Malformed existing JSON returns null to trigger fallback
        assertNull(
            ConversationRepository.spliceRawNodesJson(
                existingNodesJson = """[{"broken":""",
                loadedNodeStartIndex = 1,
                windowNodesJson = "[]",
                windowNodeCount = 0,
            )
        )
    }

    @Test
    fun `extractVisibleSearchTextFromRawNodesJson matches buildConversationVisibleSearchText exactly`() {
        val nodes = listOf(
            MessageNode(
                messages = listOf(
                    UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("unselected branch"))),
                    UIMessage(
                        role = MessageRole.USER,
                        parts = listOf(
                            UIMessagePart.Text("part one"),
                            UIMessagePart.Text("part two"),
                        ),
                    ),
                ),
                selectIndex = 1,
            ),
            MessageNode(
                messages = listOf(
                    UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = listOf(
                            UIMessagePart.Reasoning("hidden thought"),
                            UIMessagePart.ToolCall("c1", "search", "{}"),
                            UIMessagePart.ToolResult("c1", "search", JsonPrimitive("res"), JsonPrimitive("{}")),
                            UIMessagePart.Text("  visible answer  "),
                        ),
                    )
                ),
                selectIndex = 0,
            ),
            MessageNode(
                messages = listOf(
                    UIMessage(role = MessageRole.SYSTEM, parts = listOf(UIMessagePart.Text("   "))),
                ),
                selectIndex = 0,
            ),
            MessageNode(
                messages = listOf(
                    UIMessage(role = MessageRole.TOOL, parts = listOf(UIMessagePart.Text("tool visible"))),
                ),
                selectIndex = 0,
            ),
        )
        val rawJson = JsonInstant.encodeToString(nodes)
        val ranges = ConversationRepository.parseJsonArrayElementRanges(rawJson)!!

        val expected = buildConversationVisibleSearchText(nodes)
        val actual = ConversationRepository.extractVisibleSearchTextFromRawNodesJson(rawJson, ranges)
        assertEquals(expected, actual)
    }
}
