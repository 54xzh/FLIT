package me.rerere.ai.provider.providers.google.live

import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.isGeminiLiveModel
import me.rerere.ai.provider.providers.GoogleProvider
import me.rerere.ai.provider.providers.google.googleThinkingLevel
import me.rerere.ai.registry.ModelRegistry
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveModelClassificationTest {
    @Test
    fun `ModelRegistry identifies Gemini Live models and configures modalities and abilities`() {
        val liveIds = listOf(
            "gemini-live-1",
            "gemini-live-duplex-1",
            "gemini-4-live",
            "gemini-4-live-preview",
            "gemini-4-live-translate",
            "google/gemini-4-live",
            "gemini-2.0-flash-live-001",
            "gemini-live-2.5-flash-preview",
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-2.5-flash-preview-native-audio-dialog",
        )
        liveIds.forEach { modelId ->
            assertTrue("Expected live model: $modelId", ModelRegistry.IS_GEMINI_LIVE_MODEL.getData(modelId))
            assertTrue("Expected Model.isGeminiLiveModel: $modelId", Model(modelId = modelId).isGeminiLiveModel())
            assertEquals(
                "Input modalities for $modelId",
                listOf(Modality.TEXT, Modality.IMAGE, Modality.AUDIO),
                ModelRegistry.MODEL_INPUT_MODALITIES.getData(modelId),
            )
            assertEquals(
                "Output modalities for $modelId",
                listOf(Modality.TEXT, Modality.AUDIO),
                ModelRegistry.MODEL_OUTPUT_MODALITIES.getData(modelId),
            )
        }

        assertTrue(ModelRegistry.GEMINI_4_LIVE.match("gemini-4-live"))
        assertTrue(ModelRegistry.GEMINI_4_LIVE_TRANSLATE.match("gemini-4-live-translate"))
        assertEquals(
            listOf(ModelAbility.TOOL, ModelAbility.REASONING),
            ModelRegistry.MODEL_ABILITIES.getData("gemini-4-live"),
        )
        assertEquals(
            listOf(ModelAbility.REASONING),
            ModelRegistry.MODEL_ABILITIES.getData("gemini-4-live-translate"),
        )

        val nonLiveIds = listOf(
            "gemini-4-pro",
            "gemini-4-flash",
            "gemini-4-argon",
            "gemini-2.5-flash",
            "gemini-2.5-flash-image",
            "gpt-4o-realtime-preview",
            "gemini-delivery",
        )
        nonLiveIds.forEach { modelId ->
            assertFalse("Did not expect live model: $modelId", ModelRegistry.IS_GEMINI_LIVE_MODEL.getData(modelId))
            assertFalse(Model(modelId = modelId).isGeminiLiveModel())
        }
    }

    @Test
    fun `GoogleThinking supports minimal through high for Gemini Live models before generic Gemini 4`() {
        val expectedForLive = mapOf(
            ReasoningLevel.OFF to "minimal",
            ReasoningLevel.AUTO to null,
            ReasoningLevel.LOW to "low",
            ReasoningLevel.MEDIUM to "medium",
            ReasoningLevel.HIGH to "high",
            ReasoningLevel.XHIGH to "high",
            ReasoningLevel.MAX to "high",
        )
        listOf(
            "gemini-4-live",
            "gemini-4-live-translate",
            "gemini-2.5-flash-native-audio-preview-12-2025",
        ).forEach { modelId ->
            expectedForLive.forEach { (level, expected) ->
                assertEquals(
                    "$modelId/$level",
                    expected,
                    googleThinkingLevel(modelId, level),
                )
            }
        }

        // Generic Gemini 4 non-live models remain unchanged (OFF -> low)
        assertEquals("low", googleThinkingLevel("gemini-4-carbon", ReasoningLevel.OFF))
        assertEquals("xhigh", googleThinkingLevel("gemini-4-neon", ReasoningLevel.XHIGH))
    }

    @Test
    fun `GoogleProvider listModels retains bidiGenerateContent and classifies LIVE safely`() {
        val provider = GoogleProvider(OkHttpClient())
        val responseBody = """
            {
              "models": [
                {"name": "models/gemini-live-duplex-1", "supportedGenerationMethods": ["createInteraction"]},
                {"name": "models/gemini-live-1", "supportedGenerationMethods": ["bidiGenerateContent"]},
                {
                  "name": "models/gemini-4-live",
                  "displayName": "Gemini 4 Live",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                },
                {
                  "name": "models/gemini-2.5-flash-native-audio-preview",
                  "displayName": "Gemini 2.5 Native Audio",
                  "supportedGenerationMethods": ["bidiGenerateContent", "generateContent"]
                },
                {
                  "name": "models/gemini-4-pro",
                  "displayName": "Gemini 4 Pro",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Text Embedding 004",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/custom-bidi-only",
                  "supportedGenerationMethods": ["bidiGenerateContent"]
                },
                {
                  "name": "models/ignored-aqa",
                  "displayName": "AQA",
                  "supportedGenerationMethods": ["generateAnswer"]
                },
                {
                  "displayName": "Missing name and methods"
                }
              ]
            }
        """.trimIndent()

        val models = provider.parseListModelsResponse(responseBody)
        assertEquals(7, models.size)

        val byId = models.associateBy { it.modelId }
        assertEquals(ModelType.LIVE, byId["gemini-live-duplex-1"]?.type)
        assertEquals(ModelType.LIVE, byId["gemini-live-1"]?.type)
        assertEquals(ModelType.LIVE, byId["gemini-4-live"]?.type)
        assertEquals("Gemini 4 Live", byId["gemini-4-live"]?.displayName)

        assertEquals(ModelType.LIVE, byId["gemini-2.5-flash-native-audio-preview"]?.type)
        assertEquals(ModelType.CHAT, byId["gemini-4-pro"]?.type)
        assertEquals(ModelType.EMBEDDING, byId["text-embedding-004"]?.type)
        assertEquals(ModelType.LIVE, byId["custom-bidi-only"]?.type)
        assertEquals("custom-bidi-only", byId["custom-bidi-only"]?.displayName)

        // Malformed payload does not throw
        assertTrue(provider.parseListModelsResponse("invalid-json").isEmpty())
    }
}
