package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.InterruptedGenerationReason
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.isStandaloneInterruptedAppContextMarker
import me.rerere.rikkahub.data.model.Conversation
import kotlin.uuid.Uuid

data class ConversationGenerationError(
    val conversationId: Uuid,
    val message: String,
    val reason: InterruptedGenerationReason = InterruptedGenerationReason.GenerationFailed,
    val timestampMs: Long = System.currentTimeMillis(),
)

data class ScopedChatError(
    val conversationId: Uuid,
    val error: Throwable,
)

private const val DEFAULT_ERROR_SUMMARY_MAX_CHARS = 240
private val STACK_TRACE_LINE_REGEX = Regex("^\\s*(at\\s+[\\w.$]+\\(|Suppressed:|\\.\\.\\.\\s+\\d+\\s+more).*")

/**
 * Formats a raw error message or exception detail into a concise, plain-language summary
 * suitable for inline display, stripping raw stack trace lines and truncating overly long text.
 */
fun formatGenerationErrorSummary(
    rawMessage: String?,
    fallback: String = "Generation failed",
    maxChars: Int = DEFAULT_ERROR_SUMMARY_MAX_CHARS,
): String {
    val cleanedLines = rawMessage
        ?.replace("\r\n", "\n")
        ?.replace('\r', '\n')
        ?.lineSequence()
        ?.map { it.trim() }
        ?.filter { it.isNotBlank() && !STACK_TRACE_LINE_REGEX.matches(it) }
        ?.take(3)
        ?.toList()
        .orEmpty()

    val normalized = cleanedLines
        .joinToString(" ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .ifBlank { fallback.trim().ifBlank { "Generation failed" } }

    if (maxChars <= 1 || normalized.length <= maxChars) {
        return normalized
    }
    return normalized.take(maxChars - 1).trimEnd() + "…"
}

fun Throwable.toGenerationErrorSummary(
    fallback: String = javaClass.simpleName.ifBlank { "Generation failed" },
    maxChars: Int = DEFAULT_ERROR_SUMMARY_MAX_CHARS,
): String {
    return formatGenerationErrorSummary(
        rawMessage = message,
        fallback = fallback,
        maxChars = maxChars,
    )
}

fun Conversation.toActiveGenerationErrorOrNull(): ConversationGenerationError? {
    if (interruptionReason != InterruptedGenerationReason.GenerationFailed) {
        return null
    }
    val detail = interruptionDetail
        ?.takeIf { it.isNotBlank() }
        ?.let { formatGenerationErrorSummary(it) }
        ?: ""
    return ConversationGenerationError(
        conversationId = id,
        message = detail,
        reason = InterruptedGenerationReason.GenerationFailed,
        timestampMs = updateAt.toEpochMilli(),
    )
}

/**
 * Resolves the target message for a one-tap Retry on a failed turn:
 * - If a trailing visible assistant message exists (e.g. partial output or tool-call failure),
 *   returns that assistant message so `regenerateAtMessage` replaces it.
 * - Otherwise, if no assistant message was produced before the failure, returns the trailing
 *   visible user message so `regenerateAtMessage` re-runs generation for that prompt.
 */
fun resolveRetryTargetMessage(conversation: Conversation): UIMessage? {
    val nodes = conversation.messageNodes
    if (nodes.isEmpty()) return null

    var index = nodes.lastIndex
    while (index >= 0) {
        val message = nodes[index].currentMessage
        if (message.isStandaloneInterruptedAppContextMarker() || message.role == MessageRole.TOOL) {
            index--
            continue
        }
        return when (message.role) {
            MessageRole.ASSISTANT, MessageRole.USER -> message
            else -> null
        }
    }
    return null
}

/**
 * Resolves the trailing visible assistant message that can be resumed via `continueAtMessage`,
 * or null if the failed turn has no trailing assistant message or cannot be continued.
 */
fun resolveContinueTargetMessage(conversation: Conversation): UIMessage? {
    val target = resolveRetryTargetMessage(conversation) ?: return null
    if (target.role != MessageRole.ASSISTANT) return null
    return target.takeIf { resolveResumePlan(conversation, it) != null }
}
