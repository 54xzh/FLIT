package me.rerere.rikkahub.service.live

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class LiveContextBridgeTest {

    @Test
    fun `buildSystemInstruction trims prompt and returns null for blank or missing assistant`() {
        assertNull(LiveContextBridge.buildSystemInstruction(null))
        assertNull(LiveContextBridge.buildSystemInstruction(Assistant(systemPrompt = "   \n\t  ")))
        assertEquals(
            "You are a concise voice partner.",
            LiveContextBridge.buildSystemInstruction(
                Assistant(systemPrompt = "  You are a concise voice partner. \n")
            ),
        )
    }

    @Test
    fun `buildRecentHistoryTurns respects truncateIndex and filters non-conversational or blank turns`() {
        val conversation = Conversation(
            id = Uuid.random(),
            assistantId = Uuid.random(),
            truncateIndex = 2,
            messageNodes = listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Before truncate 1"))).toMessageNode(),
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("Before truncate 2"))).toMessageNode(),
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Kept user"))).toMessageNode(),
                UIMessage(role = MessageRole.SYSTEM, parts = listOf(UIMessagePart.Text("System noise"))).toMessageNode(),
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("   "))).toMessageNode(),
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(UIMessagePart.Text("Part 1"), UIMessagePart.Text("Part 2")),
                ).toMessageNode(),
            ),
        )

        val turns = LiveContextBridge.buildRecentHistoryTurns(conversation)

        assertEquals(2, turns.size)
        assertEquals(MessageRole.USER, turns[0].role)
        assertEquals("Kept user", (turns[0].parts.first() as UIMessagePart.Text).text)
        assertEquals(MessageRole.ASSISTANT, turns[1].role)
        assertEquals("Part 1\nPart 2", (turns[1].parts.first() as UIMessagePart.Text).text)
    }

    @Test
    fun `buildRecentHistoryTurns returns empty when truncateIndex is at or past end`() {
        val conversation = Conversation(
            id = Uuid.random(),
            assistantId = Uuid.random(),
            truncateIndex = 2,
            messageNodes = listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Hello"))).toMessageNode(),
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("Hi"))).toMessageNode(),
            ),
        )

        assertTrue(LiveContextBridge.buildRecentHistoryTurns(conversation).isEmpty())
    }

    @Test
    fun `buildRecentHistoryTurns adjusts truncateIndex by loadedNodeStartIndex`() {
        val conversation = Conversation(
            id = Uuid.random(),
            assistantId = Uuid.random(),
            loadedNodeStartIndex = 10,
            truncateIndex = 11,
            messageNodes = listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Node 10"))).toMessageNode(),
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("Node 11"))).toMessageNode(),
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Node 12"))).toMessageNode(),
            ),
        )

        val turns = LiveContextBridge.buildRecentHistoryTurns(conversation)

        assertEquals(2, turns.size)
        assertEquals("Node 11", (turns[0].parts.first() as UIMessagePart.Text).text)
        assertEquals("Node 12", (turns[1].parts.first() as UIMessagePart.Text).text)
    }

    @Test
    fun `buildRecentHistoryTurns enforces maxTurns and maxChars keeping newest chronological turns`() {
        val nodes = (1..10).map { i ->
            val role = if (i % 2 == 1) MessageRole.USER else MessageRole.ASSISTANT
            UIMessage(role = role, parts = listOf(UIMessagePart.Text("Message-$i"))).toMessageNode()
        }
        val conversation = Conversation(
            id = Uuid.random(),
            assistantId = Uuid.random(),
            messageNodes = nodes,
        )

        val cappedByTurns = LiveContextBridge.buildRecentHistoryTurns(
            conversation = conversation,
            maxTurns = 3,
            maxChars = 10_000,
        )
        assertEquals(3, cappedByTurns.size)
        assertEquals(
            listOf("Message-8", "Message-9", "Message-10"),
            cappedByTurns.map { (it.parts.first() as UIMessagePart.Text).text },
        )

        // "Message-10" (10 chars) + "Message-9" (9 chars) = 19 chars <= 20; adding "Message-8" (9 chars) exceeds 20
        val cappedByChars = LiveContextBridge.buildRecentHistoryTurns(
            conversation = conversation,
            maxTurns = 20,
            maxChars = 20,
        )
        assertEquals(
            listOf("Message-9", "Message-10"),
            cappedByChars.map { (it.parts.first() as UIMessagePart.Text).text },
        )
    }

    @Test
    fun `buildFallbackTitle collapses whitespace and truncates cleanly`() {
        assertEquals("", LiveContextBridge.buildFallbackTitle("   \n  "))
        assertEquals(
            "Hello world from voice",
            LiveContextBridge.buildFallbackTitle("  Hello\n   world\tfrom voice  "),
        )
        assertEquals(
            "1234567890",
            LiveContextBridge.buildFallbackTitle("1234567890abcdef", maxLength = 10),
        )
    }
}
