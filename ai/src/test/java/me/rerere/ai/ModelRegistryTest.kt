package me.rerere.ai

import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.registry.ModelRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRegistryTest {
    @Test
    fun testGPT5() {
        assertTrue(ModelRegistry.GPT_5.match("gpt-5"))
        assertFalse(ModelRegistry.GPT_5.match("gpt-5-chat"))
        assertTrue(ModelRegistry.GPT_5.match("gpt-5-mini"))
        assertFalse(ModelRegistry.GPT_5.match("deepseek-v3"))
        assertFalse(ModelRegistry.GPT_5.match("gemini-2.0-flash"))
        assertFalse(ModelRegistry.GPT_5.match("gpt-5.1"))
        assertFalse(ModelRegistry.GPT_5.match("gpt-4o"))
        assertFalse(ModelRegistry.GPT_5.match("gpt-5.0"))
        assertFalse(ModelRegistry.GPT_5.match("gpt-6"))
    }

    @Test
    fun testGemini25() {
        assertTrue(ModelRegistry.GEMINI_LATEST.match("gemini-flash-latest"))
        assertTrue(ModelRegistry.GEMINI_LATEST.match("gemini-pro-latest"))
        assertTrue(ModelRegistry.GEMINI_2_5_FLASH.match("gemini-2.5-flash"))
        assertFalse(ModelRegistry.GEMINI_2_5_FLASH.match("gemini-2.5-pro"))
        assertFalse(ModelRegistry.GEMINI_2_5_FLASH.match("gemini-2.5-flash-image-preview"))
        assertTrue(ModelRegistry.GEMINI_2_5_IMAGE.match("gemini-2.5-flash-image"))
        assertEquals(
            listOf(Modality.TEXT, Modality.IMAGE),
            ModelRegistry.MODEL_OUTPUT_MODALITIES.getData("gemini-2.5-flash-image")
        )
        assertEquals(
            listOf(Modality.TEXT),
            ModelRegistry.MODEL_OUTPUT_MODALITIES.getData("gemini-2.5-flash")
        )
    }

    @Test
    fun testGemini4Series() {
        listOf("gemini-4-pro", "gemini-4-flash", "gemini-4.0-pro-preview", "google/Gemini4-Flash").forEach { modelId ->
            assertTrue(modelId, ModelRegistry.GEMINI_SERIES.match(modelId))
            assertEquals(
                listOf(ModelAbility.TOOL, ModelAbility.REASONING),
                ModelRegistry.MODEL_ABILITIES.getData(modelId),
            )
            assertEquals(
                listOf(Modality.TEXT, Modality.IMAGE),
                ModelRegistry.MODEL_INPUT_MODALITIES.getData(modelId),
            )
        }
        assertFalse(ModelRegistry.GEMINI_4_SERIES.match("gemini-40-pro"))
        assertFalse(ModelRegistry.GEMINI_4_SERIES.match("gpt-4"))
    }

    @Test
    fun testGeminiHeliumAndVersionlessNamingStrategy() {
        listOf(
            "gemini-helium",
            "google/gemini-helium",
            "publishers/google/models/gemini-helium-preview",
            "gemini-helium-001",
            "gemini-4-helium",
        ).forEach { modelId ->
            assertTrue(modelId, ModelRegistry.GEMINI_HELIUM.match(modelId))
            assertTrue(modelId, ModelRegistry.GEMINI_SERIES.match(modelId))
            assertEquals(
                modelId,
                listOf(ModelAbility.TOOL, ModelAbility.REASONING),
                ModelRegistry.MODEL_ABILITIES.getData(modelId),
            )
            assertEquals(
                modelId,
                listOf(Modality.TEXT, Modality.IMAGE, Modality.AUDIO),
                ModelRegistry.MODEL_INPUT_MODALITIES.getData(modelId),
            )
        }

        // 未来去掉版本号的 Gemini 新代号模型
        listOf(
            "gemini-carbon",
            "gemini-neon",
            "gemini-hydrogen",
            "gemini-argon",
            "gemini-krypton",
            "google/Gemini-Xenon-Preview",
            "vertex/gemini-lithium:free",
        ).forEach { modelId ->
            assertTrue(modelId, ModelRegistry.GEMINI_NAMED_SERIES.match(modelId))
            assertTrue(modelId, ModelRegistry.GEMINI_SERIES.match(modelId))
            assertEquals(
                modelId,
                listOf(ModelAbility.TOOL, ModelAbility.REASONING),
                ModelRegistry.MODEL_ABILITIES.getData(modelId),
            )
            assertEquals(
                modelId,
                listOf(Modality.TEXT, Modality.IMAGE),
                ModelRegistry.MODEL_INPUT_MODALITIES.getData(modelId),
            )
        }

        // 非对话/旧版命名不得被无版本号规则误匹配
        listOf(
            "gemini-40-pro",
            "gemini-2.5-flash",
            "gemini-3.8-flash",
            "gemini-pro",
            "gemini-flash",
            "gemini-flash-latest",
            "gemini-pro-latest",
            "gemini-embedding-001",
            "gemini-helium-image",
            "gemini-helium-live",
            "gemini-helium-tts",
            "gemini-helium-embedding",
            "gemini-live-1",
            "gemini-exp-1206",
            "gemini-robotics-er-1.5",
        ).forEach { modelId ->
            assertFalse(modelId, ModelRegistry.GEMINI_NAMED_SERIES.match(modelId))
        }
        assertFalse(ModelRegistry.GEMINI_HELIUM.match("gemini-helium-image"))
        assertFalse(ModelRegistry.GEMINI_HELIUM.match("gemini-helium-live"))
        assertFalse(ModelRegistry.GEMINI_HELIUM.match("gemini-helium-tts"))
        assertFalse(ModelRegistry.GEMINI_HELIUM.match("gemini-helium-embedding"))
        assertTrue(ModelRegistry.GEMINI_4_ARGON.match("gemini-argon"))
    }

    @Test
    fun testClaudeSeries() {
        assertTrue(ModelRegistry.CLAUDE_SERIES.match("claude-sonnet-4.5-20250929"))
        assertTrue(ModelRegistry.CLAUDE_SERIES.match("claude-4.5-sonnet"))
        assertTrue(ModelRegistry.CLAUDE_SERIES.match("claude-sonnet-4-20250929"))
        assertTrue(ModelRegistry.CLAUDE_SERIES.match("claude-4-sonnet"))
        assertTrue(ModelRegistry.CLAUDE_SERIES.match("claude-3.5-sonnet"))
    }

    @Test
    fun testSpecificityPriority() {
        assertEquals(
            listOf(Modality.TEXT, Modality.IMAGE),
            ModelRegistry.MODEL_INPUT_MODALITIES.getData("kimi-k2.5")
        )
        assertEquals(
            listOf(Modality.TEXT),
            ModelRegistry.MODEL_INPUT_MODALITIES.getData("kimi-k2")
        )
    }

    @Test
    fun testOpenAIOModels() {
        assertTrue(ModelRegistry.OPENAI_O_MODELS.match("o1"))
        assertTrue(ModelRegistry.OPENAI_O_MODELS.match("o3-mini"))
        assertEquals(
            listOf(Modality.TEXT, Modality.IMAGE),
            ModelRegistry.MODEL_INPUT_MODALITIES.getData("o3-mini")
        )
    }

    @Test
    fun testGlm5AndMinimaxM25() {
        assertEquals(
            listOf(Modality.TEXT),
            ModelRegistry.MODEL_INPUT_MODALITIES.getData("glm-5")
        )
        assertEquals(
            listOf(Modality.TEXT),
            ModelRegistry.MODEL_INPUT_MODALITIES.getData("minimax-m2.5")
        )
        assertEquals(
            listOf(ModelAbility.TOOL, ModelAbility.REASONING),
            ModelRegistry.MODEL_ABILITIES.getData("glm-5")
        )
        assertEquals(
            listOf(ModelAbility.TOOL, ModelAbility.REASONING),
            ModelRegistry.MODEL_ABILITIES.getData("minimax-m2.5")
        )
    }

    @Test
    fun testDeepseekV4() {
        val reasonerAbilities = ModelRegistry.MODEL_ABILITIES.getData("deepseek-reasoner")
        assertEquals(
            reasonerAbilities,
            ModelRegistry.MODEL_ABILITIES.getData("deepseek-v4-flash")
        )
        assertEquals(
            reasonerAbilities,
            ModelRegistry.MODEL_ABILITIES.getData("deepseek-v4-pro")
        )
    }

    @Test
    fun testProModeWhitelist() {
        // GPT-5.6 系列支持 Pro 模式
        assertTrue(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-5.6"))
        assertTrue(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-5.6-sol"))
        assertTrue(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-5.6-terra"))
        assertTrue(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-5.6-luna"))
        // 排除 chat 变体
        assertFalse(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-5.6-chat-latest"))
        // 其它模型不支持 Pro
        assertFalse(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-5.5"))
        assertFalse(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-5.4"))
        assertFalse(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-4o"))
        assertFalse(ModelRegistry.IS_PRO_MODE_MODEL.getData("gpt-5"))
    }

    @Test
    fun testFastModeWhitelist() {
        // 支持快速模式 (Priority 定价表)
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.6-sol"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.6"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.5"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.4"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.4-mini"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.2"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.1"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5-mini"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-4.1"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-4.1-mini"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-4.1-nano"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-4o"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-4o-mini"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("o3"))
        assertTrue(ModelRegistry.IS_FAST_MODE_MODEL.getData("o4-mini"))
        // 排除: -pro 变体
        assertFalse(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.2-pro"))
        assertFalse(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.4-pro"))
        assertFalse(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.5-pro"))
        // 排除: 嵌入
        assertFalse(ModelRegistry.IS_FAST_MODE_MODEL.getData("text-embedding-3-small"))
        // 排除: o1/o3-mini/o3-pro
        assertFalse(ModelRegistry.IS_FAST_MODE_MODEL.getData("o1"))
        assertFalse(ModelRegistry.IS_FAST_MODE_MODEL.getData("o3-mini"))
        assertFalse(ModelRegistry.IS_FAST_MODE_MODEL.getData("o3-pro"))
        // 排除: 长上下文
        assertFalse(ModelRegistry.IS_FAST_MODE_MODEL.getData("gpt-5.5-272k"))
    }
}
