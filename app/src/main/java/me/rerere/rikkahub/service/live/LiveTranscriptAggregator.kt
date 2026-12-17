package me.rerere.rikkahub.service.live

import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.providers.google.live.GeminiLiveEvent

/**
 * A completed conversational turn extracted from streaming Gemini Live transcriptions,
 * ready to be persisted into a [me.rerere.rikkahub.data.model.Conversation].
 */
data class FinalizedLiveTurn(
    val role: MessageRole,
    val text: String,
    val interrupted: Boolean = false,
)

/**
 * Live subtitle snapshot of currently accumulating (not yet finalized) user and assistant text.
 */
data class LiveTranscriptSnapshot(
    val liveUserTranscript: String = "",
    val liveAssistantTranscript: String = "",
)

/**
 * Pure, thread-safe state machine accumulating streaming `InputTranscription` and
 * `OutputTranscription` deltas into live subtitles and ordered [FinalizedLiveTurn] items.
 *
 * Guarantees:
 * - User utterance is finalized before assistant utterance on [onTurnComplete], [onInterrupted], and [flushAll].
 * - On [onInterrupted], partial spoken assistant text is preserved cleanly (`interrupted = true`).
 * - Blank or whitespace-only turns are never emitted.
 * - Buffers are cleared upon finalization so duplicate turns are never emitted on repeated
 *   completion/flush calls.
 */
class LiveTranscriptAggregator(private val cleanChineseSpaces: Boolean = false) {
    private val lock = Any()
    private val userBuffer = StringBuilder()
    private val assistantBuffer = StringBuilder()
    private val assistantTextFallbackBuffer = StringBuilder()
    private var hasOutputTranscriptionInTurn: Boolean = false

    private class Transcript(val role: MessageRole) {
        val text = StringBuilder()
        var finished = false
        var interrupted = false
    }

    // Keep start order when one speaker interjects and finishes before the other.
    private val transcripts = linkedMapOf<String, Transcript>()

    fun onTranscript(event: GeminiLiveEvent.Transcript): List<FinalizedLiveTurn> = synchronized(lock) {
        val stream = transcripts[event.id] ?: run {
            val role = event.role ?: return@synchronized emptyList()
            Transcript(role).also { transcripts[event.id] = it }
        }
        if (stream.finished) return@synchronized emptyList()
        if (cleanChineseSpaces) {
            stream.text.appendWithChineseSpacing(event.text)
        } else {
            stream.text.append(event.text)
        }
        stream.finished = event.finished
        if (event.finished) drainTranscriptsLocked() else emptyList()
    }

    // Live 1 can begin transcribing the next user utterance before the interruption arrives.
    fun interruptModelTranscripts(): List<FinalizedLiveTurn> = synchronized(lock) {
        for (stream in transcripts.values) {
            if (stream.role == MessageRole.ASSISTANT && !stream.finished) {
                stream.interrupted = true
                stream.finished = true
            }
        }
        drainTranscriptsLocked()
    }

    private fun drainTranscriptsLocked(flush: Boolean = false, interrupted: Boolean = false) = buildList {
        val iterator = transcripts.values.iterator()
        while (iterator.hasNext()) {
            val stream = iterator.next()
            if (!stream.finished && !flush) break
            val text = stream.text.toString().trim()
            if (text.isNotEmpty()) {
                val partial = interrupted && !stream.finished && stream.role == MessageRole.ASSISTANT
                add(FinalizedLiveTurn(stream.role, text, stream.interrupted || partial))
            }
            iterator.remove()
        }
    }

    fun onInputTranscription(text: String, finished: Boolean = false): LiveTranscriptSnapshot = synchronized(lock) {
        if (text.isNotEmpty()) {
            userBuffer.append(text)
        }
        snapshotLocked()
    }

    fun onOutputTranscription(text: String, finished: Boolean = false): LiveTranscriptSnapshot = synchronized(lock) {
        if (text.isNotEmpty()) {
            hasOutputTranscriptionInTurn = true
            assistantBuffer.append(text)
        }
        snapshotLocked()
    }

    /**
     * Optional fallback for non-thought `TextDelta` frames if a Live configuration returns text
     * without `outputTranscription`. Ignored once any `outputTranscription` delta is seen for the turn.
     */
    fun onTextDeltaFallback(text: String): LiveTranscriptSnapshot = synchronized(lock) {
        if (text.isNotEmpty() && !hasOutputTranscriptionInTurn) {
            assistantTextFallbackBuffer.append(text)
        }
        snapshotLocked()
    }

    /**
     * Finalizes and clears any uncommitted non-blank user utterance so it can be persisted into
     * the conversation immediately as soon as the model begins replying (e.g. on first `AudioChunk`
     * or `OutputTranscription`).
     *
     * Clears `userBuffer` atomically so subsequent [onTurnComplete], [onInterrupted], or [flushAll]
     * calls never emit a duplicate user turn.
     */
    fun finalizePendingUserTurn(): FinalizedLiveTurn? = synchronized(lock) {
        if (userBuffer.isEmpty()) return@synchronized null
        val userText = userBuffer.toString().trim()
        userBuffer.setLength(0)
        if (userText.isEmpty()) {
            null
        } else {
            FinalizedLiveTurn(
                role = MessageRole.USER,
                text = userText,
                interrupted = false,
            )
        }
    }

    /**
     * Finalizes the current turn on `GeminiLiveEvent.TurnComplete` (user first, then assistant).
     */
    fun onTurnComplete(): List<FinalizedLiveTurn> = synchronized(lock) {
        finalizeLocked(assistantInterrupted = false)
    }

    /**
     * Finalizes the current turn on barge-in (`GeminiLiveEvent.Interrupted`).
     * Any spoken assistant text accumulated so far is preserved with `interrupted = true`.
     */
    fun onInterrupted(): List<FinalizedLiveTurn> = synchronized(lock) {
        finalizeLocked(assistantInterrupted = true)
    }

    /**
     * Flushes any trailing un-finalized user/assistant utterances on session teardown so no
     * spoken content is lost.
     */
    fun flushAll(): List<FinalizedLiveTurn> = synchronized(lock) {
        finalizeLocked(assistantInterrupted = false)
    }

    fun snapshot(): LiveTranscriptSnapshot = synchronized(lock) {
        snapshotLocked()
    }

    fun reset() = synchronized(lock) {
        clearBuffersLocked()
    }

    private fun finalizeLocked(assistantInterrupted: Boolean): List<FinalizedLiveTurn> {
        val finalized = ArrayList<FinalizedLiveTurn>(2)

        val userText = userBuffer.toString().trim()
        if (userText.isNotEmpty()) {
            finalized.add(
                FinalizedLiveTurn(
                    role = MessageRole.USER,
                    text = userText,
                    interrupted = false,
                )
            )
        }

        val effectiveAssistantRaw = if (hasOutputTranscriptionInTurn) {
            assistantBuffer.toString()
        } else {
            assistantTextFallbackBuffer.toString()
        }
        val assistantText = effectiveAssistantRaw.trim()
        if (assistantText.isNotEmpty()) {
            finalized.add(
                FinalizedLiveTurn(
                    role = MessageRole.ASSISTANT,
                    text = assistantText,
                    interrupted = assistantInterrupted,
                )
            )
        }

        finalized += drainTranscriptsLocked(flush = true, interrupted = assistantInterrupted)
        clearBuffersLocked()
        return finalized
    }

    private fun clearBuffersLocked() {
        transcripts.clear()
        userBuffer.setLength(0)
        assistantBuffer.setLength(0)
        assistantTextFallbackBuffer.setLength(0)
        hasOutputTranscriptionInTurn = false
    }

    private fun snapshotLocked(): LiveTranscriptSnapshot {
        if (transcripts.isNotEmpty()) {
            fun latest(role: MessageRole) = transcripts.values.lastOrNull { it.role == role && !it.finished }
                ?.text?.toString()?.trim().orEmpty()
            return LiveTranscriptSnapshot(latest(MessageRole.USER), latest(MessageRole.ASSISTANT))
        }
        val assistantLive = if (hasOutputTranscriptionInTurn) {
            assistantBuffer.toString().trim()
        } else {
            assistantTextFallbackBuffer.toString().trim()
        }
        return LiveTranscriptSnapshot(
            liveUserTranscript = userBuffer.toString().trim(),
            liveAssistantTranscript = assistantLive,
        )
    }
}

// A run of spaces can span several deltas. Decide what to keep only when the next
// character arrives, so subtitles, saved messages and reconnect history agree.
private fun StringBuilder.appendWithChineseSpacing(delta: String) {
    delta.forEachIndexed { index, next ->
        if (!next.isWordSpace() && lastOrNull()?.isWordSpace() == true) {
            var start = length - 1
            while (start > 0 && this[start - 1].isWordSpace()) start--
            if (start > 0 && shouldJoinChinese(start, delta, index)) setLength(start)
        }
        append(next)
    }
}

private fun StringBuilder.shouldJoinChinese(start: Int, delta: String, index: Int): Boolean {
    val rightHan = Character.isIdeographic(delta.codePointAt(index))
    if (Character.isIdeographic(codePointBefore(start))) {
        return rightHan || delta[index] in SENTENCE_PUNCTUATION
    }
    return rightHan && start >= 2 && this[start - 1] in SENTENCE_PUNCTUATION &&
        Character.isIdeographic(codePointBefore(start - 1))
}

private const val SENTENCE_PUNCTUATION = "，。！？、；：,.!?;:"

private fun Char.isWordSpace() = this == ' ' || this == '\u3000' || this == '\u00A0'
