package me.rerere.rikkahub.web

import java.io.File
import java.time.Instant
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class WebApiLightProjectionRegressionTest {

    @Test
    fun `buildWebBootstrap produces identical output for light and full conversations`() {
        val assistantId = Uuid.random()
        val settings = Settings(assistantId = assistantId)
        val pinnedId = Uuid.random()
        val blankTitleId = Uuid.random()
        val recentId = Uuid.random()

        val sampleNodes = listOf(
            MessageNode.of(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("hi")))),
            MessageNode.of(UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("hello")))),
        )

        val fullConversations = listOf(
            Conversation(
                id = blankTitleId,
                assistantId = assistantId,
                title = "   ",
                messageNodes = sampleNodes,
                createAt = Instant.ofEpochMilli(1000L),
                updateAt = Instant.ofEpochMilli(2000L),
                isPinned = false,
            ),
            Conversation(
                id = pinnedId,
                assistantId = assistantId,
                title = "Pinned Chat",
                messageNodes = sampleNodes,
                createAt = Instant.ofEpochMilli(500L),
                updateAt = Instant.ofEpochMilli(600L),
                isPinned = true,
            ),
            Conversation(
                id = recentId,
                assistantId = assistantId,
                title = "Recent Chat",
                messageNodes = sampleNodes,
                createAt = Instant.ofEpochMilli(1500L),
                updateAt = Instant.ofEpochMilli(3000L),
                isPinned = false,
            ),
        )
        val lightConversations = fullConversations.map { it.copy(messageNodes = emptyList()) }
        val generationJobs = mapOf<Uuid, Any>(recentId to Any())

        val fullBootstrap = buildWebBootstrap(
            settings = settings,
            assistants = emptyList(),
            conversations = fullConversations,
            generationJobs = generationJobs,
        )
        val lightBootstrap = buildWebBootstrap(
            settings = settings,
            assistants = emptyList(),
            conversations = lightConversations,
            generationJobs = generationJobs,
        )

        assertEquals(fullBootstrap, lightBootstrap)
        assertEquals(
            listOf(pinnedId.toString(), recentId.toString(), blankTitleId.toString()),
            lightBootstrap.conversations.map { it.id },
        )
        assertEquals("New chat", lightBootstrap.conversations.last().title)
        assertTrue(lightBootstrap.conversations[1].isGenerating)
        assertFalse(lightBootstrap.conversations[0].isGenerating)
    }

    @Test
    fun `web metadata and stream routes use lightweight repository queries instead of getConversationsOfAssistant`() {
        val webApiFile = listOf(
            File("src/main/java/me/rerere/rikkahub/web/WebApi.kt"),
            File("app/src/main/java/me/rerere/rikkahub/web/WebApi.kt"),
        ).first { it.exists() }
        val source = webApiFile.readText()

        val bootstrapBlock = source.substringAfter("get(\"/bootstrap\")").substringBefore("get(\"/ai-icon\")")
        assertTrue(bootstrapBlock.contains("getLightConversationsOfAssistant"))
        assertFalse(bootstrapBlock.contains("getConversationsOfAssistant("))

        val conversationsRoute = source.substringAfter("route(\"/conversations\")")
        val listBlock = conversationsRoute.substringAfter("\n        get {").substringBefore("get(\"/paged\")")
        assertTrue(listBlock.contains("getLightConversationsOfAssistant"))
        assertFalse(listBlock.contains("getConversationsOfAssistant("))

        val pagedBlock = conversationsRoute.substringAfter("get(\"/paged\")").substringBefore("get(\"/search\")")
        assertTrue(pagedBlock.contains("getLightConversationsOfAssistantPaged"))
        assertFalse(pagedBlock.contains("getConversationsOfAssistant("))

        // /search genuinely requires message content and must remain untouched
        val searchBlock = conversationsRoute.substringAfter("get(\"/search\")").substringBefore("get(\"/stream\")")
        assertTrue(searchBlock.contains("getConversationsOfAssistant("))

        val streamBlock = conversationsRoute.substringAfter("get(\"/stream\")").substringBefore("get(\"/{id}\")")
        assertTrue(streamBlock.contains("getConversationStreamProjectionsOfAssistant"))
        assertFalse(streamBlock.contains("getConversationsOfAssistant("))
    }
}
