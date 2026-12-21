package me.rerere.rikkahub.service

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isStandaloneInterruptedAppContextMarker
import me.rerere.ai.ui.stripInterruptedAppContextForDisplay
import me.rerere.common.http.jsonPrimitiveOrNull
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.TransformerContext
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import kotlin.uuid.Uuid

internal const val CONTINUE_TAIL_CHARS_DEFAULT = 320
internal const val CONTINUE_MIN_OVERLAP_DEFAULT = 20
internal const val CONTINUE_MAX_OVERLAP_DEFAULT = 320

internal data class HiddenContinueRequestConfig(
    val prompt: String,
)

internal data class ContinuationDedupeConfig(
    val targetMessageId: Uuid,
    val originalText: String,
    val minOverlap: Int = CONTINUE_MIN_OVERLAP_DEFAULT,
    val maxOverlap: Int = CONTINUE_MAX_OVERLAP_DEFAULT,
)

internal sealed interface ResumePlan {
    /**
     * 基于已有助手正文无缝续写（使用隐藏 continue 提示词 + 拼接去重）。
     */
    data class ContinueAssistantText(
        val targetMessageId: Uuid,
        val keepNodeEndIndex: Int,
        val originalText: String,
        val stripTrailingNodes: Boolean,
        val stripUnexecutedToolCalls: Boolean = false,
    ) : ResumePlan

    /**
     * 断点续跑下一轮（保留前序已完成工具结果，或回滚本步未完成的空/残缺步骤）。
     * 直接基于有效历史节点继续生成，无需附加隐藏 continue 提示词。
     */
    data class ResumeNextStep(
        val keepNodeEndIndex: Int,
        val trimConversationToKeepEnd: Boolean,
    ) : ResumePlan
}

internal fun UIMessagePart.ToolResult.isInterruptedPlaceholderResult(): Boolean {
    val obj = content as? JsonObject ?: return false
    return obj["status"]?.jsonPrimitiveOrNull?.contentOrNull.equals("interrupted", ignoreCase = true)
}

private fun UIMessage.hasVisibleAnswerParts(): Boolean {
    return parts.any { part ->
        when (part) {
            is UIMessagePart.Text -> part.text.stripInterruptedAppContextForDisplay().isNotBlank()
            is UIMessagePart.Image -> part.url.isNotBlank()
            is UIMessagePart.Video -> part.url.isNotBlank()
            is UIMessagePart.Audio -> part.url.isNotBlank()
            is UIMessagePart.Document -> part.url.isNotBlank()
            else -> false
        }
    }
}

/**
 * 判断会话尾部这一轮助手回复是否处于异常中断 / 未完成态，用于决定是否在界面直接露出“从断点继续”入口。
 */
internal fun isTrailingTurnInterrupted(nodes: List<MessageNode>): Boolean {
    if (nodes.isEmpty()) return false
    if (nodes.last().currentMessage.isStandaloneInterruptedAppContextMarker()) {
        return true
    }
    val effectiveLastIndex = nodes.indexOfLast {
        !it.currentMessage.isStandaloneInterruptedAppContextMarker()
    }
    if (effectiveLastIndex < 0) return false
    val lastEffective = nodes[effectiveLastIndex].currentMessage
    if (lastEffective.role == MessageRole.TOOL) {
        return true
    }
    if (lastEffective.role == MessageRole.ASSISTANT && !lastEffective.hasVisibleAnswerParts()) {
        return true
    }
    return false
}

/**
 * 为“继续生成 / 从断点继续”规划恢复策略：
 * - 跳过尾部隐藏的打断标记消息，不再因标记占位误判“不是最新一条助手消息”；
 * - 多轮工具调用中断时，若尾部已有真实工具结果则保留全部前序工具成果直接跑下一步；
 * - 若本步只产出残缺工具调用（且全部为 interrupted 占位结果）或仅有思考无正文，则仅回滚这一步再重跑；
 * - 若已产出可见正文，则沿用隐藏续写提示词 + 去重无缝续写。
 */
internal fun resolveResumePlan(
    conversation: Conversation,
    targetMessage: UIMessage,
): ResumePlan? {
    if (targetMessage.role != MessageRole.ASSISTANT) return null
    val nodes = conversation.messageNodes
    val effectiveLastIndex = nodes.indexOfLast {
        !it.currentMessage.isStandaloneInterruptedAppContextMarker()
    }
    if (effectiveLastIndex < 0) return null
    val hasTrailingMarker = effectiveLastIndex < nodes.lastIndex

    var cursor = effectiveLastIndex
    while (cursor >= 0 && nodes[cursor].currentMessage.role == MessageRole.TOOL) {
        cursor--
    }
    if (cursor < 0) return null

    val lastAssistantIndex = cursor
    val lastAssistantMessage = nodes[lastAssistantIndex].currentMessage
    if (lastAssistantMessage.role != MessageRole.ASSISTANT) return null
    if (lastAssistantMessage.id != targetMessage.id) return null

    if (effectiveLastIndex > lastAssistantIndex) {
        val trailingToolResults = ((lastAssistantIndex + 1)..effectiveLastIndex)
            .flatMap { nodes[it].currentMessage.getToolResults() }
        val allToolResultsInterrupted = trailingToolResults.isNotEmpty() &&
            trailingToolResults.all { it.isInterruptedPlaceholderResult() }

        if (!lastAssistantMessage.hasVisibleAnswerParts() && allToolResultsInterrupted && lastAssistantIndex > 0) {
            return ResumePlan.ResumeNextStep(
                keepNodeEndIndex = lastAssistantIndex - 1,
                trimConversationToKeepEnd = true,
            )
        }
        return ResumePlan.ResumeNextStep(
            keepNodeEndIndex = effectiveLastIndex,
            trimConversationToKeepEnd = hasTrailingMarker,
        )
    }

    val originalText = lastAssistantMessage.toContentText()
        .stripInterruptedAppContextForDisplay()
        .trim()
    if (originalText.isNotBlank()) {
        return ResumePlan.ContinueAssistantText(
            targetMessageId = lastAssistantMessage.id,
            keepNodeEndIndex = lastAssistantIndex,
            originalText = originalText,
            stripTrailingNodes = hasTrailingMarker,
            stripUnexecutedToolCalls = lastAssistantMessage.getToolCalls().isNotEmpty(),
        )
    }

    if (lastAssistantIndex > 0) {
        return ResumePlan.ResumeNextStep(
            keepNodeEndIndex = lastAssistantIndex - 1,
            trimConversationToKeepEnd = true,
        )
    }
    return null
}

/**
 * 续写半截正文前，清理目标助手节点上尚未执行的残缺 ToolCall（避免向接口发送缺少 ToolResult 的非法序列）。
 */
internal fun stripUnexecutedToolCallsFromMessage(
    conversation: Conversation,
    targetMessageId: Uuid,
): Conversation {
    var changed = false
    val updatedNodes = conversation.messageNodes.map { node ->
        if (node.messages.none { it.id == targetMessageId }) return@map node
        val updatedMessages = node.messages.map { message ->
            if (message.id != targetMessageId) return@map message
            val filteredParts = message.parts.filterNot { it is UIMessagePart.ToolCall }
            if (filteredParts.size != message.parts.size) {
                changed = true
                message.copy(parts = filteredParts)
            } else {
                message
            }
        }
        if (updatedMessages != node.messages) node.copy(messages = updatedMessages) else node
    }
    return if (changed) conversation.copy(messageNodes = updatedNodes) else conversation
}

internal fun buildHiddenContinuePrompt(
    previousAssistantText: String,
    tailChars: Int = CONTINUE_TAIL_CHARS_DEFAULT,
): String {
    val safeTailChars = tailChars.coerceAtLeast(0)
    val normalizedTail = previousAssistantText
        .replace("\r", "")
        .trim()
        .takeLast(safeTailChars)

    return buildString {
        appendLine("[CONTINUE_REQUEST_BEGIN]")
        appendLine("Continue directly from the previous assistant message.")
        appendLine()
        appendLine("Hard requirements:")
        appendLine("- Output only the new continuation.")
        appendLine("- Do not repeat, paraphrase, summarize, or rewrite any existing text.")
        appendLine("- Do not explain that you are continuing, and do not add any preface.")
        appendLine("- Keep exactly the same language, tone, and formatting as the previous assistant message.")
        appendLine("- Preserve structural continuity (headings, lists, code blocks, punctuation style).")
        if (normalizedTail.isNotBlank()) {
            appendLine()
            appendLine("Reference tail from the previous assistant message (for continuity only; do not repeat):")
            appendLine("<<<")
            appendLine(normalizedTail)
            appendLine(">>>")
        }
        appendLine()
        appendLine("If the previous assistant message is incomplete, continue from the first unfinished thought.")
        appendLine("[CONTINUE_REQUEST_END]")
    }.trim()
}

internal fun appendHiddenContinueRequest(
    messages: List<UIMessage>,
    prompt: String,
): List<UIMessage> {
    val normalized = prompt.replace("\r", "").trim()
    if (normalized.isBlank()) return messages
    return messages + UIMessage(
        role = MessageRole.USER,
        parts = listOf(UIMessagePart.Text(normalized)),
    )
}

internal class HiddenContinueRequestTransformer(
    private val prompt: String,
) : InputMessageTransformer {
    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        return appendHiddenContinueRequest(messages, prompt)
    }
}

internal fun dedupeContinuationText(
    originalText: String,
    generatedFullText: String,
    minOverlap: Int = CONTINUE_MIN_OVERLAP_DEFAULT,
    maxOverlap: Int = CONTINUE_MAX_OVERLAP_DEFAULT,
): String {
    if (originalText.isBlank()) return generatedFullText
    if (generatedFullText.isBlank()) return generatedFullText
    if (!generatedFullText.startsWith(originalText)) return generatedFullText

    val appended = generatedFullText.substring(originalText.length)
    if (appended.isEmpty()) return generatedFullText

    val safeMin = minOverlap.coerceAtLeast(1)
    val safeMax = maxOverlap.coerceAtLeast(safeMin)
    val maxCandidate = minOf(originalText.length, appended.length, safeMax)
    if (maxCandidate < safeMin) return generatedFullText

    for (overlap in maxCandidate downTo safeMin) {
        val prefix = appended.take(overlap)
        if (originalText.endsWith(prefix)) {
            return originalText + appended.drop(overlap)
        }
    }

    return generatedFullText
}

internal fun applyContinuationDedupe(
    conversation: Conversation,
    config: ContinuationDedupeConfig,
): Conversation {
    var changed = false
    val updatedNodes = conversation.messageNodes.map { node ->
        if (node.messages.none { it.id == config.targetMessageId }) return@map node

        val updatedMessages = node.messages.map { message ->
            if (message.id != config.targetMessageId) return@map message
            val updated = applyContinuationDedupeToMessage(message, config)
            if (updated != message) changed = true
            updated
        }

        if (updatedMessages != node.messages) {
            node.copy(messages = updatedMessages)
        } else {
            node
        }
    }

    if (!changed) return conversation
    return conversation.copy(messageNodes = updatedNodes)
}

private fun applyContinuationDedupeToMessage(
    message: UIMessage,
    config: ContinuationDedupeConfig,
): UIMessage {
    val textIndices = message.parts.mapIndexedNotNull { index, part ->
        if (part is UIMessagePart.Text) index else null
    }
    if (textIndices.isEmpty()) return message

    val fullText = textIndices.joinToString(separator = "\n") { index ->
        (message.parts[index] as UIMessagePart.Text).text
    }
    val deduped = dedupeContinuationText(
        originalText = config.originalText,
        generatedFullText = fullText,
        minOverlap = config.minOverlap,
        maxOverlap = config.maxOverlap,
    )
    if (deduped == fullText) return message

    var written = false
    val extraTextIndices = textIndices.drop(1).toSet()
    val rebuiltParts = buildList {
        message.parts.forEachIndexed { index, part ->
            when {
                part is UIMessagePart.Text && index in extraTextIndices -> Unit
                part is UIMessagePart.Text && !written -> {
                    add(part.copy(text = deduped))
                    written = true
                }
                else -> add(part)
            }
        }
    }

    return message.copy(parts = rebuiltParts)
}
