package me.rerere.rikkahub.service.live

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_LIVE_VOICE_PROMPT
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Project
import me.rerere.rikkahub.data.model.SessionMemory
import me.rerere.rikkahub.data.model.SessionMemoryPlacement
import me.rerere.rikkahub.data.model.toMessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    @Test
    fun `buildSystemInstruction injects project prompt in exact normal chat format and handles blank assistant prompt`() {
        val assistantId = Uuid.random()
        val project = Project(
            assistantId = assistantId,
            name = "FLIT Voice",
            systemPrompt = "Always answer with short spoken sentences.",
        )

        val withAssistant = LiveContextBridge.buildSystemInstruction(
            assistant = Assistant(id = assistantId, systemPrompt = "You are FLIT."),
            promptContext = LivePromptContext(project = project),
        )
        assertNotNull(withAssistant)
        assertTrue(withAssistant!!.startsWith("You are FLIT."))
        assertTrue(
            withAssistant.contains(
                "## 当前项目上下文\n<project_context>\nAlways answer with short spoken sentences.\n</project_context>"
            )
        )
        assertTrue(withAssistant.indexOf("You are FLIT.") < withAssistant.indexOf("## 当前项目上下文"))

        // Works cleanly even when assistant prompt is blank and rendered project prompt overrides raw text
        val projectOnly = LiveContextBridge.buildSystemInstruction(
            assistant = Assistant(id = assistantId, systemPrompt = "   "),
            promptContext = LivePromptContext(
                project = project,
                renderedProjectSystemPrompt = "Rendered project instructions",
            ),
        )
        assertEquals(
            "## 当前项目上下文\n<project_context>\nRendered project instructions\n</project_context>",
            projectOnly,
        )
    }

    @Test
    fun `buildSystemInstruction respects memory summary enablement project isolation and priority`() {
        val assistantId = Uuid.random()
        val enabledAssistant = Assistant(
            id = assistantId,
            systemPrompt = "Base prompt",
            enableMemory = true,
            enableMemorySummary = true,
        )
        val projectReadingExternal = Project(
            assistantId = assistantId,
            name = "Apollo",
            enableMemorySummary = true,
            readExternalMemory = true,
        )

        // Both project and global memory summaries -> project summary comes first with label
        val combined = LiveContextBridge.buildSystemInstruction(
            assistant = enabledAssistant,
            promptContext = LivePromptContext(
                project = projectReadingExternal,
                projectMemorySummary = "Project milestone: launch in Q4.",
                globalMemorySummary = "User prefers direct answers.",
            ),
        )
        assertNotNull(combined)
        assertTrue(combined!!.contains("## Memory Summary"))
        assertTrue(combined.contains("[Project memory summary: Apollo]\nProject milestone: launch in Q4."))
        assertTrue(combined.contains("[Assistant global memory summary]\nUser prefers direct answers."))
        assertTrue(
            combined.indexOf("[Project memory summary: Apollo]") <
                combined.indexOf("[Assistant global memory summary]")
        )

        // Project blocking external memory must NOT leak global memory summary
        val isolatedProject = projectReadingExternal.copy(readExternalMemory = false)
        val isolated = LiveContextBridge.buildSystemInstruction(
            assistant = enabledAssistant,
            promptContext = LivePromptContext(
                project = isolatedProject,
                projectMemorySummary = "Secret project note.",
                globalMemorySummary = "Global note should be blocked.",
            ),
        )
        assertNotNull(isolated)
        assertTrue(isolated!!.contains("[Project memory summary: Apollo]\nSecret project note."))
        assertFalse(isolated.contains("Global note should be blocked."))

        // Disabled assistant.enableMemorySummary suppresses global summary
        val summaryDisabled = LiveContextBridge.buildSystemInstruction(
            assistant = enabledAssistant.copy(enableMemorySummary = false),
            promptContext = LivePromptContext(globalMemorySummary = "Should not appear"),
        )
        assertEquals("Base prompt", summaryDisabled)

        // Disabled assistant.enableMemory suppresses both global and project summaries
        val memoryMasterOff = LiveContextBridge.buildSystemInstruction(
            assistant = enabledAssistant.copy(enableMemory = false),
            promptContext = LivePromptContext(
                project = projectReadingExternal,
                projectMemorySummary = "Blocked project summary",
                globalMemorySummary = "Blocked global summary",
            ),
        )
        assertEquals("Base prompt", memoryMasterOff)

        // Temporary conversation suppresses all memory summaries
        val temporaryChat = LiveContextBridge.buildSystemInstruction(
            assistant = enabledAssistant,
            promptContext = LivePromptContext(
                project = projectReadingExternal,
                projectMemorySummary = "Blocked temp project summary",
                globalMemorySummary = "Blocked temp global summary",
                isTemporaryConversation = true,
            ),
        )
        assertEquals("Base prompt", temporaryChat)

        // Blank project name falls back to unlabeled header
        val unnamedProject = LiveContextBridge.buildSystemInstruction(
            assistant = enabledAssistant,
            promptContext = LivePromptContext(
                project = projectReadingExternal.copy(name = "  ", readExternalMemory = false),
                projectMemorySummary = "Unnamed project summary",
            ),
        )
        assertTrue(unnamedProject!!.contains("[Project memory summary]\nUnnamed project summary"))
    }

    @Test
    fun `buildSystemInstruction formats session memories by placement and respects enableSessionMemory flag`() {
        val assistantId = Uuid.random()
        val conversation = Conversation(
            id = Uuid.random(),
            assistantId = assistantId,
            messageNodes = emptyList(),
            sessionMemories = listOf(
                SessionMemory(id = 3, content = "Dynamic note B", placement = SessionMemoryPlacement.BEFORE_LATEST_MESSAGE),
                SessionMemory(id = 2, content = "Stable note B", placement = SessionMemoryPlacement.SYSTEM_PROMPT_AFTER),
                SessionMemory(id = 1, content = "Stable note A", placement = SessionMemoryPlacement.SYSTEM_PROMPT_AFTER),
                SessionMemory(id = 4, content = "   ", placement = SessionMemoryPlacement.BEFORE_LATEST_MESSAGE),
            ),
        )

        val enabled = LiveContextBridge.buildSystemInstruction(
            assistant = Assistant(id = assistantId, systemPrompt = "System", enableSessionMemory = true),
            conversation = conversation,
        )
        assertNotNull(enabled)
        assertTrue(enabled!!.contains("## Stable Session Memories"))
        assertTrue(enabled.contains("- [ID: 1] [placement: SYSTEM_PROMPT_AFTER] Stable note A"))
        assertTrue(enabled.contains("- [ID: 2] [placement: SYSTEM_PROMPT_AFTER] Stable note B"))
        assertTrue(enabled.indexOf("ID: 1") < enabled.indexOf("ID: 2"))
        assertTrue(enabled.contains("## Session Memories"))
        assertTrue(enabled.contains("- [ID: 3] [placement: BEFORE_LATEST_MESSAGE] Dynamic note B"))
        assertFalse(enabled.contains("ID: 4"))

        val disabled = LiveContextBridge.buildSystemInstruction(
            assistant = Assistant(id = assistantId, systemPrompt = "System", enableSessionMemory = false),
            conversation = conversation,
        )
        assertEquals("System", disabled)
    }

    @Test
    fun `buildSystemInstruction and buildRecentHistoryTurns coordinate contextSummary and truncation cleanly`() {
        val assistantId = Uuid.random()
        val nodes = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Turn 0"))).toMessageNode(),
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("Turn 1"))).toMessageNode(),
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Turn 2"))).toMessageNode(),
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("Turn 3"))).toMessageNode(),
        )
        val summarizedConversation = Conversation(
            id = Uuid.random(),
            assistantId = assistantId,
            messageNodes = nodes,
            contextSummary = "User and assistant discussed project setup.",
            contextSummaryUpToIndex = 1,
        )

        val instruction = LiveContextBridge.buildSystemInstruction(
            assistant = Assistant(id = assistantId, systemPrompt = "System"),
            conversation = summarizedConversation,
        )
        assertNotNull(instruction)
        assertTrue(instruction!!.contains("## Earlier Conversation Summary"))
        assertTrue(instruction.contains("User and assistant discussed project setup."))

        // Recent history drops turns 0..1 already covered by contextSummary
        val recentTurns = LiveContextBridge.buildRecentHistoryTurns(summarizedConversation)
        assertEquals(
            listOf("Turn 2", "Turn 3"),
            recentTurns.map { (it.parts.first() as UIMessagePart.Text).text },
        )

        // When truncateIndex moves past contextSummaryUpToIndex, summary is ignored
        val truncatedPastSummary = summarizedConversation.copy(truncateIndex = 2)
        assertEquals(
            "System",
            LiveContextBridge.buildSystemInstruction(
                assistant = Assistant(id = assistantId, systemPrompt = "System"),
                conversation = truncatedPastSummary,
            ),
        )
    }

    @Test
    fun `buildSystemInstruction preserves full section ordering and prefers rendered prompt`() {
        val assistantId = Uuid.random()
        val assistant = Assistant(
            id = assistantId,
            systemPrompt = "Raw {{char}} prompt",
            enableMemory = true,
            enableMemorySummary = true,
            enableSessionMemory = true,
        )
        val project = Project(
            assistantId = assistantId,
            name = "Voice Lab",
            systemPrompt = "Keep answers crisp.",
        )
        val conversation = Conversation(
            id = Uuid.random(),
            assistantId = assistantId,
            projectId = project.id,
            messageNodes = emptyList(),
            contextSummary = "Earlier summary text.",
            sessionMemories = listOf(
                SessionMemory(id = 1, content = "Stable rule", placement = SessionMemoryPlacement.SYSTEM_PROMPT_AFTER),
                SessionMemory(id = 2, content = "Dynamic note", placement = SessionMemoryPlacement.BEFORE_LATEST_MESSAGE),
            ),
        )

        val assembled = LiveContextBridge.buildSystemInstruction(
            assistant = assistant,
            conversation = conversation,
            promptContext = LivePromptContext(
                project = project,
                renderedAssistantSystemPrompt = "Rendered FLIT prompt",
                globalMemorySummary = "Long-term user profile.",
            ),
        )
        assertNotNull(assembled)
        val text = assembled!!
        assertFalse(text.contains("Raw {{char}} prompt"))
        val idxAssistant = text.indexOf("Rendered FLIT prompt")
        val idxProject = text.indexOf("## 当前项目上下文")
        val idxAppContext = text.indexOf("<app_context>")
        val idxStableSession = text.indexOf("## Stable Session Memories")
        val idxMemorySummary = text.indexOf("## Memory Summary")
        val idxContextSummary = text.indexOf("## Earlier Conversation Summary")
        val idxDynamicSession = text.indexOf("## Session Memories")

        assertTrue(idxAssistant >= 0)
        assertTrue(idxAssistant < idxProject)
        assertTrue(idxProject < idxAppContext)
        assertTrue(idxAppContext < idxStableSession)
        assertTrue(idxStableSession < idxMemorySummary)
        assertTrue(idxMemorySummary < idxContextSummary)
        assertTrue(idxContextSummary < idxDynamicSession)
    }

    @Test
    fun `buildSystemInstruction injects default and custom extraVoicePrompt and omits blank values`() {
        val assistantId = Uuid.random()
        val assistant = Assistant(id = assistantId, systemPrompt = "You are FLIT.")
        val project = Project(
            assistantId = assistantId,
            name = "Voice Lab",
            systemPrompt = "Focus on clarity.",
        )

        // Default live voice prompt is injected as a dedicated section between project context and app_context
        val withDefault = LiveContextBridge.buildSystemInstruction(
            assistant = assistant,
            conversation = Conversation(
                id = Uuid.random(),
                assistantId = assistantId,
                projectId = project.id,
                messageNodes = emptyList(),
                contextSummary = "Earlier summary.",
            ),
            promptContext = LivePromptContext(project = project),
            extraVoicePrompt = DEFAULT_LIVE_VOICE_PROMPT,
        )
        assertNotNull(withDefault)
        val defaultText = requireNotNull(withDefault)
        assertTrue(defaultText.contains("## Live Voice Conversation Guidelines"))
        assertTrue(defaultText.contains("<live_voice_prompt>\n$DEFAULT_LIVE_VOICE_PROMPT\n</live_voice_prompt>"))
        assertTrue(defaultText.indexOf("## 当前项目上下文") < defaultText.indexOf("## Live Voice Conversation Guidelines"))
        assertTrue(defaultText.indexOf("## Live Voice Conversation Guidelines") < defaultText.indexOf("<app_context>"))

        // Custom prompt is trimmed and works even when assistant prompt is empty
        val customOnly = LiveContextBridge.buildSystemInstruction(
            assistant = Assistant(id = assistantId, systemPrompt = "   "),
            extraVoicePrompt = "  Speak slowly and warmly. \n",
        )
        assertEquals(
            "## Live Voice Conversation Guidelines\n<live_voice_prompt>\nSpeak slowly and warmly.\n</live_voice_prompt>",
            customOnly,
        )

        // Blank or whitespace-only extraVoicePrompt is cleanly omitted with no dangling header
        val blankWithAssistant = LiveContextBridge.buildSystemInstruction(
            assistant = assistant,
            extraVoicePrompt = "   \n\t  ",
        )
        assertEquals("You are FLIT.", blankWithAssistant)
        assertFalse(requireNotNull(blankWithAssistant).contains("## Live Voice Conversation Guidelines"))
        assertFalse(blankWithAssistant.contains("<live_voice_prompt>"))

        // Empty extraVoicePrompt with empty assistant returns null
        assertNull(
            LiveContextBridge.buildSystemInstruction(
                assistant = Assistant(id = assistantId, systemPrompt = ""),
                extraVoicePrompt = "",
            )
        )
        assertNull(
            LiveContextBridge.buildSystemInstruction(
                assistant = null,
                extraVoicePrompt = "   ",
            )
        )
    }
}
