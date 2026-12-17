package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ChatLiveTranscriptPolicyTest {
    @Test
    fun `handoff deduplicates by node ID without hiding identical spoken phrases`() {
        val saved = UIMessage.user("Yes").toMessageNode()
        val draft = UIMessage.user("Yes").toMessageNode()
        val original = listOf(saved)
        assertEquals(listOf(saved, draft), appendLiveTranscripts(original, listOf(draft)))
        assertEquals(1, original.size)
        val completed = draft.copy(messages = listOf(UIMessage.user("Yes, please")))
        val history = listOf(saved, completed)
        assertSame(history, appendLiveTranscripts(history, listOf(draft)))
        assertSame(history, appendLiveTranscripts(history, emptyList()))
    }
}
