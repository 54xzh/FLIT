package me.rerere.rikkahub.service

import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.KeepAliveMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatServiceFinishReasonTest {

    @Test
    fun `updateLatestFinishReasons keeps non empty mid stream reasons and authoritatively resets on step finish`() {
        val afterStep0Finish = updateLatestFinishReasons(
            current = emptySet(),
            incoming = setOf("pause_turn"),
            isStepFinished = true,
        )
        assertEquals(setOf("pause_turn"), afterStep0Finish)

        val duringStep1Streaming = updateLatestFinishReasons(
            current = afterStep0Finish,
            incoming = emptySet(),
            isStepFinished = false,
        )
        assertEquals(setOf("pause_turn"), duringStep1Streaming)

        // Step 1 finishes without emitting a finish reason — stale pause_turn must not leak
        val afterStep1EmptyFinish = updateLatestFinishReasons(
            current = duringStep1Streaming,
            incoming = emptySet(),
            isStepFinished = true,
        )
        assertEquals(emptySet<String>(), afterStep1EmptyFinish)

        val afterStep1Stop = updateLatestFinishReasons(
            current = setOf("MAX_TOKENS"),
            incoming = setOf("STOP"),
            isStepFinished = true,
        )
        assertEquals(setOf("STOP"), afterStep1Stop)
    }

    @Test
    fun `shouldAutoContinueForFinishReasons matches truncation reasons only`() {
        listOf(
            "length",
            "MAX_TOKENS",
            "max_output_tokens",
            "max_tokens_exceeded",
            "token_limit_reached",
            "incomplete",
        ).forEach { reason ->
            assertTrue("Expected auto-continue for $reason", shouldAutoContinueForFinishReasons(setOf(reason)))
        }

        listOf(
            "STOP",
            "pause_turn",
            "MALFORMED_FUNCTION_CALL",
            "UNEXPECTED_TOOL_CALL",
            "SAFETY",
            "RECITATION",
            "PROHIBITED_CONTENT",
        ).forEach { reason ->
            assertFalse("Did not expect auto-continue for $reason", shouldAutoContinueForFinishReasons(setOf(reason)))
        }
    }

    @Test
    fun `shouldAutoResumeForPauseTurn matches pause_turn only`() {
        assertTrue(shouldAutoResumeForPauseTurn(setOf("pause_turn")))
        assertTrue(shouldAutoResumeForPauseTurn(setOf(" PAUSE_TURN ")))
        assertFalse(shouldAutoResumeForPauseTurn(emptySet()))
        assertFalse(shouldAutoResumeForPauseTurn(setOf("STOP")))
        assertFalse(shouldAutoResumeForPauseTurn(setOf("MAX_TOKENS")))
        assertFalse(shouldAutoResumeForPauseTurn(setOf("MALFORMED_FUNCTION_CALL")))
        assertFalse(shouldAutoResumeForPauseTurn(setOf("SAFETY")))
    }

    @Test
    fun `shouldUseKeepAliveDuringGeneration enables foreground service for both live update and compatibility modes`() {
        assertFalse(
            shouldUseKeepAliveDuringGeneration(
                DisplaySetting(
                    enableNotificationOnMessageGeneration = false,
                    enableLiveUpdate = false,
                    enableKeepAliveNotification = false,
                    keepAliveMode = KeepAliveMode.ALWAYS,
                )
            )
        )
        assertTrue(
            shouldUseKeepAliveDuringGeneration(
                DisplaySetting(
                    enableNotificationOnMessageGeneration = true,
                    enableLiveUpdate = true,
                    enableKeepAliveNotification = false,
                    keepAliveMode = KeepAliveMode.ALWAYS,
                )
            )
        )
        assertTrue(
            shouldUseKeepAliveDuringGeneration(
                DisplaySetting(
                    enableNotificationOnMessageGeneration = true,
                    enableLiveUpdate = false,
                    enableKeepAliveNotification = true,
                    keepAliveMode = KeepAliveMode.GENERATION,
                )
            )
        )
    }
}
