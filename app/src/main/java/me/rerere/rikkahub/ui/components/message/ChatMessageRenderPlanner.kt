package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.stripInterruptedAppContextForDisplay
import me.rerere.rikkahub.data.model.WorkspaceFileReferenceContext
import me.rerere.rikkahub.data.model.workspaceFileReferenceContextOrNull
import me.rerere.rikkahub.ui.components.richtext.extractWorkspaceFileReferencePaths

internal sealed interface MessageRenderBlock {
    data class ProcessGroup(
        val parts: List<UIMessagePart>,
    ) : MessageRenderBlock

    data class WorkspaceFileReferenceGroup(
        val items: List<WorkspaceFileReferenceCandidate>,
        val entryScope: String? = null,
    ) : MessageRenderBlock

    data class TextBlock(
        val part: UIMessagePart.Text,
        val textIndex: Int,
        val sourceParts: List<UIMessagePart>? = null,
        val sourcePartIndex: Int? = null,
    ) : MessageRenderBlock

    data class ImageGroup(
        val parts: List<UIMessagePart.Image>,
    ) : MessageRenderBlock

    data class VideoGroup(
        val parts: List<UIMessagePart.Video>,
    ) : MessageRenderBlock

    data class AudioGroup(
        val parts: List<UIMessagePart.Audio>,
    ) : MessageRenderBlock

    data class DocumentGroup(
        val parts: List<UIMessagePart.Document>,
    ) : MessageRenderBlock

    data class QuotedFollowUpBlock(
        val part: UIMessagePart.QuotedFollowUp,
    ) : MessageRenderBlock
}

internal fun buildMessageRenderBlocks(
    leadingProcessParts: List<UIMessagePart>,
    parts: List<UIMessagePart>,
    workspaceFileReferenceContext: WorkspaceFileReferenceContext? = null,
    workspaceFileReferenceEntryScope: String? = null,
): List<MessageRenderBlock> {
    val orderedParts = parts.normalizeMessagePartsForDisplay()
    val blocks = mutableListOf<MessageRenderBlock>()
    val pendingProcessParts = mutableListOf<UIMessagePart>()
    val pendingMediaParts = mutableListOf<UIMessagePart>()
    val workspaceFileReferences = linkedSetOf<WorkspaceFileReferenceCandidate>()
    var pendingMediaKind: String? = null
    var textIndex = 0

    fun flushProcessParts() {
        if (pendingProcessParts.isEmpty()) return
        blocks += MessageRenderBlock.ProcessGroup(parts = pendingProcessParts.toList())
        pendingProcessParts.clear()
    }

    fun flushMediaParts() {
        if (pendingMediaParts.isEmpty() || pendingMediaKind == null) return
        when (pendingMediaKind) {
            "image" -> blocks += MessageRenderBlock.ImageGroup(
                parts = pendingMediaParts.filterIsInstance<UIMessagePart.Image>()
            )

            "video" -> blocks += MessageRenderBlock.VideoGroup(
                parts = pendingMediaParts.filterIsInstance<UIMessagePart.Video>()
            )

            "audio" -> blocks += MessageRenderBlock.AudioGroup(
                parts = pendingMediaParts.filterIsInstance<UIMessagePart.Audio>()
            )

            "document" -> blocks += MessageRenderBlock.DocumentGroup(
                parts = pendingMediaParts.filterIsInstance<UIMessagePart.Document>()
            )
        }
        pendingMediaKind = null
        pendingMediaParts.clear()
    }

    fun appendMediaPart(kind: String, part: UIMessagePart) {
        if (pendingMediaKind != null && pendingMediaKind != kind) {
            flushMediaParts()
        }
        pendingMediaKind = kind
        pendingMediaParts += part
    }

    (leadingProcessParts + orderedParts).forEach { part ->
        when (part) {
            is UIMessagePart.ToolCall,
            is UIMessagePart.ToolApproval,
                -> {
                    flushMediaParts()
                    pendingProcessParts += part
                }

            is UIMessagePart.Reasoning -> {
                if (part.reasoning.isNotBlank() || part.metadata?.containsKey("google_interactions_reasoning_id") != true) {
                    flushMediaParts()
                    pendingProcessParts += part
                }
            }
            is UIMessagePart.Thinking,
            is UIMessagePart.WebSearch,
            is UIMessagePart.AskUser,
                -> {
                    flushMediaParts()
                    pendingProcessParts += part
                }

            is UIMessagePart.ToolResult -> {
                flushMediaParts()
                pendingProcessParts += part
            }

            is UIMessagePart.Text -> {
                if (part.text.stripInterruptedAppContextForDisplay().isBlank()) return@forEach
                flushMediaParts()
                flushProcessParts()
                val context = part.workspaceFileReferenceContextOrNull() ?: workspaceFileReferenceContext
                if (context != null) {
                    extractWorkspaceFileReferencePaths(part.text).forEach { path ->
                        workspaceFileReferences += WorkspaceFileReferenceCandidate(
                            workspaceId = context.workspaceId,
                            path = path,
                        )
                    }
                }
                blocks += MessageRenderBlock.TextBlock(
                    part = part,
                    textIndex = textIndex++,
                    sourceParts = parts.takeIf { part.text.contains("a2ui", true) },
                    sourcePartIndex = parts.indexOf(part).takeIf { part.text.contains("a2ui", true) },
                )
            }

            is UIMessagePart.Image -> {
                flushProcessParts()
                appendMediaPart(kind = "image", part = part)
            }

            is UIMessagePart.Video -> {
                flushProcessParts()
                appendMediaPart(kind = "video", part = part)
            }

            is UIMessagePart.Audio -> {
                flushProcessParts()
                appendMediaPart(kind = "audio", part = part)
            }

            is UIMessagePart.Document -> {
                flushProcessParts()
                appendMediaPart(kind = "document", part = part)
            }

            is UIMessagePart.QuotedFollowUp -> {
                flushProcessParts()
                flushMediaParts()
                blocks += MessageRenderBlock.QuotedFollowUpBlock(part = part)
            }

            else -> Unit
        }
    }

    flushMediaParts()
    flushProcessParts()
    if (workspaceFileReferences.isNotEmpty()) {
        blocks += MessageRenderBlock.WorkspaceFileReferenceGroup(
            items = workspaceFileReferences.toList(),
            entryScope = workspaceFileReferenceEntryScope,
        )
    }

    return blocks
}

private fun List<UIMessagePart>.normalizeMessagePartsForDisplay(): List<UIMessagePart> {
    val firstRenderableContentIndex = indexOfFirst { it.isRenderableContentPart() }
    if (firstRenderableContentIndex < 0) return this

    val deferredProcessParts = withIndex()
        .filter { indexedValue ->
            indexedValue.index > firstRenderableContentIndex &&
                indexedValue.value.isDeferredProcessDisplayPart()
        }
        .map { it.value }
    if (deferredProcessParts.isEmpty()) return this

    val normalizedParts = mutableListOf<UIMessagePart>()
    forEachIndexed { index, part ->
        if (index == firstRenderableContentIndex) {
            normalizedParts += deferredProcessParts
        }
        if (index > firstRenderableContentIndex && part.isDeferredProcessDisplayPart()) {
            return@forEachIndexed
        }
        normalizedParts += part
    }
    return normalizedParts
}

private fun UIMessagePart.isDeferredProcessDisplayPart(): Boolean {
    // Interactions 已保存各阶段的位置，不能将搜索后的思考挪回搜索之前。
    if (metadata?.containsKey("interactionSteps") == true) return false
    return this is UIMessagePart.Reasoning || this is UIMessagePart.Thinking
}

private fun UIMessagePart.isRenderableContentPart(): Boolean {
    return when (this) {
        is UIMessagePart.Text -> text.stripInterruptedAppContextForDisplay().isNotBlank()
        is UIMessagePart.Image -> url.isNotBlank()
        is UIMessagePart.Video -> url.isNotBlank()
        is UIMessagePart.Audio -> url.isNotBlank()
        is UIMessagePart.Document -> url.isNotBlank()
        else -> false
    }
}
