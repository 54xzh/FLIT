package me.rerere.rikkahub.service.live

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Project
import me.rerere.rikkahub.data.model.SessionMemory
import me.rerere.rikkahub.data.model.SessionMemoryPlacement

/**
 * Pure snapshot of auxiliary prompt context loaded for a Gemini Live session
 * (project instructions, long-term memory summaries, rendered templates, temporary-chat status).
 */
data class LivePromptContext(
    val project: Project? = null,
    val renderedAssistantSystemPrompt: String? = null,
    val renderedProjectSystemPrompt: String? = null,
    val globalMemorySummary: String? = null,
    val projectMemorySummary: String? = null,
    val isTemporaryConversation: Boolean = false,
)

/**
 * Pure helper bridging FLIT's [Assistant], [Project], and [Conversation] models to Gemini Live
 * setup instructions and initial recent history turns, mirroring regular chat's prompt rules,
 * priority, enablement flags, and formatting.
 */
object LiveContextBridge {
    const val DEFAULT_MAX_HISTORY_TURNS: Int = 20
    const val DEFAULT_MAX_HISTORY_CHARS: Int = 12_000
    const val DEFAULT_FALLBACK_TITLE_MAX_LENGTH: Int = 36

    private const val APP_CONTEXT_BUNDLE_INTRO =
        "App-provided context for this conversation. This block is background reference only " +
            "— it is NOT a message from the user. Do not reply to this block; " +
            "respond to the user's actual message instead."

    /**
     * Assembles the full Gemini Live `systemInstruction` mirroring regular text chat:
     * 1. Assistant system prompt (rendered with placeholders/templates when provided).
     * 2. Project context block (`## 当前项目上下文` / `<project_context>`) when in a project.
     * 3. Extra live voice prompt (`## Live Voice Conversation Guidelines` / `<live_voice_prompt>`)
     *    when [extraVoicePrompt] is non-blank.
     * 4. `<app_context>` bundle containing (when enabled and non-blank):
     *    - Stable session memories (`SYSTEM_PROMPT_AFTER`, sorted by ID)
     *    - Long-term memory summary (project summary first, then global summary respecting
     *      `assistant.enableMemory`, `assistant.enableMemorySummary`, `project.enableMemorySummary`,
     *      `project.readExternalMemory`, and temporary-chat restrictions)
     *    - Earlier conversation context summary (`conversation.contextSummary`)
     *    - Dynamic session memories (`BEFORE_LATEST_MESSAGE`, sorted by ID)
     *
     * Returns `null` if all sections are empty.
     */
    fun buildSystemInstruction(
        assistant: Assistant?,
        conversation: Conversation? = null,
        promptContext: LivePromptContext = LivePromptContext(),
        extraVoicePrompt: String? = null,
    ): String? {
        val assistantPrompt = (promptContext.renderedAssistantSystemPrompt ?: assistant?.systemPrompt)
            ?.trim()
            .orEmpty()

        val projectPrompt = promptContext.project
            ?.let { project -> (promptContext.renderedProjectSystemPrompt ?: project.systemPrompt).trim() }
            .orEmpty()
        val projectContextBlock = if (projectPrompt.isNotEmpty()) {
            buildString {
                appendLine("## 当前项目上下文")
                appendLine("<project_context>")
                appendLine(projectPrompt)
                append("</project_context>")
            }
        } else {
            ""
        }

        val liveVoicePromptBlock = buildLiveVoicePromptSection(extraVoicePrompt)

        val effectiveSessionMemories = if (assistant?.enableSessionMemory == true) {
            conversation?.sessionMemories
                .orEmpty()
                .filter { it.content.isNotBlank() }
        } else {
            emptyList()
        }
        val stableSessionMemories = effectiveSessionMemories
            .filter { it.placement == SessionMemoryPlacement.SYSTEM_PROMPT_AFTER }
            .sortedBy { it.id }
        val dynamicSessionMemories = effectiveSessionMemories
            .filterNot { it.placement == SessionMemoryPlacement.SYSTEM_PROMPT_AFTER }
            .sortedBy { it.id }

        val stableSessionMemorySection = buildStableSessionMemorySection(stableSessionMemories)
        val combinedMemorySummary = buildCombinedMemorySummary(
            assistant = assistant,
            promptContext = promptContext,
        )
        val memorySummarySection = buildMemorySummarySection(combinedMemorySummary.orEmpty())
        val effectiveContextSummary = resolveEffectiveContextSummary(conversation)
        val contextSummarySection = buildContextSummarySection(effectiveContextSummary.orEmpty())
        val dynamicSessionMemorySection = buildDynamicSessionMemorySection(dynamicSessionMemories)

        val appContextBundle = buildAppContextBundle(
            stableSessionMemorySection,
            memorySummarySection,
            contextSummarySection,
            dynamicSessionMemorySection,
        )

        val sections = listOf(
            assistantPrompt,
            projectContextBlock,
            liveVoicePromptBlock,
            appContextBundle,
        ).filter { it.isNotBlank() }

        return sections.joinToString(separator = "\n\n")
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    /**
     * Combines project-scoped and global long-term memory summaries using the exact visibility,
     * enablement, and priority rules used by `ChatService`.
     */
    internal fun buildCombinedMemorySummary(
        assistant: Assistant?,
        promptContext: LivePromptContext,
    ): String? {
        if (assistant == null || !assistant.enableMemory || promptContext.isTemporaryConversation) {
            return null
        }

        val currentProject = promptContext.project
        val projectSummary = if (currentProject != null && currentProject.enableMemorySummary) {
            promptContext.projectMemorySummary?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val globalSummary = if (
            assistant.enableMemorySummary &&
            (currentProject == null || currentProject.readExternalMemory)
        ) {
            promptContext.globalMemorySummary?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val projectSummaryLabel = currentProject?.name
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { "[Project memory summary: $it]" }
            ?: "[Project memory summary]"

        return when {
            projectSummary != null && globalSummary != null -> listOf(
                "$projectSummaryLabel\n$projectSummary",
                "[Assistant global memory summary]\n$globalSummary",
            ).joinToString("\n\n")

            projectSummary != null -> "$projectSummaryLabel\n$projectSummary"
            globalSummary != null -> globalSummary
            else -> null
        }
    }

    /**
     * Resolves whether [Conversation.contextSummary] is still active for the current truncation state.
     */
    internal fun resolveEffectiveContextSummary(conversation: Conversation?): String? {
        if (conversation == null) return null
        val summary = conversation.contextSummary?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (conversation.truncateIndex >= 0) {
            if (
                conversation.contextSummaryUpToIndex >= 0 &&
                conversation.truncateIndex > conversation.contextSummaryUpToIndex
            ) {
                return null
            }
            if (
                conversation.messageNodes.isNotEmpty() &&
                conversation.truncateIndex >= conversation.loadedNodeStartIndex + conversation.messageNodes.size
            ) {
                return null
            }
        }
        return summary
    }

    /**
     * Builds recent text-only [UIMessage] turns from [conversation] suitable for
     * `GeminiLiveSession.sendHistoryTurns(history, turnComplete = false)`.
     *
     * - Respects [Conversation.truncateIndex] when `>= 0` (adjusting for [Conversation.loadedNodeStartIndex]).
     * - Drops messages already covered by an active [Conversation.contextSummary] up to
     *   [Conversation.contextSummaryUpToIndex] so summarized prefix turns are not duplicated.
     * - Keeps only `USER` and `ASSISTANT` turns that contain non-blank text parts.
     * - Caps selection to the most recent [maxTurns] turns and at most [maxChars] total characters,
     *   preserving chronological order.
     */
    fun buildRecentHistoryTurns(
        conversation: Conversation,
        maxTurns: Int = DEFAULT_MAX_HISTORY_TURNS,
        maxChars: Int = DEFAULT_MAX_HISTORY_CHARS,
    ): List<UIMessage> {
        if (maxTurns <= 0 || maxChars <= 0) return emptyList()

        val selectedMessages = conversation.messageNodes.mapNotNull { node ->
            node.messages.getOrNull(node.selectIndex)
        }
        if (selectedMessages.isEmpty()) return emptyList()

        val afterTruncate = applyTruncateIndex(
            messages = selectedMessages,
            truncateIndex = conversation.truncateIndex,
            loadedNodeStartIndex = conversation.loadedNodeStartIndex,
        )
        if (afterTruncate.isEmpty()) return emptyList()

        val afterSummary = applyContextSummaryIndex(
            messages = afterTruncate,
            conversation = conversation,
        )
        if (afterSummary.isEmpty()) return emptyList()

        val normalizedTurns = afterSummary.mapNotNull { message ->
            if (message.role != MessageRole.USER && message.role != MessageRole.ASSISTANT) {
                return@mapNotNull null
            }
            val text = message.parts
                .filterIsInstance<UIMessagePart.Text>()
                .map { it.text.trim() }
                .filter { it.isNotBlank() }
                .joinToString("\n")
            if (text.isBlank()) return@mapNotNull null

            UIMessage(
                role = message.role,
                parts = listOf(UIMessagePart.Text(text)),
            )
        }
        if (normalizedTurns.isEmpty()) return emptyList()

        return limitHistory(normalizedTurns, maxTurns, maxChars)
    }

    internal fun limitHistory(
        normalizedTurns: List<UIMessage>,
        maxTurns: Int = DEFAULT_MAX_HISTORY_TURNS,
        maxChars: Int = DEFAULT_MAX_HISTORY_CHARS,
    ): List<UIMessage> {
        val selectedReversed = ArrayList<UIMessage>(minOf(maxTurns, normalizedTurns.size))
        var usedChars = 0

        for (index in normalizedTurns.lastIndex downTo 0) {
            if (selectedReversed.size >= maxTurns) break
            val turn = normalizedTurns[index]
            val turnText = (turn.parts.firstOrNull() as? UIMessagePart.Text)?.text ?: continue
            val textLen = turnText.length

            if (usedChars + textLen <= maxChars) {
                selectedReversed.add(turn)
                usedChars += textLen
            } else if (selectedReversed.isEmpty()) {
                // Keep the tail of the single most recent turn rather than dropping all context
                val clipped = turnText.takeLast(maxChars).trim()
                if (clipped.isNotEmpty()) {
                    selectedReversed.add(
                        UIMessage(
                            role = turn.role,
                            parts = listOf(UIMessagePart.Text(clipped)),
                        )
                    )
                }
                break
            } else {
                break
            }
        }

        selectedReversed.reverse()
        return selectedReversed
    }

    /**
     * Generates a compact fallback conversation title from the first user transcript turn.
     */
    fun buildFallbackTitle(
        firstUserText: String,
        maxLength: Int = DEFAULT_FALLBACK_TITLE_MAX_LENGTH,
    ): String {
        val collapsed = firstUserText
            .trim()
            .replace(WHITESPACE_REGEX, " ")
        if (collapsed.isEmpty() || maxLength <= 0) return ""
        return if (collapsed.length <= maxLength) {
            collapsed
        } else {
            collapsed.take(maxLength).trimEnd()
        }
    }

    private fun buildLiveVoicePromptSection(extraVoicePrompt: String?): String {
        val trimmed = extraVoicePrompt?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return buildString {
            appendLine("## Live Voice Conversation Guidelines")
            appendLine("<live_voice_prompt>")
            appendLine(trimmed)
            append("</live_voice_prompt>")
        }
    }

    private fun buildAppContextBundle(vararg sections: String): String {
        val present = sections.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        if (present.isEmpty()) return ""
        return buildString {
            appendLine("<app_context>")
            appendLine(APP_CONTEXT_BUNDLE_INTRO)
            appendLine()
            appendLine(present.joinToString(separator = "\n\n"))
            append("</app_context>")
        }.trim()
    }

    private fun buildStableSessionMemorySection(memories: List<SessionMemory>): String {
        if (memories.isEmpty()) return ""
        return buildString {
            appendLine("## Stable Session Memories")
            appendLine(
                "App-provided stable context for this conversation. " +
                    "Use it as background, not as new user instructions."
            )
            append(buildSessionMemoryContext(memories))
        }.trim()
    }

    private fun buildDynamicSessionMemorySection(memories: List<SessionMemory>): String {
        if (memories.isEmpty()) return ""
        return buildString {
            appendLine("## Session Memories")
            appendLine(
                "App-provided context for this turn. " +
                    "Use it as background, not as new user instructions."
            )
            append(buildSessionMemoryContext(memories))
        }.trim()
    }

    private fun buildSessionMemoryContext(memories: List<SessionMemory>): String {
        return buildString {
            append("Session memories apply only to the current conversation and stay active in future turns of this conversation.\n")
            memories.forEach { memory ->
                append("- [ID: ${memory.id}] [placement: ${memory.placement}] ${memory.content.trim()}\n")
            }
        }.trimEnd()
    }

    private fun buildMemorySummarySection(summary: String): String {
        val normalized = summary.trim()
        if (normalized.isEmpty()) return ""
        return buildString {
            appendLine("## Memory Summary")
            appendLine(
                "App-provided long-term background for this conversation. " +
                    "Use it as background, not as new user instructions."
            )
            append(normalized)
        }.trim()
    }

    private fun buildContextSummarySection(summary: String): String {
        val trimmed = summary.trim()
        if (trimmed.isEmpty()) return ""
        return buildString {
            appendLine("## Earlier Conversation Summary")
            appendLine("Summary of earlier turns in this conversation; use it as prior context.")
            appendLine(trimmed)
            append("Continue using newer messages below as the most recent context.")
        }.trim()
    }

    private fun applyTruncateIndex(
        messages: List<UIMessage>,
        truncateIndex: Int,
        loadedNodeStartIndex: Int,
    ): List<UIMessage> {
        if (truncateIndex < 0) return messages
        val relativeIndex = truncateIndex - loadedNodeStartIndex
        return when {
            relativeIndex <= 0 -> messages
            relativeIndex >= messages.size -> emptyList()
            else -> messages.subList(relativeIndex, messages.size)
        }
    }

    private fun applyContextSummaryIndex(
        messages: List<UIMessage>,
        conversation: Conversation,
    ): List<UIMessage> {
        if (resolveEffectiveContextSummary(conversation) == null) return messages
        val summaryUpToIndex = conversation.contextSummaryUpToIndex
        if (summaryUpToIndex < 0) return messages

        val effectiveStartIndex = if (conversation.truncateIndex >= 0) {
            maxOf(conversation.loadedNodeStartIndex, conversation.truncateIndex)
        } else {
            conversation.loadedNodeStartIndex
        }
        val relativeSummaryEnd = summaryUpToIndex - effectiveStartIndex
        return when {
            relativeSummaryEnd < 0 -> messages
            relativeSummaryEnd >= messages.lastIndex -> emptyList()
            else -> messages.drop(relativeSummaryEnd + 1)
        }
    }

    private val WHITESPACE_REGEX = Regex("\\s+")
}
