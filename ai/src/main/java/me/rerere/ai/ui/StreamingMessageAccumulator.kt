package me.rerere.ai.ui

import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.BuildConfig
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.merge
import me.rerere.ai.provider.Model
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Lightweight signature describing the structural and visible-length state of a streaming
 * conversation. Allows throttling gates (such as `StreamUiUpdateGate`) to make emit decisions
 * without materializing an immutable `List<UIMessage>` snapshot on every chunk.
 */
data class StreamingMessageSignature(
    val messageCount: Int,
    val lastMessageId: Uuid?,
    val lastRole: MessageRole?,
    val partStructure: List<String>,
    val visibleChars: Int,
) {
    fun hasSameStructure(other: StreamingMessageSignature): Boolean {
        return messageCount == other.messageCount &&
            lastMessageId == other.lastMessageId &&
            lastRole == other.lastRole &&
            partStructure == other.partStructure
    }
}

fun List<UIMessage>.toStreamingMessageSignature(): StreamingMessageSignature {
    val lastMessage = lastOrNull()
    return StreamingMessageSignature(
        messageCount = size,
        lastMessageId = lastMessage?.id,
        lastRole = lastMessage?.role,
        partStructure = lastMessage?.parts.orEmpty().map { it.streamPartStructureKey() },
        visibleChars = lastMessage?.parts.orEmpty().sumOf { it.streamVisibleChars() },
    )
}

/**
 * Stateful accumulator for streamed [MessageChunk] deltas.
 *
 * Keeps the immutable historical message prefix separate from the mutable active tail message
 * and accumulates `Text`, `Reasoning`, `ToolCall` arguments, and `Image` base64 payloads inside
 * [StringBuilder] buffers to achieve O(1) amortized work per chunk. Call [snapshot] only when
 * an immutable [List] of [UIMessage] is needed (e.g., on throttled UI emits, error inspection,
 * or stream completion).
 */
class StreamingMessageAccumulator(
    initialMessages: List<UIMessage> = emptyList(),
) {
    private var prefixMessages: List<UIMessage> = initialMessages.toList()
    private var activeMessage: MutableUIMessage? = null
    private var cachedSnapshot: List<UIMessage>? = prefixMessages

    val messageCount: Int
        get() = prefixMessages.size + if (activeMessage != null) 1 else 0

    val lastMessageId: Uuid?
        get() = activeMessage?.id ?: prefixMessages.lastOrNull()?.id

    val lastRole: MessageRole?
        get() = activeMessage?.role ?: prefixMessages.lastOrNull()?.role

    val visibleChars: Int
        get() = activeMessage?.visibleChars()
            ?: prefixMessages.lastOrNull()?.parts.orEmpty().sumOf { it.streamVisibleChars() }

    fun partStructure(): List<String> {
        val active = activeMessage
        if (active != null) {
            return active.partStructure()
        }
        return prefixMessages.lastOrNull()?.parts.orEmpty().map { it.streamPartStructureKey() }
    }

    fun toSignature(): StreamingMessageSignature {
        val active = activeMessage
        if (active != null) {
            return StreamingMessageSignature(
                messageCount = prefixMessages.size + 1,
                lastMessageId = active.id,
                lastRole = active.role,
                partStructure = active.partStructure(),
                visibleChars = active.visibleChars(),
            )
        }
        val lastMessage = prefixMessages.lastOrNull()
        return StreamingMessageSignature(
            messageCount = prefixMessages.size,
            lastMessageId = lastMessage?.id,
            lastRole = lastMessage?.role,
            partStructure = lastMessage?.parts.orEmpty().map { it.streamPartStructureKey() },
            visibleChars = lastMessage?.parts.orEmpty().sumOf { it.streamVisibleChars() },
        )
    }

    /**
     * Resets the accumulator cleanly back to [messages], discarding any accumulated active state.
     */
    fun reset(messages: List<UIMessage>) {
        prefixMessages = messages.toList()
        activeMessage = null
        cachedSnapshot = prefixMessages
    }

    /**
     * Appends a streamed [MessageChunk] in-place.
     *
     * When [mergeUsage] is true and [chunk.usage] is non-null, merges token usage directly on
     * the active message in O(1) time.
     */
    fun appendChunk(
        chunk: MessageChunk,
        model: Model? = null,
        mergeUsage: Boolean = false,
    ) {
        require(messageCount > 0) {
            "messages must not be empty"
        }
        val choice = chunk.choices.getOrNull(0)
        val delta = choice?.delta
        val incomingMessage = delta ?: choice?.message
        if (incomingMessage != null) {
            if (lastRole != incomingMessage.role) {
                val previousActive = activeMessage
                if (previousActive != null) {
                    prefixMessages = prefixMessages + previousActive.toUIMessage()
                }
                activeMessage = MutableUIMessage.from(incomingMessage.copy(modelId = model?.id))
                cachedSnapshot = null
            } else if (delta != null) {
                val active = ensureActiveMessage()
                active.appendDelta(delta)
                cachedSnapshot = null
            }
        }
        if (mergeUsage) {
            chunk.usage?.let { usage ->
                mergeUsage(usage)
            }
        }
    }

    /**
     * Merges [usage] directly onto the active tail message in O(1) time.
     */
    fun mergeUsage(usage: TokenUsage) {
        require(messageCount > 0) {
            "messages must not be empty"
        }
        val active = ensureActiveMessage()
        active.usage = active.usage.merge(usage)
        cachedSnapshot = null
    }

    /**
     * Returns the trimmed text content of the tail message (excluding reasoning/thinking parts)
     * without materializing a full message list snapshot.
     */
    fun lastContentText(): String {
        val active = activeMessage
        if (active != null) {
            return active.toContentText()
        }
        return prefixMessages.lastOrNull()?.toContentText().orEmpty()
    }

    /**
     * Returns whether the tail message currently has any unfinished [UIMessagePart.Reasoning] part.
     */
    fun hasUnfinishedReasoning(): Boolean {
        val active = activeMessage
        if (active != null) {
            return active.hasUnfinishedReasoning()
        }
        return prefixMessages.lastOrNull()?.parts.orEmpty().any {
            it is UIMessagePart.Reasoning && it.finishedAt == null
        }
    }

    /**
     * Materializes an immutable snapshot of all messages. Subsequent mutations to this
     * accumulator will not affect previously returned snapshots.
     */
    fun snapshot(): List<UIMessage> {
        cachedSnapshot?.let { return it }
        val active = activeMessage ?: return prefixMessages.also { cachedSnapshot = it }
        val result = ArrayList<UIMessage>(prefixMessages.size + 1)
        result.addAll(prefixMessages)
        result.add(active.toUIMessage())
        cachedSnapshot = result
        return result
    }

    private fun ensureActiveMessage(): MutableUIMessage {
        activeMessage?.let { return it }
        val tail = prefixMessages.last()
        prefixMessages = prefixMessages.dropLast(1)
        val promoted = MutableUIMessage.from(tail)
        activeMessage = promoted
        return promoted
    }
}

private class MutableUIMessage(
    val id: Uuid,
    val role: MessageRole,
    val parts: MutableList<MutablePart>,
    val annotations: MutableList<UIMessageAnnotation>,
    val createdAt: LocalDateTime,
    val modelId: Uuid?,
    var usage: TokenUsage?,
    val translation: String?,
    val generationDurationMs: Long?,
    val speakerAssistantId: Uuid?,
    val speakerSeatId: Uuid?,
    val usedLorebookEntries: List<UsedLorebookEntry>?,
    val usedModes: List<UsedMode>?,
    val usedMemories: List<UsedMemory>?,
    val usedSessionMemories: List<UsedSessionMemory>?,
    val usedMemorySummary: UsedMemorySummary?,
    val contextComposition: List<ContextCompositionSlice>?,
) {
    private var annotationSet: LinkedHashSet<UIMessageAnnotation>? = null

    fun appendDelta(delta: UIMessage) {
        val hadReasoningBefore = parts.any { it is MutablePart.Reasoning }

        for (deltaPart in delta.parts) {
            when (deltaPart) {
                is UIMessagePart.Text -> appendTextPart(deltaPart)
                is UIMessagePart.Image -> appendImagePart(deltaPart)
                is UIMessagePart.Audio -> appendAudioPart(deltaPart)
                is UIMessagePart.Reasoning -> appendReasoningPart(deltaPart)
                is UIMessagePart.WebSearch -> appendWebSearchPart(deltaPart)
                is UIMessagePart.ToolCall -> appendToolCallPart(deltaPart)
                is UIMessagePart.ToolResult -> appendToolResultPart(deltaPart)
                else -> {
                    if (BuildConfig.DEBUG) println("delta part append not supported: $deltaPart")
                }
            }
        }

        // Handle Reasoning End
        val hasOnlyStandaloneThoughtSignature = hasOnlyStandaloneGoogleThoughtSignature(delta.parts)
        if (delta.parts.isNotEmpty() &&
            !hasOnlyStandaloneThoughtSignature &&
            hadReasoningBefore &&
            delta.parts.none { it is UIMessagePart.Reasoning }
        ) {
            for (part in parts) {
                if (part is MutablePart.Reasoning &&
                    shouldFinalizeReasoningPart(part.metadata, part.finishedAt, delta.parts)
                ) {
                    part.markFinished(Clock.System.now())
                }
            }
        }

        // Handle annotations
        if (delta.annotations.isNotEmpty()) {
            val set = annotationSet ?: LinkedHashSet<UIMessageAnnotation>(
                annotations.size + delta.annotations.size,
            ).also { initialized ->
                initialized.addAll(annotations)
                annotations.clear()
                annotations.addAll(initialized)
                annotationSet = initialized
            }
            for (annotation in delta.annotations) {
                if (set.add(annotation)) {
                    annotations.add(annotation)
                }
            }
        }
    }

    private fun appendTextPart(deltaPart: UIMessagePart.Text) {
        if (deltaPart.metadata?.containsKey("interactionSteps") == true) {
            val displayId = deltaPart.metadata?.get("google_interactions_text_id")
            val matchingIndex = parts.indexOfLast { part ->
                part is MutablePart.Text && if (displayId != null) {
                    part.metadata?.get("google_interactions_text_id") == displayId
                } else {
                    part.metadata.sharesGoogleInteractionStepWith(deltaPart.metadata)
                }
            }
            val existingIndex = matchingIndex.takeIf { it >= 0 } ?: parts.indexOfLast { part ->
                part is MutablePart.Text &&
                    part.text.isEmpty() &&
                    deltaPart.text.isNotEmpty() &&
                    part.metadata.sharesGoogleInteractionStepWith(deltaPart.metadata)
            }
            val existingPart = parts.getOrNull(existingIndex) as? MutablePart.Text
            if (existingPart == null) {
                parts.add(MutablePart.Text.from(deltaPart))
            } else if (existingPart.text.isEmpty() && deltaPart.text.isNotEmpty()) {
                // 空快照没有显示位置；第一段正文到达时才确定它的位置。
                parts.removeAt(existingIndex)
                parts.add(
                    MutablePart.Text(
                        text = StringBuilder(deltaPart.text),
                        metadata = mergeGooglePartMetadata(existingPart.metadata, deltaPart.metadata),
                    )
                )
            } else {
                existingPart.appendText(deltaPart.text)
                existingPart.updateMetadata(mergeGooglePartMetadata(existingPart.metadata, deltaPart.metadata))
            }
        } else if (deltaPart.isStandaloneGoogleThoughtSignatureText()) {
            val lastPart = parts.lastOrNull()
            when {
                lastPart is MutablePart.Text && lastPart.metadata.googleThoughtSignature() == null -> {
                    lastPart.updateMetadata(mergeGooglePartMetadata(lastPart.metadata, deltaPart.metadata))
                }

                lastPart is MutablePart.Reasoning &&
                    lastPart.finishedAt == null &&
                    lastPart.metadata.googleThoughtSignature() == null -> {
                    lastPart.updateMetadata(mergeGooglePartMetadata(lastPart.metadata, deltaPart.metadata))
                }

                else -> {
                    parts.add(MutablePart.Text.from(deltaPart))
                }
            }
        } else {
            val existingTextIndex = parts.indexOfLast { part ->
                part is MutablePart.Text &&
                    part.metadata?.containsKey("interactionSteps") != true &&
                    !isStandaloneGoogleThoughtSignatureText(part.text.length, part.metadata)
            }
            val existingTextPart = parts.getOrNull(existingTextIndex) as? MutablePart.Text
            if (existingTextPart != null) {
                existingTextPart.appendText(deltaPart.text)
                existingTextPart.updateMetadata(mergeTextOrImageMetadata(existingTextPart.metadata, deltaPart.metadata))
            } else {
                parts.add(MutablePart.Text.from(deltaPart))
            }
        }
    }

    private fun appendImagePart(deltaPart: UIMessagePart.Image) {
        val firstImageIndex = parts.indexOfFirst { it is MutablePart.Image }
        if (firstImageIndex >= 0) {
            val firstImage = parts[firstImageIndex] as MutablePart.Image
            firstImage.mergeUrl(deltaPart.url)
            firstImage.updateMetadata(mergeTextOrImageMetadata(firstImage.metadata, deltaPart.metadata))
            // Mirror UIMessage.appendChunk behavior if multiple image parts exist.
            for (i in firstImageIndex + 1 until parts.size) {
                val part = parts[i]
                if (part is MutablePart.Image) {
                    part.copyUrlFrom(firstImage)
                    part.updateMetadata(mergeTextOrImageMetadata(part.metadata, deltaPart.metadata))
                }
            }
        } else {
            parts.add(MutablePart.Image.fromNormalized(deltaPart.url, deltaPart.metadata))
        }
    }

    private fun appendAudioPart(deltaPart: UIMessagePart.Audio) {
        val existingIndex = parts.indexOfLast { part ->
            part is MutablePart.Immutable &&
                part.part is UIMessagePart.Audio &&
                part.part.metadata.sharesGoogleInteractionStepWith(deltaPart.metadata)
        }
        if (existingIndex < 0) {
            parts.add(MutablePart.Immutable(deltaPart))
        } else {
            val existing = parts[existingIndex] as MutablePart.Immutable
            parts[existingIndex] = MutablePart.Immutable(
                deltaPart.copy(
                    metadata = mergeGooglePartMetadata(existing.part.metadata, deltaPart.metadata),
                )
            )
        }
    }

    private fun appendReasoningPart(deltaPart: UIMessagePart.Reasoning) {
        val incomingReasoningId = extractReasoningId(deltaPart.metadata)
        val matchingReasoningIndex = if (incomingReasoningId == null) {
            parts.indexOfLast { it is MutablePart.Reasoning }
        } else {
            parts.indexOfLast { part ->
                part is MutablePart.Reasoning &&
                    extractReasoningId(part.metadata) == incomingReasoningId
            }
        }
        val existingReasoningIndex = if (matchingReasoningIndex >= 0 ||
            !isGoogleInteractionsReasoning(deltaPart.metadata)
        ) {
            matchingReasoningIndex
        } else {
            parts.indexOfLast { part ->
                part is MutablePart.Reasoning &&
                    part.reasoning.isEmpty() &&
                    deltaPart.reasoning.isNotEmpty() &&
                    part.metadata.sharesGoogleInteractionStepWith(deltaPart.metadata)
            }
        }
        val existingReasoningPart = parts.getOrNull(existingReasoningIndex) as? MutablePart.Reasoning
        if (existingReasoningPart == null || existingReasoningIndex < 0) {
            parts.add(MutablePart.Reasoning.from(deltaPart))
        } else if (existingReasoningPart.reasoning.isEmpty() &&
            deltaPart.reasoning.isNotEmpty() &&
            isGoogleInteractionsReasoning(deltaPart.metadata)
        ) {
            parts.removeAt(existingReasoningIndex)
            parts.add(
                MutablePart.Reasoning(
                    reasoning = StringBuilder(deltaPart.reasoning),
                    createdAt = deltaPart.createdAt,
                    finishedAt = deltaPart.finishedAt,
                    metadata = mergeGooglePartMetadata(existingReasoningPart.metadata, deltaPart.metadata),
                )
            )
        } else if (
            incomingReasoningId != null &&
            deltaPart.reasoning.isBlank() &&
            existingReasoningPart.finishedAt != null
        ) {
            if (isGoogleInteractionsReasoning(deltaPart.metadata)) {
                existingReasoningPart.markFinished(deltaPart.finishedAt ?: existingReasoningPart.finishedAt)
            }
            existingReasoningPart.updateMetadata(
                mergeGooglePartMetadata(
                    existing = existingReasoningPart.metadata,
                    incoming = deltaPart.metadata,
                )
            )
        } else {
            val existingFinishedAt = existingReasoningPart.finishedAt
            val nextCreatedAt = if (existingFinishedAt != null && !isGoogleInteractionsReasoning(deltaPart.metadata)) {
                val accumulated = existingFinishedAt - existingReasoningPart.createdAt
                Clock.System.now() - accumulated
            } else {
                existingReasoningPart.createdAt
            }
            val nextFinishedAt = if (isGoogleInteractionsReasoning(deltaPart.metadata)) {
                deltaPart.finishedAt ?: existingFinishedAt
            } else {
                null
            }
            existingReasoningPart.appendReasoning(
                delta = deltaPart.reasoning,
                newCreatedAt = nextCreatedAt,
                newFinishedAt = nextFinishedAt,
                newMetadata = mergeGooglePartMetadata(
                    existing = existingReasoningPart.metadata,
                    incoming = deltaPart.metadata,
                ),
            )
        }
    }

    private fun appendWebSearchPart(deltaPart: UIMessagePart.WebSearch) {
        val existingIndexes = mutableListOf<Int>()
        for (i in parts.indices) {
            val part = parts[i]
            if (part is MutablePart.Immutable && part.part is UIMessagePart.WebSearch) {
                val ws = part.part
                if (ws.callId == deltaPart.callId ||
                    ws.metadata.sharesGoogleInteractionStepWith(deltaPart.metadata)
                ) {
                    existingIndexes.add(i)
                }
            }
        }
        val existingIndex = existingIndexes.firstOrNull() ?: -1
        if (existingIndex < 0) {
            for (part in parts) {
                if (part is MutablePart.Reasoning && part.finishedAt == null) {
                    part.markFinished(deltaPart.createdAt)
                }
            }
            parts.add(MutablePart.Immutable(deltaPart))
        } else {
            var merged = (parts[existingIndex] as MutablePart.Immutable).part as UIMessagePart.WebSearch
            for (i in 1 until existingIndexes.size) {
                val duplicate = (parts[existingIndexes[i]] as MutablePart.Immutable).part as UIMessagePart.WebSearch
                merged = merged.merge(duplicate)
            }
            merged = merged.merge(deltaPart)
            parts[existingIndex] = MutablePart.Immutable(merged)
            for (i in existingIndexes.lastIndex downTo 1) {
                parts.removeAt(existingIndexes[i])
            }
        }
    }

    private fun appendToolCallPart(deltaPart: UIMessagePart.ToolCall) {
        val deltaIndex = deltaPart.index
        if (deltaIndex != null) {
            var pos = parts.indexOfLast { part ->
                part is MutablePart.ToolCall && part.index == deltaIndex &&
                    (deltaPart.toolCallId.isBlank() || part.toolCallId.isBlank() ||
                        part.toolCallId == deltaPart.toolCallId)
            }
            if (pos < 0 && deltaPart.toolCallId.isNotBlank()) {
                pos = parts.indexOfLast {
                    it is MutablePart.ToolCall && it.toolCallId == deltaPart.toolCallId
                }
            }
            if (pos < 0 && deltaPart.toolCallId.isBlank() && deltaPart.toolName.isBlank()) {
                var nthToolCall = 0
                var lastToolCallPos = -1
                var ordinalPos = -1
                for (i in parts.indices) {
                    if (parts[i] is MutablePart.ToolCall) {
                        if (nthToolCall == deltaIndex) {
                            ordinalPos = i
                        }
                        nthToolCall++
                        lastToolCallPos = i
                    }
                }
                pos = if (ordinalPos >= 0) ordinalPos else lastToolCallPos
            }
            val existing = parts.getOrNull(pos) as? MutablePart.ToolCall
            val existingComplete = existing != null &&
                deltaPart.toolName.isNotBlank() &&
                existing.toolName.isNotBlank() &&
                isCompleteToolCallArguments(existing.arguments)
            when {
                existing == null -> parts.add(MutablePart.ToolCall.from(deltaPart))
                !existingComplete -> existing.merge(deltaPart)
                isDuplicateCompletedToolCall(
                    existingToolCallId = existing.toolCallId,
                    existingToolName = existing.toolName,
                    existingArguments = existing.arguments,
                    delta = deltaPart,
                ) -> Unit

                else -> parts.add(MutablePart.ToolCall.from(deltaPart))
            }
        } else if (deltaPart.toolCallId.isBlank()) {
            val pos = parts.indexOfLast { it is MutablePart.ToolCall }
            val lastToolCall = parts.getOrNull(pos) as? MutablePart.ToolCall
            if (lastToolCall == null || lastToolCall.toolCallId.isBlank()) {
                parts.add(MutablePart.ToolCall.from(deltaPart))
            } else {
                lastToolCall.merge(deltaPart)
            }
        } else {
            var matched = false
            for (part in parts) {
                if (part is MutablePart.ToolCall && part.toolCallId == deltaPart.toolCallId) {
                    part.merge(deltaPart)
                    matched = true
                }
            }
            if (!matched) {
                parts.add(MutablePart.ToolCall.from(deltaPart))
            }
        }
    }

    private fun appendToolResultPart(deltaPart: UIMessagePart.ToolResult) {
        val existingIndex = parts.indexOfFirst { part ->
            part is MutablePart.Immutable &&
                part.part is UIMessagePart.ToolResult &&
                part.part.toolCallId == deltaPart.toolCallId &&
                part.part.toolName == deltaPart.toolName
        }
        if (existingIndex < 0) {
            parts.add(MutablePart.Immutable(deltaPart.copy()))
        } else {
            val existing = (parts[existingIndex] as MutablePart.Immutable).part as UIMessagePart.ToolResult
            parts[existingIndex] = MutablePart.Immutable(
                deltaPart.copy(
                    metadata = deltaPart.metadata ?: existing.metadata,
                )
            )
        }
    }

    fun visibleChars(): Int {
        var total = 0
        for (part in parts) {
            total += part.visibleChars()
        }
        return total
    }

    fun partStructure(): List<String> {
        val result = ArrayList<String>(parts.size)
        for (part in parts) {
            result.add(part.structureKey())
        }
        return result
    }

    fun toContentText(): String {
        var textPartCount = 0
        var singleText: MutablePart.Text? = null
        for (part in parts) {
            if (part is MutablePart.Text) {
                textPartCount++
                singleText = part
            }
        }
        if (textPartCount == 0) return ""
        if (textPartCount == 1) return singleText!!.text.toString().trim()
        val sb = StringBuilder()
        var first = true
        for (part in parts) {
            if (part is MutablePart.Text) {
                if (!first) sb.append('\n')
                sb.append(part.text)
                first = false
            }
        }
        return sb.toString().trim()
    }

    fun hasUnfinishedReasoning(): Boolean {
        for (part in parts) {
            if (part is MutablePart.Reasoning && part.finishedAt == null) {
                return true
            }
        }
        return false
    }

    fun toUIMessage(): UIMessage {
        val immutableParts = ArrayList<UIMessagePart>(parts.size)
        for (part in parts) {
            immutableParts.add(part.toImmutable())
        }
        return UIMessage(
            id = id,
            role = role,
            parts = immutableParts,
            annotations = annotations.toList(),
            createdAt = createdAt,
            modelId = modelId,
            usage = usage,
            translation = translation,
            generationDurationMs = generationDurationMs,
            speakerAssistantId = speakerAssistantId,
            speakerSeatId = speakerSeatId,
            usedLorebookEntries = usedLorebookEntries,
            usedModes = usedModes,
            usedMemories = usedMemories,
            usedSessionMemories = usedSessionMemories,
            usedMemorySummary = usedMemorySummary,
            contextComposition = contextComposition,
        )
    }

    companion object {
        fun from(message: UIMessage): MutableUIMessage {
            val mutableParts = ArrayList<MutablePart>(message.parts.size)
            for (part in message.parts) {
                mutableParts.add(MutablePart.from(part))
            }
            return MutableUIMessage(
                id = message.id,
                role = message.role,
                parts = mutableParts,
                annotations = message.annotations.toMutableList(),
                createdAt = message.createdAt,
                modelId = message.modelId,
                usage = message.usage,
                translation = message.translation,
                generationDurationMs = message.generationDurationMs,
                speakerAssistantId = message.speakerAssistantId,
                speakerSeatId = message.speakerSeatId,
                usedLorebookEntries = message.usedLorebookEntries,
                usedModes = message.usedModes,
                usedMemories = message.usedMemories,
                usedSessionMemories = message.usedSessionMemories,
                usedMemorySummary = message.usedMemorySummary,
                contextComposition = message.contextComposition,
            )
        }
    }
}

private sealed class MutablePart {
    abstract fun visibleChars(): Int
    abstract fun structureKey(): String
    abstract fun toImmutable(): UIMessagePart

    class Text(
        val text: StringBuilder,
        var metadata: JsonObject?,
        private var cachedImmutable: UIMessagePart.Text? = null,
    ) : MutablePart() {
        fun appendText(delta: String) {
            if (delta.isNotEmpty()) {
                text.append(delta)
                cachedImmutable = null
            }
        }

        fun updateMetadata(newMetadata: JsonObject?) {
            if (metadata != newMetadata) {
                metadata = newMetadata
                cachedImmutable = null
            }
        }

        override fun visibleChars(): Int = text.length
        override fun structureKey(): String = "text"
        override fun toImmutable(): UIMessagePart {
            cachedImmutable?.let { return it }
            return UIMessagePart.Text(
                text = text.toString(),
                metadata = metadata,
            ).also { cachedImmutable = it }
        }

        companion object {
            fun from(part: UIMessagePart.Text) = Text(
                text = StringBuilder(part.text),
                metadata = part.metadata,
                cachedImmutable = part,
            )
        }
    }

    class Reasoning(
        val reasoning: StringBuilder,
        var createdAt: Instant,
        var finishedAt: Instant?,
        var metadata: JsonObject?,
        private var cachedImmutable: UIMessagePart.Reasoning? = null,
    ) : MutablePart() {
        fun markFinished(instant: Instant?) {
            if (finishedAt != instant) {
                finishedAt = instant
                cachedImmutable = null
            }
        }

        fun updateMetadata(newMetadata: JsonObject?) {
            if (metadata != newMetadata) {
                metadata = newMetadata
                cachedImmutable = null
            }
        }

        fun appendReasoning(
            delta: String,
            newCreatedAt: Instant,
            newFinishedAt: Instant?,
            newMetadata: JsonObject?,
        ) {
            if (delta.isNotEmpty()) {
                reasoning.append(delta)
            }
            createdAt = newCreatedAt
            finishedAt = newFinishedAt
            metadata = newMetadata
            cachedImmutable = null
        }

        override fun visibleChars(): Int = reasoning.length
        override fun structureKey(): String = if (finishedAt != null) "reasoning:true" else "reasoning:false"
        override fun toImmutable(): UIMessagePart {
            cachedImmutable?.let { return it }
            return UIMessagePart.Reasoning(
                reasoning = reasoning.toString(),
                createdAt = createdAt,
                finishedAt = finishedAt,
                metadata = metadata,
            ).also { cachedImmutable = it }
        }

        companion object {
            fun from(part: UIMessagePart.Reasoning) = Reasoning(
                reasoning = StringBuilder(part.reasoning),
                createdAt = part.createdAt,
                finishedAt = part.finishedAt,
                metadata = part.metadata,
                cachedImmutable = part,
            )
        }
    }

    class ToolCall(
        var toolCallId: String,
        var toolName: String,
        val arguments: StringBuilder,
        var argumentsHashCode: Int,
        var index: Int?,
        var metadata: JsonObject?,
        private var cachedImmutable: UIMessagePart.ToolCall? = null,
    ) : MutablePart() {
        fun merge(other: UIMessagePart.ToolCall) {
            if (toolCallId.isBlank()) {
                toolCallId = other.toolCallId
            }
            toolName = UIMessagePart.ToolCall.mergeStreamedToolName(toolName, other.toolName)
            appendArguments(other.arguments)
            if (index == null) {
                index = other.index
            }
            metadata = mergeGooglePartMetadata(metadata, other.metadata)
            cachedImmutable = null
        }

        private fun appendArguments(delta: String) {
            when {
                arguments.isBlank() -> {
                    arguments.setLength(0)
                    arguments.append(delta)
                    argumentsHashCode = delta.hashCode()
                }

                delta.isBlank() -> Unit

                arguments.length == 2 && arguments[0] == '{' && arguments[1] == '}' -> {
                    arguments.setLength(0)
                    arguments.append(delta)
                    argumentsHashCode = delta.hashCode()
                }

                else -> {
                    arguments.append(delta)
                    argumentsHashCode = updateStringHashCode(argumentsHashCode, delta)
                }
            }
        }

        override fun visibleChars(): Int = 0
        override fun structureKey(): String =
            "toolCall:$toolCallId:$toolName:$argumentsHashCode:${metadata.hashCode()}"

        override fun toImmutable(): UIMessagePart {
            cachedImmutable?.let { return it }
            return UIMessagePart.ToolCall(
                toolCallId = toolCallId,
                toolName = toolName,
                arguments = arguments.toString(),
                index = index,
                metadata = metadata,
            ).also { cachedImmutable = it }
        }

        companion object {
            fun from(part: UIMessagePart.ToolCall) = ToolCall(
                toolCallId = part.toolCallId,
                toolName = part.toolName,
                arguments = StringBuilder(part.arguments),
                argumentsHashCode = part.arguments.hashCode(),
                index = part.index,
                metadata = part.metadata,
                cachedImmutable = part,
            )
        }
    }

    class Image private constructor(
        private var prefix: String,
        private val payload: StringBuilder,
        private var urlHashCode: Int,
        private var isNormalized: Boolean,
        var metadata: JsonObject?,
        private var cachedImmutable: UIMessagePart.Image? = null,
    ) : MutablePart() {
        fun updateMetadata(newMetadata: JsonObject?) {
            if (metadata != newMetadata) {
                metadata = newMetadata
                cachedImmutable = null
            }
        }

        fun mergeUrl(incomingUrl: String) {
            cachedImmutable = null
            if (!isNormalized) {
                val rawExisting = if (prefix.isEmpty()) payload.toString() else "$prefix$payload"
                setNormalizedUrl(normalizeImageDataUri(rawExisting))
            }
            val normalizedIncoming = normalizeImageDataUri(incomingUrl)
            val incomingPayload = extractBase64Payload(normalizedIncoming)

            if (incomingPayload.isBlank()) {
                return
            }
            if (payload.isBlank()) {
                setNormalizedUrl(normalizedIncoming)
                return
            }
            if (hasEarlyPad(payload)) {
                setNormalizedUrl(normalizedIncoming)
                return
            }
            if (hasEarlyPad(incomingPayload)) {
                return
            }
            if (incomingPayload.contentEqualsSequence(payload)) {
                return
            }
            // Some providers resend full image snapshots during stream updates.
            if (incomingPayload.startsWithSequence(payload)) {
                setNormalizedUrl(normalizedIncoming)
                return
            }
            if (payload.startsWithSequence(incomingPayload)) {
                return
            }
            // If current payload already ended, appending would create invalid base64.
            if (payload.isNotEmpty() && payload[payload.lastIndex] == '=') {
                if (incomingPayload.length > payload.length) {
                    setNormalizedUrl(normalizedIncoming)
                }
                return
            }

            // Append delta directly to StringBuilder in O(delta.length) without copying existing payload.
            if (prefix.isEmpty() || !prefix.endsWith("base64,")) {
                prefix = dataUriPrefix("$prefix$payload")
                urlHashCode = updateStringHashCode(prefix.hashCode(), payload)
            }
            payload.append(incomingPayload)
            urlHashCode = updateStringHashCode(urlHashCode, incomingPayload)
        }

        fun copyUrlFrom(other: Image) {
            prefix = other.prefix
            payload.setLength(0)
            payload.append(other.payload)
            urlHashCode = other.urlHashCode
            isNormalized = other.isNormalized
            cachedImmutable = null
        }

        private fun setNormalizedUrl(normalized: String) {
            isNormalized = true
            cachedImmutable = null
            val base64MarkerIndex = normalized.indexOf("base64,")
            if (normalized.startsWith("data:image") && base64MarkerIndex >= 0) {
                val splitAt = base64MarkerIndex + "base64,".length
                prefix = normalized.substring(0, splitAt)
                payload.setLength(0)
                payload.append(normalized, splitAt, normalized.length)
                urlHashCode = normalized.hashCode()
            } else {
                prefix = normalized
                payload.setLength(0)
                urlHashCode = normalized.hashCode()
            }
        }

        override fun visibleChars(): Int = 0
        override fun structureKey(): String = "image:$urlHashCode"
        override fun toImmutable(): UIMessagePart {
            cachedImmutable?.let { return it }
            val url = when {
                prefix.isEmpty() -> payload.toString()
                payload.isEmpty() -> prefix
                else -> buildString(prefix.length + payload.length) {
                    append(prefix)
                    append(payload)
                }
            }
            return UIMessagePart.Image(
                url = url,
                metadata = metadata,
            ).also { cachedImmutable = it }
        }

        companion object {
            fun fromExisting(part: UIMessagePart.Image): Image {
                return Image(
                    prefix = "",
                    payload = StringBuilder(part.url),
                    urlHashCode = part.url.hashCode(),
                    isNormalized = false,
                    metadata = part.metadata,
                    cachedImmutable = part,
                )
            }

            fun fromNormalized(rawUrl: String, metadata: JsonObject?): Image {
                val normalized = normalizeImageDataUri(rawUrl)
                val image = Image(
                    prefix = "",
                    payload = StringBuilder(),
                    urlHashCode = 0,
                    isNormalized = true,
                    metadata = metadata,
                )
                image.setNormalizedUrl(normalized)
                return image
            }
        }
    }

    class Immutable(val part: UIMessagePart) : MutablePart() {
        override fun visibleChars(): Int = part.streamVisibleChars()
        override fun structureKey(): String = part.streamPartStructureKey()
        override fun toImmutable(): UIMessagePart = part
    }

    companion object {
        fun from(part: UIMessagePart): MutablePart = when (part) {
            is UIMessagePart.Text -> Text.from(part)
            is UIMessagePart.Reasoning -> Reasoning.from(part)
            is UIMessagePart.ToolCall -> ToolCall.from(part)
            is UIMessagePart.Image -> Image.fromExisting(part)
            else -> Immutable(part)
        }
    }
}

private fun updateStringHashCode(currentHash: Int, appended: CharSequence): Int {
    var h = currentHash
    for (i in 0 until appended.length) {
        h = 31 * h + appended[i].code
    }
    return h
}

private fun UIMessagePart.streamVisibleChars(): Int {
    return when (this) {
        is UIMessagePart.Text -> text.length
        is UIMessagePart.Reasoning -> reasoning.length
        is UIMessagePart.Thinking -> thinking.length
        is UIMessagePart.WebSearch -> queries.sumOf(String::length) +
            (url?.length ?: 0) + (pattern?.length ?: 0) +
            sources.sumOf { it.title.length + it.url.length }
        else -> 0
    }
}

private fun UIMessagePart.streamPartStructureKey(): String {
    return when (this) {
        is UIMessagePart.Text -> "text"
        is UIMessagePart.Reasoning -> "reasoning:${finishedAt != null}"
        is UIMessagePart.Thinking -> "thinking:${finishedAt != null}"
        is UIMessagePart.WebSearch ->
            "webSearch:$callId:$status:$action:${queries.hashCode()}:${url.hashCode()}:${pattern.hashCode()}:${sources.hashCode()}:${finishedAt != null}"
        is UIMessagePart.Image -> "image:${url.hashCode()}"
        is UIMessagePart.Video -> "video:${url.hashCode()}"
        is UIMessagePart.Audio -> "audio:${url.hashCode()}"
        is UIMessagePart.Document -> "document:${url.hashCode()}:$fileName:$mime"
        is UIMessagePart.ToolCall ->
            "toolCall:$toolCallId:$toolName:${arguments.hashCode()}:${metadata.hashCode()}"
        is UIMessagePart.ToolApproval ->
            "toolApproval:$toolCallId:$toolName:$state:${metadata.hashCode()}"
        is UIMessagePart.AskUser ->
            "askUser:$toolCallId:$state:${question.hashCode()}:${options.hashCode()}:${questions.hashCode()}:${answer.hashCode()}:${answers.hashCode()}:${metadata.hashCode()}"
        is UIMessagePart.ToolResult ->
            "toolResult:$toolCallId:$toolName:${content.hashCode()}:${arguments.hashCode()}:${metadata.hashCode()}"
        else -> this::class.simpleName.orEmpty()
    }
}
