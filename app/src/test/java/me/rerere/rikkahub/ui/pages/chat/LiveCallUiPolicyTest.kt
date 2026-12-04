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
    fun `resolveLiveCallOverlayMode follows expand collapse and cross-conversation rules`() {
        val convA = Uuid.random()
        val convB = Uuid.random()

        assertEquals(
            LiveCallOverlayMode.Hidden,
            resolveLiveCallOverlayMode(LiveCallStatus.Idle, convA, convA, null),
        )
        assertEquals(
            LiveCallOverlayMode.Expanded,
            resolveLiveCallOverlayMode(LiveCallStatus.Active, convA, convA, null),
        )
        assertEquals(
            LiveCallOverlayMode.MiniPill,
            resolveLiveCallOverlayMode(LiveCallStatus.Active, convA, convA, false),
        )
        assertEquals(
            LiveCallOverlayMode.MiniPill,
            resolveLiveCallOverlayMode(LiveCallStatus.Active, convA, convB, null),
        )
        assertEquals(
            LiveCallOverlayMode.Expanded,
            resolveLiveCallOverlayMode(LiveCallStatus.Active, convA, convB, true),
        )
        assertEquals(
            LiveCallOverlayMode.Expanded,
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
