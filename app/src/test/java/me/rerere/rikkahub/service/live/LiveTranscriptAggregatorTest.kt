package me.rerere.rikkahub.service.live

import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.providers.google.live.GeminiLiveEvent.Transcript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTranscriptAggregatorTest {

    @Test
    fun `Duplex cleans Chinese spaces across chunks without rewriting punctuation`() {
        val aggregator = LiveTranscriptAggregator(cleanChineseSpaces = true)
        val raw = "我 这边 看不到 具体 时间 呢, 你 看 一眼 手机 或者 电脑 就 知道了. 现在 是 几点 了 呀, 你 在忙 着 什么 事 呢?"
        val expected = "我这边看不到具体时间呢,你看一眼手机或者电脑就知道了.现在是几点了呀,你在忙着什么事呢?"
        aggregator.onTranscript(Transcript("m", MessageRole.ASSISTANT, "", false))
        for (char in raw) aggregator.onTranscript(Transcript("m", null, char.toString(), false))
        assertEquals(expected, aggregator.snapshot().liveAssistantTranscript)
        assertEquals(expected, aggregator.onTranscript(Transcript("m", null, "", true)).single().text)
    }

    @Test
    fun `Duplex preserves mixed text and line breaks when flushing unfinished transcripts`() {
        val aggregator = LiveTranscriptAggregator(cleanChineseSpaces = true)
        val raw = "請　問   你 用 Gemini Live 1 嗎 ？ 好 的\nHello, 世界 你好 123 45"
        val expected = "請問你用 Gemini Live 1 嗎？好的\nHello, 世界你好 123 45"
        aggregator.onTranscript(Transcript("u", MessageRole.USER, raw, false))
        assertEquals(expected, aggregator.snapshot().liveUserTranscript)
        assertEquals(expected, aggregator.flushAll().single().text)
    }

    @Test
    fun `Live 1 interruption keeps the next user transcript open`() {
        val aggregator = LiveTranscriptAggregator()
        aggregator.onTranscript(Transcript("m", MessageRole.ASSISTANT, "First", false))
        aggregator.onTranscript(Transcript("u", MessageRole.USER, "Wait", false))
        assertEquals(
            listOf(FinalizedLiveTurn(MessageRole.ASSISTANT, "First", interrupted = true)),
            aggregator.interruptModelTranscripts(),
        )
        assertTrue(aggregator.onTranscript(Transcript("m", null, "", true)).isEmpty())
        assertEquals("Wait", aggregator.snapshot().liveUserTranscript)
        assertEquals(
            listOf(FinalizedLiveTurn(MessageRole.USER, "Wait a moment")),
            aggregator.onTranscript(Transcript("u", null, " a moment", true)),
        )
        assertTrue(aggregator.flushAll().isEmpty())
    }

    @Test
    fun `accumulates streaming deltas and finalizes user before assistant on turnComplete without duplicates`() {
        val aggregator = LiveTranscriptAggregator()

        val s1 = aggregator.onInputTranscription("Hello", finished = false)
        assertEquals("Hello", s1.liveUserTranscript)
        assertEquals("", s1.liveAssistantTranscript)

        val s2 = aggregator.onInputTranscription(" Gemini", finished = true)
        assertEquals("Hello Gemini", s2.liveUserTranscript)

        val s3 = aggregator.onOutputTranscription("Hi", finished = false)
        assertEquals("Hello Gemini", s3.liveUserTranscript)
        assertEquals("Hi", s3.liveAssistantTranscript)

        val s4 = aggregator.onOutputTranscription(" there!", finished = true)
        assertEquals("Hi there!", s4.liveAssistantTranscript)

        val finalized = aggregator.onTurnComplete()
        assertEquals(2, finalized.size)
        assertEquals(FinalizedLiveTurn(MessageRole.USER, "Hello Gemini", interrupted = false), finalized[0])
        assertEquals(FinalizedLiveTurn(MessageRole.ASSISTANT, "Hi there!", interrupted = false), finalized[1])

        // Buffers must be empty after finalization
        val after = aggregator.snapshot()
        assertEquals("", after.liveUserTranscript)
        assertEquals("", after.liveAssistantTranscript)

        // Repeated turnComplete or flushAll must never emit duplicates
        assertTrue(aggregator.onTurnComplete().isEmpty())
        assertTrue(aggregator.flushAll().isEmpty())
    }

    @Test
    fun `onInterrupted preserves partial assistant utterance with interrupted flag`() {
        val aggregator = LiveTranscriptAggregator()

        aggregator.onInputTranscription("Tell me a long story")
        aggregator.onOutputTranscription("Once upon a time, in a galaxy")

        val finalized = aggregator.onInterrupted()
        assertEquals(2, finalized.size)
        assertEquals(MessageRole.USER, finalized[0].role)
        assertEquals("Tell me a long story", finalized[0].text)
        assertFalse(finalized[0].interrupted)

        assertEquals(MessageRole.ASSISTANT, finalized[1].role)
        assertEquals("Once upon a time, in a galaxy", finalized[1].text)
        assertTrue(finalized[1].interrupted)

        assertEquals(LiveTranscriptSnapshot(), aggregator.snapshot())
    }

    @Test
    fun `flushAll preserves trailing utterances on session end and skips blank turns`() {
        val aggregator = LiveTranscriptAggregator()

        aggregator.onInputTranscription("   \n\t ")
        aggregator.onOutputTranscription("  ")
        assertTrue(aggregator.onTurnComplete().isEmpty())

        aggregator.onInputTranscription("Trailing question before hangup")
        val flushed = aggregator.flushAll()
        assertEquals(
            listOf(FinalizedLiveTurn(MessageRole.USER, "Trailing question before hangup", interrupted = false)),
            flushed,
        )
        assertTrue(aggregator.flushAll().isEmpty())
    }

    @Test
    fun `textDelta fallback is used only when no outputTranscription is received`() {
        val aggregator = LiveTranscriptAggregator()

        aggregator.onTextDeltaFallback("Fallback reply")
        assertEquals("Fallback reply", aggregator.snapshot().liveAssistantTranscript)
        val fallbackTurns = aggregator.onTurnComplete()
        assertEquals(
            listOf(FinalizedLiveTurn(MessageRole.ASSISTANT, "Fallback reply", interrupted = false)),
            fallbackTurns,
        )

        // When outputTranscription arrives in the same turn, fallback text is ignored (no duplication)
        aggregator.onTextDeltaFallback("Should be shadowed")
        aggregator.onOutputTranscription("Authoritative spoken transcript")
        assertEquals("Authoritative spoken transcript", aggregator.snapshot().liveAssistantTranscript)
        val spokenTurns = aggregator.onTurnComplete()
        assertEquals(
            listOf(FinalizedLiveTurn(MessageRole.ASSISTANT, "Authoritative spoken transcript", interrupted = false)),
            spokenTurns,
        )
    }

    @Test
    fun `finalizePendingUserTurn commits user turn immediately and prevents duplicates on turnComplete or interrupted`() {
        val aggregator = LiveTranscriptAggregator()

        // Blank or empty buffer returns null
        assertNull(aggregator.finalizePendingUserTurn())
        aggregator.onInputTranscription("   \n\t ")
        assertNull(aggregator.finalizePendingUserTurn())

        // Non-blank user buffer is finalized atomically and cleared
        aggregator.onInputTranscription("Hey Gemini")
        aggregator.onInputTranscription(", summarize this.")
        val committedUser = aggregator.finalizePendingUserTurn()
        assertEquals(
            FinalizedLiveTurn(MessageRole.USER, "Hey Gemini, summarize this.", interrupted = false),
            committedUser,
        )
        assertEquals("", aggregator.snapshot().liveUserTranscript)
        assertNull(aggregator.finalizePendingUserTurn())

        // Assistant response arrives and completes -> only assistant turn is emitted
        aggregator.onOutputTranscription("Sure thing!")
        val onComplete = aggregator.onTurnComplete()
        assertEquals(
            listOf(FinalizedLiveTurn(MessageRole.ASSISTANT, "Sure thing!", interrupted = false)),
            onComplete,
        )

        // Same guarantee on barge-in (onInterrupted)
        aggregator.onInputTranscription("Tell me more")
        val committedUser2 = aggregator.finalizePendingUserTurn()
        assertEquals(FinalizedLiveTurn(MessageRole.USER, "Tell me more", interrupted = false), committedUser2)
        aggregator.onOutputTranscription("Here is part one")
        val onBargeIn = aggregator.onInterrupted()
        assertEquals(
            listOf(FinalizedLiveTurn(MessageRole.ASSISTANT, "Here is part one", interrupted = true)),
            onBargeIn,
        )
        assertTrue(aggregator.flushAll().isEmpty())
    }
}
