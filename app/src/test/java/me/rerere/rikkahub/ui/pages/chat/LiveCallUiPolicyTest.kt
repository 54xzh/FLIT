package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.service.live.LiveCallStatus
import me.rerere.rikkahub.service.live.LiveSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class LiveCallUiPolicyTest {

    @Test
    fun `formatLiveCallDuration formats seconds, minutes, and hours consistently`() {
        assertEquals("00:00", formatLiveCallDuration(-5_000L))
        assertEquals("00:00", formatLiveCallDuration(0L))
        assertEquals("00:09", formatLiveCallDuration(9_500L))
        assertEquals("01:05", formatLiveCallDuration(65_000L))
        assertEquals("59:59", formatLiveCallDuration(3_599_000L))
        assertEquals("1:00:00", formatLiveCallDuration(3_600_000L))
        assertEquals("2:05:09", formatLiveCallDuration(7_509_000L))
    }

    @Test
    fun `resolveLiveCallOverlayMode follows full-screen, chat-switch, and cross-conversation rules`() {
        val convA = Uuid.random()
        val convB = Uuid.random()

        assertEquals(
            LiveCallOverlayMode.Hidden,
            resolveLiveCallOverlayMode(LiveCallStatus.Idle, convA, convA, null),
        )
        assertEquals(
            LiveCallOverlayMode.FullScreen,
            resolveLiveCallOverlayMode(LiveCallStatus.Active, convA, convA, null),
        )
        assertEquals(
            LiveCallOverlayMode.CompactBar,
            resolveLiveCallOverlayMode(LiveCallStatus.Active, convA, convA, false),
        )
        assertEquals(
            LiveCallOverlayMode.CompactBar,
            resolveLiveCallOverlayMode(LiveCallStatus.Active, convA, convB, null),
        )
        assertEquals(
            LiveCallOverlayMode.FullScreen,
            resolveLiveCallOverlayMode(LiveCallStatus.Active, convA, convB, true),
        )
        assertEquals(
            LiveCallOverlayMode.FullScreen,
            resolveLiveCallOverlayMode(LiveCallStatus.Error, convA, convA, false),
        )
        assertEquals(
            LiveCallOverlayMode.Hidden,
            resolveLiveCallOverlayMode(LiveCallStatus.Error, convA, convB, null),
        )
    }

    @Test
    fun `resolveLiveVisualizerPhase distinguishes connecting muted listening and assistant speaking`() {
        assertEquals(
            LiveVisualizerPhase.Connecting,
            resolveLiveVisualizerPhase(LiveSessionState(status = LiveCallStatus.Connecting)),
        )
        assertEquals(
            LiveVisualizerPhase.Error,
            resolveLiveVisualizerPhase(LiveSessionState(status = LiveCallStatus.Error)),
        )
        assertEquals(
            LiveVisualizerPhase.Muted,
            resolveLiveVisualizerPhase(
                LiveSessionState(
                    status = LiveCallStatus.Active,
                    isMuted = true,
                    inputLevel = 0.4f,
                    outputLevel = 0f,
                )
            ),
        )
        assertEquals(
            LiveVisualizerPhase.AssistantSpeaking,
            resolveLiveVisualizerPhase(
                LiveSessionState(
                    status = LiveCallStatus.Active,
                    isMuted = true,
                    inputLevel = 0f,
                    outputLevel = 0.25f,
                )
            ),
        )
        assertEquals(
            LiveVisualizerPhase.Listening,
            resolveLiveVisualizerPhase(
                LiveSessionState(
                    status = LiveCallStatus.Active,
                    isMuted = false,
                    inputLevel = 0.35f,
                    outputLevel = 0.02f,
                )
            ),
        )
    }

    @Test
    fun `resolveLiveAvatarScaleMetrics maps audio levels, mute, connecting pulse, and invalid values safely`() {
        // Idle / Ending stay calm at 1.0f
        val idle = resolveLiveAvatarScaleMetrics(LiveSessionState(status = LiveCallStatus.Idle))
        assertEquals(1.0f, idle.avatarScale, 0.0001f)
        assertEquals(1.0f, idle.outerHaloScale, 0.0001f)

        // Active below noise floor remains at 1.0f
        val quiet = resolveLiveAvatarScaleMetrics(
            LiveSessionState(
                status = LiveCallStatus.Active,
                inputLevel = 0.01f,
                outputLevel = 0.015f,
            )
        )
        assertEquals(0f, quiet.activeEnergy, 0.0001f)
        assertEquals(1.0f, quiet.avatarScale, 0.0001f)
        assertEquals(1.0f, quiet.outerHaloScale, 0.0001f)

        // Peak AI speech expands avatar to ~1.22f and outer halo to ~1.42f
        val peakAi = resolveLiveAvatarScaleMetrics(
            LiveSessionState(
                status = LiveCallStatus.Active,
                outputLevel = 1.0f,
                inputLevel = 0f,
            )
        )
        assertEquals(1.22f, peakAi.avatarScale, 0.001f)
        assertEquals(1.30f, peakAi.innerHaloScale, 0.001f)
        assertEquals(1.42f, peakAi.outerHaloScale, 0.001f)

        // Mid-level user speech expands avatar smoothly between 1.0f and 1.22f
        val userSpeaking = resolveLiveAvatarScaleMetrics(
            LiveSessionState(
                status = LiveCallStatus.Active,
                isMuted = false,
                inputLevel = 0.45f,
                outputLevel = 0f,
            )
        )
        assertTrue(userSpeaking.avatarScale > 1.05f && userSpeaking.avatarScale < 1.22f)
        assertTrue(userSpeaking.outerHaloScale > userSpeaking.innerHaloScale)
        assertTrue(userSpeaking.innerHaloScale > userSpeaking.avatarScale)

        // Muted suppresses mic input when assistant is silent
        val mutedSilent = resolveLiveAvatarScaleMetrics(
            LiveSessionState(
                status = LiveCallStatus.Active,
                isMuted = true,
                inputLevel = 0.9f,
                outputLevel = 0f,
            )
        )
        assertEquals(1.0f, mutedSilent.avatarScale, 0.0001f)
        assertEquals(1.0f, mutedSilent.outerHaloScale, 0.0001f)

        // Muted still allows AI output audio to animate the assistant avatar
        val mutedAiSpeaking = resolveLiveAvatarScaleMetrics(
            LiveSessionState(
                status = LiveCallStatus.Active,
                isMuted = true,
                inputLevel = 0.9f,
                outputLevel = 0.6f,
            )
        )
        assertTrue(mutedAiSpeaking.avatarScale > 1.10f)

        // Connecting gently pulses with connectingPulse
        val connecting = resolveLiveAvatarScaleMetrics(
            state = LiveSessionState(status = LiveCallStatus.Connecting),
            connectingPulse = 1.0f,
        )
        assertTrue(connecting.avatarScale > 1.0f && connecting.avatarScale < 1.08f)
        assertTrue(connecting.outerHaloScale > connecting.avatarScale)

        // Non-finite or out-of-range values never produce NaN or exceed bounds
        val sanitized = resolveLiveAvatarScaleMetrics(
            LiveSessionState(
                status = LiveCallStatus.Active,
                inputLevel = Float.NaN,
                outputLevel = 5.0f,
            )
        )
        assertEquals(1.22f, sanitized.avatarScale, 0.001f)
        assertEquals(1.42f, sanitized.outerHaloScale, 0.001f)
    }

    @Test
    fun `resolveLiveCallAssistant prefers active session assistant then conversation assistant then default`() {
        val defaultAssistant = Assistant(id = Uuid.random(), name = "Default")
        val conversationAssistant = Assistant(id = Uuid.random(), name = "Conversation Bot")
        val activeCallAssistant = Assistant(id = Uuid.random(), name = "Live Voice Bot")

        val settings = Settings(
            assistants = listOf(defaultAssistant, conversationAssistant, activeCallAssistant),
            assistantId = defaultAssistant.id,
        )

        assertEquals(
            activeCallAssistant,
            resolveLiveCallAssistant(
                settings = settings,
                state = LiveSessionState(assistantId = activeCallAssistant.id),
                currentConversationAssistantId = conversationAssistant.id,
            ),
        )
        assertEquals(
            conversationAssistant,
            resolveLiveCallAssistant(
                settings = settings,
                state = LiveSessionState(assistantId = null),
                currentConversationAssistantId = conversationAssistant.id,
            ),
        )
        assertEquals(
            defaultAssistant,
            resolveLiveCallAssistant(
                settings = settings,
                state = LiveSessionState(assistantId = null),
                currentConversationAssistantId = null,
            ),
        )
    }

    @Test
    fun `resolveAvailableLiveModel prefers assistant override then global liveModelId then enabled Google live model`() {
        val assistantLive = Model(
            id = Uuid.random(),
            modelId = "gemini-2.5-flash-native-audio-preview-12-2025",
            displayName = "Assistant Live",
            type = ModelType.LIVE,
        )
        val globalLive = Model(
            id = Uuid.random(),
            modelId = "gemini-live-2.5-flash-preview",
            displayName = "Global Live",
            type = ModelType.LIVE,
        )
        val fallbackLive = Model(
            id = Uuid.random(),
            modelId = "gemini-2.5-flash-native-audio-preview-09-2025",
            displayName = "Fallback Live",
            type = ModelType.LIVE,
        )
        val nonGoogleModel = Model(
            id = Uuid.random(),
            modelId = "gpt-4o-realtime-preview",
            displayName = "OpenAI Realtime",
            type = ModelType.LIVE,
        )

        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            enabled = true,
            name = "Google",
            apiKey = "test-key",
            models = listOf(fallbackLive, globalLive, assistantLive),
        )
        val openAiProvider = ProviderSetting.OpenAI(
            id = Uuid.random(),
            enabled = true,
            name = "OpenAI",
            apiKey = "test-key",
            models = listOf(nonGoogleModel),
        )

        val assistantWithOverride = Assistant(
            id = Uuid.random(),
            name = "Voice Assistant",
            liveModelId = assistantLive.id,
        )
        val assistantDefault = Assistant(
            id = Uuid.random(),
            name = "Default",
        )

        val settingsWithAll = Settings(
            providers = listOf(openAiProvider, googleProvider),
            assistants = listOf(assistantDefault, assistantWithOverride),
            assistantId = assistantDefault.id,
            liveModelId = globalLive.id,
        )

        assertEquals(assistantLive, resolveAvailableLiveModel(settingsWithAll, assistantWithOverride))
        assertEquals(globalLive, resolveAvailableLiveModel(settingsWithAll, assistantDefault))

        val settingsWithFallbackOnly = settingsWithAll.copy(liveModelId = null)
        assertEquals(fallbackLive, resolveAvailableLiveModel(settingsWithFallbackOnly, assistantDefault))

        val settingsWithNonGoogleConfigured = settingsWithAll.copy(liveModelId = nonGoogleModel.id)
        assertNull(resolveAvailableLiveModel(settingsWithNonGoogleConfigured, assistantDefault))

        val settingsWithNoLiveModel = Settings(
            providers = listOf(openAiProvider),
            assistants = listOf(assistantDefault),
            assistantId = assistantDefault.id,
            liveModelId = null,
        )
        assertNull(resolveAvailableLiveModel(settingsWithNoLiveModel, assistantDefault))
    }
}
