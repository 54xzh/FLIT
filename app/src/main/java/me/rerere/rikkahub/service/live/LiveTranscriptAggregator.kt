package me.rerere.rikkahub.service.live

import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.providers.google.live.GeminiLiveEvent
import kotlin.uuid.Uuid

/** The same ID follows a spoken turn from its first draft into the saved chat. */
data class LiveTranscriptTurn(
    val role: MessageRole,
    val text: String,
    val interrupted: Boolean = false,
    val id: Uuid = Uuid.random(),
)

/**
 * Live subtitle snapshot of currently accumulating (not yet finalized) user and assistant text.
 */
data class LiveTranscriptSnapshot(
    val liveUserTranscript: String = "",
    val liveAssistantTranscript: String = "",
    val drafts: List<LiveTranscriptTurn> = emptyList(),
)

/**
 * Pure, thread-safe state machine accumulating streaming `InputTranscription` and
 * `OutputTranscription` deltas into live subtitles and ordered [LiveTranscriptTurn] items.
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
    private var userId = Uuid.random()
    private var assistantId = Uuid.random()
    private val userBuffer = StringBuilder()
    private val assistantBuffer = StringBuilder()
    private val assistantTextFallbackBuffer = StringBuilder()
    private var hasOutputTranscriptionInTurn: Boolean = false

    private class Transcript(val role: MessageRole) {
        val id = Uuid.random()
        val text = StringBuilder()
        var interim = ""
        var finished = false
        var interrupted = false
    }

    // Keep start order when one speaker interjects and finishes before the other.
    private val transcripts = linkedMapOf<String, Transcript>()

    fun onTranscript(event: GeminiLiveEvent.Transcript): List<LiveTranscriptTurn> = synchronized(lock) {
        val stream = transcripts[event.id] ?: run {
            val role = event.role ?: return@synchronized emptyList()
            Transcript(role).also { transcripts[event.id] = it }
        }
        if (stream.finished) return@synchronized emptyList()
        // Interim hypotheses replace one another. Only confirmed text may enter history.
        stream.interim = if (event.interim) event.text else ""
        if (!event.interim) stream.text.appendTranscript(event.text)
        stream.finished = event.finished
        if (event.finished) drainTranscriptsLocked() else emptyList()
    }

    private fun StringBuilder.appendTranscript(text: String) {
        if (cleanChineseSpaces) appendWithChineseSpacing(text) else append(text)
    }

    // Live 1 can begin transcribing the next user utterance before the interruption arrives.
    fun interruptModelTranscripts(): List<LiveTranscriptTurn> = synchronized(lock) {
        for (stream in transcripts.values) {
            if (stream.role == MessageRole.ASSISTANT && !stream.finished) {
                stream.interim = ""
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
                add(LiveTranscriptTurn(stream.role, text, stream.interrupted || partial, stream.id))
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
    fun finalizePendingUserTurn(): LiveTranscriptTurn? = synchronized(lock) {
        if (userBuffer.isEmpty()) return@synchronized null
        val userText = userBuffer.toString().trim()
        val id = userId
        userId = Uuid.random()
        userBuffer.setLength(0)
        if (userText.isEmpty()) {
            null
        } else {
            LiveTranscriptTurn(
                role = MessageRole.USER,
                id = id,
                text = userText,
                interrupted = false,
            )
        }
    }

    /**
     * Finalizes the current turn on `GeminiLiveEvent.TurnComplete` (user first, then assistant).
     */
    fun onTurnComplete(): List<LiveTranscriptTurn> = synchronized(lock) {
        finalizeLocked(assistantInterrupted = false)
    }

    /**
     * Finalizes the current turn on barge-in (`GeminiLiveEvent.Interrupted`).
     * Any spoken assistant text accumulated so far is preserved with `interrupted = true`.
     */
    fun onInterrupted(): List<LiveTranscriptTurn> = synchronized(lock) {
        finalizeLocked(assistantInterrupted = true)
    }

    /**
     * Flushes any trailing un-finalized user/assistant utterances on session teardown so no
     * spoken content is lost.
     */
    fun flushAll(): List<LiveTranscriptTurn> = synchronized(lock) {
        finalizeLocked(assistantInterrupted = false)
    }

    fun snapshot(): LiveTranscriptSnapshot = synchronized(lock) {
        snapshotLocked()
    }

    fun reset() = synchronized(lock) {
        clearBuffersLocked()
    }

    private fun finalizeLocked(assistantInterrupted: Boolean): List<LiveTranscriptTurn> {
        val finalized = ArrayList<LiveTranscriptTurn>(2)

        val userText = userBuffer.toString().trim()
        if (userText.isNotEmpty()) {
            finalized.add(
                LiveTranscriptTurn(
                    role = MessageRole.USER,
                    id = userId,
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
                LiveTranscriptTurn(
                    role = MessageRole.ASSISTANT,
                    id = assistantId,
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
        userId = Uuid.random()
        assistantId = Uuid.random()
        userBuffer.setLength(0)
        assistantBuffer.setLength(0)
        assistantTextFallbackBuffer.setLength(0)
        hasOutputTranscriptionInTurn = false
    }

    private fun snapshotLocked(): LiveTranscriptSnapshot {
        if (transcripts.isNotEmpty()) {
            // A finished interjection still belongs on screen while the earlier speaker continues.
            val drafts = transcripts.values.mapNotNull { stream ->
                val text = if (stream.interim.isEmpty()) stream.text.toString() else buildString {
                    append(stream.text)
                    appendTranscript(stream.interim)
                }
                text.trim().takeIf { it.isNotEmpty() }?.let { LiveTranscriptTurn(stream.role, it, id = stream.id) }
            }
            fun latest(role: MessageRole) = drafts.lastOrNull { it.role == role }?.text.orEmpty()
            return LiveTranscriptSnapshot(latest(MessageRole.USER), latest(MessageRole.ASSISTANT), drafts)
        }
        val assistantLive = if (hasOutputTranscriptionInTurn) {
            assistantBuffer.toString().trim()
        } else {
            assistantTextFallbackBuffer.toString().trim()
        }
        val userLive = userBuffer.toString().trim()
        val drafts = buildList {
            if (userLive.isNotEmpty()) add(LiveTranscriptTurn(MessageRole.USER, userLive, id = userId))
            if (assistantLive.isNotEmpty()) add(LiveTranscriptTurn(MessageRole.ASSISTANT, assistantLive, id = assistantId))
        }
        return LiveTranscriptSnapshot(userLive, assistantLive, drafts)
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
