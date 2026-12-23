package me.rerere.rikkahub.ui.components.message

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isStandaloneInterruptedAppContextMarker
import me.rerere.ai.ui.stripInterruptedAppContextForDisplay
import me.rerere.rikkahub.data.model.MessageNode

internal data class ChatProcessDisplayPlan(
    val prefixedProcessPartsByIndex: Map<Int, List<UIMessagePart>> = emptyMap(),
    val prefixedDisplaySegmentsByIndex: Map<Int, List<List<UIMessagePart>>> = emptyMap(),
    val trailingDisplaySegmentsByIndex: Map<Int, List<List<UIMessagePart>>> = emptyMap(),
    val standaloneProcessSegmentsByIndex: Map<Int, List<List<UIMessagePart>>> = emptyMap(),
    val standaloneAssistantOwnerIndexByIndex: Map<Int, Int> = emptyMap(),
    val visibleTrailingProcessOwnerIndexes: Set<Int> = emptySet(),
    val hiddenNodeIndexes: Set<Int> = emptySet(),
)

/** 一个 Google 搜索调用可以包含多条查询，时间线逐条显示，原始调用仍保持完整。 */
internal fun List<UIMessagePart>.expandGoogleSearchQueriesForDisplay(): List<UIMessagePart> = flatMap { part ->
    if (part is UIMessagePart.WebSearch && part.callId.startsWith("google_interactions:") && part.queries.size > 1) {
        part.queries.map { query -> part.copy(queries = listOf(query)) }
    } else listOf(part)
}

internal fun UIMessagePart.isProcessDisplayPart(): Boolean {
    return when (this) {
        is UIMessagePart.Reasoning -> reasoning.isNotBlank() || metadata?.containsKey("google_interactions_reasoning_id") != true
        is UIMessagePart.Thinking,
        is UIMessagePart.WebSearch,
        is UIMessagePart.ToolCall,
        is UIMessagePart.ToolApproval,
        is UIMessagePart.ToolResult,
        is UIMessagePart.AskUser,
            -> true

        else -> false
    }
}

internal fun UIMessage.processDisplayParts(): List<UIMessagePart> {
    return parts.filter { it.isProcessDisplayPart() }
}

internal fun UIMessage.hasRenderableNonProcessParts(): Boolean {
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

internal fun UIMessage.isProcessOnlyDisplayMessage(): Boolean {
    return processDisplayParts().isNotEmpty() && !hasRenderableNonProcessParts()
}

/**
 * Tool calls and their results are stored as separate nodes, so the raw last node
 * is not necessarily the only node that belongs to the active assistant turn. Keep
 * the user node too until the first assistant/tool node has been appended.
 */
internal fun findCurrentGenerationNodeIndexes(nodes: List<MessageNode>): Set<Int> {
    val latestUserIndex = nodes.indexOfLast {
        it.currentMessage.role == MessageRole.USER &&
            !it.currentMessage.isStandaloneInterruptedAppContextMarker()
    }
    if (latestUserIndex < 0) return nodes.indices.toSet()
    if (latestUserIndex == nodes.lastIndex) return setOf(latestUserIndex)
    return ((latestUserIndex + 1)..nodes.lastIndex).toSet()
}

private fun UIMessage.hasSameSpeakerIdentity(other: UIMessage): Boolean {
    return speakerSeatId == other.speakerSeatId &&
        speakerAssistantId == other.speakerAssistantId &&
        modelId == other.modelId
}

private fun UIMessage.isProcessPlanBarrierUserMessage(): Boolean {
    return role == MessageRole.USER &&
        !isStandaloneInterruptedAppContextMarker() &&
        !isProcessOnlyDisplayMessage()
}

private class DisjointPrefixSuffixSet(
    private val prefix: Set<Int>,
    private val suffix: Set<Int>,
    private val splitIndex: Int,
) : AbstractSet<Int>() {
    override val size: Int
        get() = prefix.size + suffix.size

    override fun contains(element: Int): Boolean {
        return if (element < splitIndex) element in prefix else element in suffix
    }

    override fun iterator(): Iterator<Int> = object : Iterator<Int> {
        private val prefixIterator = prefix.iterator()
        private val suffixIterator = suffix.iterator()

        override fun hasNext(): Boolean = prefixIterator.hasNext() || suffixIterator.hasNext()

        override fun next(): Int = if (prefixIterator.hasNext()) prefixIterator.next() else suffixIterator.next()
    }

    override fun equals(other: Any?): Boolean {
        if (other === this) return true
        if (
            other is DisjointPrefixSuffixSet &&
            splitIndex == other.splitIndex &&
            prefix === other.prefix &&
            suffix == other.suffix
        ) {
            return true
        }
        return super.equals(other)
    }
}

private class DisjointPrefixSuffixMap<V>(
    private val prefix: Map<Int, V>,
    private val suffix: Map<Int, V>,
    private val splitIndex: Int,
) : AbstractMap<Int, V>() {
    override val size: Int
        get() = prefix.size + suffix.size

    override fun containsKey(key: Int): Boolean {
        return if (key < splitIndex) prefix.containsKey(key) else suffix.containsKey(key)
    }

    override fun get(key: Int): V? {
        return if (key < splitIndex) prefix[key] else suffix[key]
    }

    override val entries: Set<Map.Entry<Int, V>> = object : AbstractSet<Map.Entry<Int, V>>() {
        override val size: Int
            get() = prefix.size + suffix.size

        override fun contains(element: Map.Entry<Int, V>): Boolean {
            val key = element.key
            val target = if (key < splitIndex) prefix else suffix
            if (!target.containsKey(key)) return false
            return target[key] == element.value
        }

        override fun iterator(): Iterator<Map.Entry<Int, V>> = object : Iterator<Map.Entry<Int, V>> {
            private val prefixIterator = prefix.entries.iterator()
            private val suffixIterator = suffix.entries.iterator()

            override fun hasNext(): Boolean = prefixIterator.hasNext() || suffixIterator.hasNext()

            override fun next(): Map.Entry<Int, V> =
                if (prefixIterator.hasNext()) prefixIterator.next() else suffixIterator.next()
        }
    }

    override fun equals(other: Any?): Boolean {
        if (other === this) return true
        if (
            other is DisjointPrefixSuffixMap<*> &&
            splitIndex == other.splitIndex &&
            prefix === other.prefix &&
            suffix == other.suffix
        ) {
            return true
        }
        return super.equals(other)
    }
}

private fun <V> mergeDisjointMaps(
    prefix: Map<Int, V>,
    suffix: Map<Int, V>,
    splitIndex: Int,
): Map<Int, V> = when {
    suffix.isEmpty() -> prefix
    prefix.isEmpty() -> suffix
    else -> DisjointPrefixSuffixMap(prefix, suffix, splitIndex)
}

private fun mergeDisjointSets(
    prefix: Set<Int>,
    suffix: Set<Int>,
    splitIndex: Int,
): Set<Int> = when {
    suffix.isEmpty() -> prefix
    prefix.isEmpty() -> suffix
    else -> DisjointPrefixSuffixSet(prefix, suffix, splitIndex)
}

private fun mergeChatProcessDisplayPlans(
    prefix: ChatProcessDisplayPlan,
    suffix: ChatProcessDisplayPlan,
    splitIndex: Int,
): ChatProcessDisplayPlan = ChatProcessDisplayPlan(
    prefixedProcessPartsByIndex = mergeDisjointMaps(
        prefix.prefixedProcessPartsByIndex,
        suffix.prefixedProcessPartsByIndex,
        splitIndex,
    ),
    prefixedDisplaySegmentsByIndex = mergeDisjointMaps(
        prefix.prefixedDisplaySegmentsByIndex,
        suffix.prefixedDisplaySegmentsByIndex,
        splitIndex,
    ),
    trailingDisplaySegmentsByIndex = mergeDisjointMaps(
        prefix.trailingDisplaySegmentsByIndex,
        suffix.trailingDisplaySegmentsByIndex,
        splitIndex,
    ),
    standaloneProcessSegmentsByIndex = mergeDisjointMaps(
        prefix.standaloneProcessSegmentsByIndex,
        suffix.standaloneProcessSegmentsByIndex,
        splitIndex,
    ),
    standaloneAssistantOwnerIndexByIndex = mergeDisjointMaps(
        prefix.standaloneAssistantOwnerIndexByIndex,
        suffix.standaloneAssistantOwnerIndexByIndex,
        splitIndex,
    ),
    visibleTrailingProcessOwnerIndexes = mergeDisjointSets(
        prefix.visibleTrailingProcessOwnerIndexes,
        suffix.visibleTrailingProcessOwnerIndexes,
        splitIndex,
    ),
    hiddenNodeIndexes = mergeDisjointSets(
        prefix.hiddenNodeIndexes,
        suffix.hiddenNodeIndexes,
        splitIndex,
    ),
)

internal class IncrementalChatProcessDisplayPlanner {
    private var cachedPrefixNodes: List<MessageNode> = emptyList()
    private var cachedPrefixPlan: ChatProcessDisplayPlan = ChatProcessDisplayPlan()

    fun plan(
        nodes: List<MessageNode>,
        keepTrailingProcessOwnerVisible: Boolean = false,
    ): ChatProcessDisplayPlan {
        if (nodes.isEmpty()) {
            cachedPrefixNodes = emptyList()
            cachedPrefixPlan = ChatProcessDisplayPlan()
            return cachedPrefixPlan
        }

        var boundaryIndex = -1
        for (i in nodes.lastIndex downTo 0) {
            if (nodes[i].currentMessage.isProcessPlanBarrierUserMessage()) {
                boundaryIndex = i
                break
            }
        }

        if (boundaryIndex < 0) {
            cachedPrefixNodes = emptyList()
            cachedPrefixPlan = ChatProcessDisplayPlan()
            return planChatProcessDisplayRange(
                nodes = nodes,
                startIndex = 0,
                endExclusive = nodes.size,
                keepTrailingProcessOwnerVisible = keepTrailingProcessOwnerVisible,
            )
        }

        val prefixSize = boundaryIndex + 1
        val canReusePrefix = cachedPrefixNodes.size == prefixSize &&
            isPrefixReferentiallyEqual(cachedPrefixNodes, nodes, prefixSize)

        val prefixPlan = if (canReusePrefix) {
            cachedPrefixPlan
        } else {
            val computed = planChatProcessDisplayRange(
                nodes = nodes,
                startIndex = 0,
                endExclusive = prefixSize,
                keepTrailingProcessOwnerVisible = false,
            )
            cachedPrefixNodes = ArrayList<MessageNode>(prefixSize).apply {
                for (i in 0 until prefixSize) {
                    add(nodes[i])
                }
            }
            cachedPrefixPlan = computed
            computed
        }

        if (prefixSize == nodes.size) {
            return prefixPlan
        }

        val suffixPlan = planChatProcessDisplayRange(
            nodes = nodes,
            startIndex = prefixSize,
            endExclusive = nodes.size,
            keepTrailingProcessOwnerVisible = keepTrailingProcessOwnerVisible,
        )
        return mergeChatProcessDisplayPlans(prefixPlan, suffixPlan, prefixSize)
    }

    private fun isPrefixReferentiallyEqual(
        cached: List<MessageNode>,
        current: List<MessageNode>,
        prefixSize: Int,
    ): Boolean {
        for (i in 0 until prefixSize) {
            if (cached[i] !== current[i]) return false
        }
        return true
    }
}

internal fun planChatProcessDisplay(
    nodes: List<MessageNode>,
    keepTrailingProcessOwnerVisible: Boolean = false,
): ChatProcessDisplayPlan = planChatProcessDisplayRange(
    nodes = nodes,
    startIndex = 0,
    endExclusive = nodes.size,
    keepTrailingProcessOwnerVisible = keepTrailingProcessOwnerVisible,
)

private fun planChatProcessDisplayRange(
    nodes: List<MessageNode>,
    startIndex: Int,
    endExclusive: Int,
    keepTrailingProcessOwnerVisible: Boolean,
): ChatProcessDisplayPlan {
    val prefixedProcessPartsByIndex = mutableMapOf<Int, List<UIMessagePart>>()
    val prefixedDisplaySegmentsByIndex = mutableMapOf<Int, List<List<UIMessagePart>>>()
    val trailingDisplaySegmentsByIndex = mutableMapOf<Int, List<List<UIMessagePart>>>()
    val standaloneProcessSegmentsByIndex = mutableMapOf<Int, List<List<UIMessagePart>>>()
    val standaloneAssistantOwnerIndexByIndex = mutableMapOf<Int, Int>()
    val visibleTrailingProcessOwnerIndexes = linkedSetOf<Int>()
    val hiddenNodeIndexes = linkedSetOf<Int>()

    val pendingNodeIndexes = mutableListOf<Int>()
    val pendingProcessParts = mutableListOf<UIMessagePart>()
    val pendingProcessSegments = mutableListOf<List<UIMessagePart>>()

    fun clearPending() {
        pendingNodeIndexes.clear()
        pendingProcessParts.clear()
        pendingProcessSegments.clear()
    }

    fun findPrecedingVisibleAssistantIndex(beforeIndex: Int): Int? {
        for (i in beforeIndex - 1 downTo startIndex) {
            if (i in hiddenNodeIndexes) continue
            val msg = nodes[i].currentMessage
            return if (msg.role == MessageRole.ASSISTANT) i else null
        }
        return null
    }

    fun flushStandalone(
        isTrailingProcessGroup: Boolean = false,
        forceOwnerVisible: Boolean = false,
    ) {
        if (pendingNodeIndexes.isEmpty() || pendingProcessParts.isEmpty()) return
        val anchorIndex = pendingNodeIndexes.last()
        val assistantOwnerPos = pendingNodeIndexes.indexOfLast {
            nodes[it].currentMessage.role == MessageRole.ASSISTANT
        }
        val assistantOwnerIndex = assistantOwnerPos.takeIf { it >= 0 }?.let { pendingNodeIndexes[it] }

        // 待处理段仅含 TOOL 节点（无 ASSISTANT owner）且紧邻可见助手消息时，
        // 直接挂到该助手消息的尾部展示段，避免前条消息的 ToolCall 被隐藏且 ToolResult 孤立漂浮。
        if (assistantOwnerIndex == null) {
            val precedingAssistantIndex = findPrecedingVisibleAssistantIndex(pendingNodeIndexes.first())
            if (precedingAssistantIndex != null) {
                val existingTrailing = trailingDisplaySegmentsByIndex[precedingAssistantIndex].orEmpty()
                trailingDisplaySegmentsByIndex[precedingAssistantIndex] =
                    existingTrailing + pendingProcessSegments.toList()
                hiddenNodeIndexes += pendingNodeIndexes
                clearPending()
                return
            }
        }

        if (
            (forceOwnerVisible || (keepTrailingProcessOwnerVisible && isTrailingProcessGroup)) &&
            assistantOwnerIndex != null
        ) {
            val leadingSegments = pendingProcessSegments.subList(0, assistantOwnerPos).toList()
            val trailingSegments = pendingProcessSegments.subList(
                assistantOwnerPos + 1,
                pendingProcessSegments.size,
            ).toList()
            if (leadingSegments.isNotEmpty()) {
                val existingLeading = prefixedDisplaySegmentsByIndex[assistantOwnerIndex].orEmpty()
                prefixedDisplaySegmentsByIndex[assistantOwnerIndex] = existingLeading + leadingSegments
                val existingLeadingParts = prefixedProcessPartsByIndex[assistantOwnerIndex].orEmpty()
                prefixedProcessPartsByIndex[assistantOwnerIndex] =
                    existingLeadingParts + leadingSegments.flatten()
            }
            if (trailingSegments.isNotEmpty()) {
                val existingTrailing = trailingDisplaySegmentsByIndex[assistantOwnerIndex].orEmpty()
                trailingDisplaySegmentsByIndex[assistantOwnerIndex] = existingTrailing + trailingSegments
            }
            visibleTrailingProcessOwnerIndexes += assistantOwnerIndex
            hiddenNodeIndexes += pendingNodeIndexes.filter { it != assistantOwnerIndex }
            clearPending()
            return
        }
        standaloneProcessSegmentsByIndex[anchorIndex] = pendingProcessSegments.toList()
        if (assistantOwnerIndex != null) {
            standaloneAssistantOwnerIndexByIndex[anchorIndex] = assistantOwnerIndex
        }
        hiddenNodeIndexes += pendingNodeIndexes
        clearPending()
    }

    for (index in startIndex until endExclusive) {
        val node = nodes[index]
        val message = node.currentMessage
        // 纯打断标记的独立 user 消息: 整条隐藏, 不渲染成空气泡, 也不参与连续发言头判断.
        if (message.isStandaloneInterruptedAppContextMarker()) {
            // 标记位于工具过程之后。先收束待处理节点，否则 clearPending 会让
            // 工具调用和工具结果重新作为独立消息卡片渲染，并各自显示工具栏。
            // 历史已结束的打断轮次始终固定为 owner 可见，避免后续新消息 loading 切换时来回跳变。
            val hasLaterNonMarkerNode = ((index + 1) until endExclusive).any { laterIndex ->
                !nodes[laterIndex].currentMessage.isStandaloneInterruptedAppContextMarker()
            }
            flushStandalone(
                isTrailingProcessGroup = true,
                forceOwnerVisible = hasLaterNonMarkerNode,
            )
            hiddenNodeIndexes += index
            clearPending()
            continue
        }
        if (message.isProcessOnlyDisplayMessage()) {
            if (message.role == MessageRole.ASSISTANT && pendingProcessParts.isNotEmpty()) {
                val pendingAssistantOwner = pendingNodeIndexes
                    .asReversed()
                    .asSequence()
                    .map { nodes[it].currentMessage }
                    .firstOrNull { it.role == MessageRole.ASSISTANT }
                if (pendingAssistantOwner != null && !pendingAssistantOwner.hasSameSpeakerIdentity(message)) {
                    flushStandalone()
                }
            }
            val processParts = message.processDisplayParts()
            pendingNodeIndexes += index
            pendingProcessParts += processParts
            pendingProcessSegments += processParts
            continue
        }

        if (pendingProcessParts.isEmpty()) continue

        val pendingAssistantOwner = pendingNodeIndexes
            .asReversed()
            .asSequence()
            .map { nodes[it].currentMessage }
            .firstOrNull { it.role == MessageRole.ASSISTANT }
        val canAttachToCurrentMessage =
            message.role == MessageRole.ASSISTANT &&
                message.hasRenderableNonProcessParts() &&
                (pendingAssistantOwner == null || pendingAssistantOwner.hasSameSpeakerIdentity(message))

        if (canAttachToCurrentMessage) {
            prefixedProcessPartsByIndex[index] = pendingProcessParts.toList()
            prefixedDisplaySegmentsByIndex[index] = pendingProcessSegments.toList()
            hiddenNodeIndexes += pendingNodeIndexes
            clearPending()
        } else {
            flushStandalone()
        }
    }

    flushStandalone(isTrailingProcessGroup = true)

    var pendingAssistantIndex: Int? = null
    var pendingAssistantMessage: UIMessage? = null
    var pendingAssistantDisplaySegments: List<List<UIMessagePart>> = emptyList()

    for (index in startIndex until endExclusive) {
        if (index in hiddenNodeIndexes) continue

        val message = nodes[index].currentMessage
        val isVisibleTrailingProcessOwner = index in visibleTrailingProcessOwnerIndexes
        if (
            message.role != MessageRole.ASSISTANT ||
            (!message.hasRenderableNonProcessParts() && !isVisibleTrailingProcessOwner)
        ) {
            pendingAssistantIndex = null
            pendingAssistantMessage = null
            pendingAssistantDisplaySegments = emptyList()
            continue
        }

        val currentLeadingSegments = prefixedDisplaySegmentsByIndex[index].orEmpty()
        val previousAssistantIndex = pendingAssistantIndex
        val previousAssistantMessage = pendingAssistantMessage

        if (
            previousAssistantIndex != null &&
            previousAssistantMessage != null &&
            previousAssistantMessage.hasSameSpeakerIdentity(message)
        ) {
            prefixedDisplaySegmentsByIndex[index] = pendingAssistantDisplaySegments + currentLeadingSegments
            hiddenNodeIndexes += previousAssistantIndex
        }

        pendingAssistantIndex = index
        pendingAssistantMessage = message
        pendingAssistantDisplaySegments =
            prefixedDisplaySegmentsByIndex[index].orEmpty() +
                listOf(message.parts) +
                trailingDisplaySegmentsByIndex[index].orEmpty()
    }

    return ChatProcessDisplayPlan(
        prefixedProcessPartsByIndex = prefixedProcessPartsByIndex,
        prefixedDisplaySegmentsByIndex = prefixedDisplaySegmentsByIndex,
        trailingDisplaySegmentsByIndex = trailingDisplaySegmentsByIndex,
        standaloneProcessSegmentsByIndex = standaloneProcessSegmentsByIndex,
        standaloneAssistantOwnerIndexByIndex = standaloneAssistantOwnerIndexByIndex,
        visibleTrailingProcessOwnerIndexes = visibleTrailingProcessOwnerIndexes,
        hiddenNodeIndexes = hiddenNodeIndexes,
    )
}
