package me.rerere.rikkahub.service.live

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation

/**
 * Pure helper bridging FLIT's [Assistant] and [Conversation] models to Gemini Live setup
 * instructions and initial recent history turns without coupling to `ChatService` text streaming.
 */
object LiveContextBridge {
    const val DEFAULT_MAX_HISTORY_TURNS: Int = 20
    const val DEFAULT_MAX_HISTORY_CHARS: Int = 12_000
    const val DEFAULT_FALLBACK_TITLE_MAX_LENGTH: Int = 36

    /**
     * Extracts a cleanly trimmed system instruction from [assistant], or `null` if blank.
     */
    fun buildSystemInstruction(assistant: Assistant?): String? {
        return assistant?.systemPrompt?.trim()?.takeIf { it.isNotBlank() }
    }

    /**
     * Builds recent text-only [UIMessage] turns from [conversation] suitable for
     * `GeminiLiveSession.sendHistoryTurns(history, turnComplete = false)`.
     *
     * - Respects [Conversation.truncateIndex] when `>= 0` (adjusting for [Conversation.loadedNodeStartIndex]).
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

        val normalizedTurns = afterTruncate.mapNotNull { message ->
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

    private val WHITESPACE_REGEX = Regex("\\s+")
}
