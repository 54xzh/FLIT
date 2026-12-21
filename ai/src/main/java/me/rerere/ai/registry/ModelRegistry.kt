package me.rerere.ai.registry

import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.ModelAbility

fun interface ModelData<T> {
    fun getData(modelId: String): T
}

object ModelRegistry {
    private val GPT4O = defineModel {
        tokens("gpt", "4", "o")
        visionInput()
        toolAbility()
    }

    private val GPT_4_1 = defineModel {
        tokens("gpt", "4", "1")
        visionInput()
        toolAbility()
    }

    val OPENAI_O_MODELS = defineModel {
        tokens(tokenRegex("^o$"), tokenRegex("^\\d+$"))
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_OSS = defineModel {
        tokens("gpt", "oss")
        toolReasoningAbility()
    }

    val GPT_5 = defineModel {
        tokens("gpt", "5")
        notTokens("gpt", "5", ".")
        notTokens("gpt", "5", "chat")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_1 = defineModel {
        tokens("gpt", "5", "1")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_2 = defineModel {
        tokens("gpt", "5", "2")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_3 = defineModel {
        tokens("gpt", "5", "3")
        visionInput()
        toolAbility()
    }

    private val GPT_5_4 = defineModel {
        tokens("gpt", "5", "4")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_4_MINI = defineModel {
        tokens("gpt", "5", "4", "mini")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_4_NANO = defineModel {
        tokens("gpt", "5", "4", "nano")
        visionInput()
        toolReasoningAbility()
    }

    private val GPT_5_5 = defineModel {
        tokens("gpt", "5", "5")
        visionInput()
        toolReasoningAbility()
    }

    val GPT_5_6 = defineModel {
        tokens("gpt", "5", "6")
        // 排除 chat 变体 (gpt-5.6-chat-latest), 它不属于 Pro 模式适用的旗舰模型
        notTokens("gpt", "5", "6", "chat")
        visionInput()
        toolReasoningAbility()
    }

    private val GEMINI_20_FLASH = defineModel {
        tokens("gemini", "2", "0", "flash")
        notTokens("live")
        notTokens("native", "audio")
        visionInput()
        toolAbility()
    }

    val GEMINI_2_5_FLASH = defineModel {
        tokens("gemini", "2", "5", "flash")
        notTokens("image")
        notTokens("live")
        notTokens("native", "audio")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_2_5_PRO = defineModel {
        tokens("gemini", "2", "5", "pro")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_2_5_IMAGE = defineModel {
        tokens("gemini", "2", "5", "flash", "image")
        visionInput()
        imageOutput()
    }

    val GEMINI_3_PRO_IMAGE = defineModel {
        tokens("gemini", "3", "pro", "image")
        visionInput()
        imageOutput()
    }

    val GEMINI_NANO_BANANA = defineModel {
        tokens("nano", "banana")
        visionInput()
        imageOutput()
    }

    val GEMINI_3_PRO = defineModel {
        tokens("gemini", "3", "pro")
        notTokens("live")
        notTokens("native", "audio")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_3_FLASH = defineModel {
        tokens("gemini", "3", "flash")
        notTokens("live")
        notTokens("native", "audio")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_3_1_PRO_PREVIEW = defineModel {
        tokens("gemini", "3", "1", "pro", "preview")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_3_1_PRO_PREVIEW_CUSTOMTOOLS = defineModel {
        tokens("gemini", "3", "1", "pro", "preview", "customtools")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_3_1_FLASH_IMAGE = defineModel {
        tokens("gemini", "3", "1", "flash", "image")
        visionInput()
        imageOutput()
        reasoningAbility()
    }

    val GEMINI_FLASH_LATEST = defineModel {
        exact("gemini-flash-latest")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_PRO_LATEST = defineModel {
        exact("gemini-pro-latest")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_LATEST = defineGroup {
        add(GEMINI_FLASH_LATEST, GEMINI_PRO_LATEST)
    }

    val GEMINI_3_SERIES = defineGroup {
        add(GEMINI_3_PRO, GEMINI_3_FLASH, GEMINI_3_1_PRO_PREVIEW, GEMINI_3_1_PRO_PREVIEW_CUSTOMTOOLS)
    }

    val GEMINI_4_ARGON = defineModel {
        tokens("gemini", "argon")
        notTokens("image")
        notTokens("live")
        notTokens("native", "audio")
        notTokens("embedding")
        notTokens("embed")
        notTokens("tts")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_HELIUM = defineModel {
        tokens("gemini", "helium")
        notTokens("image")
        notTokens("live")
        notTokens("native", "audio")
        notTokens("embedding")
        notTokens("embed")
        notTokens("tts")
        audioVisionInput()
        toolReasoningAbility()
    }

    // 兼容 Google 去掉大版本号后的新命名策略 (如 gemini-helium / gemini-carbon / 未来新代号)
    // 使用低优先级兜底分数 (1), 确保具体的型号/图片/实时语音规则优先匹配
    val GEMINI_NAMED_SERIES = defineModel {
        matches(score = 1, predicate = ::isVersionlessGeminiChatModel)
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_4_LIVE = defineModel {
        tokens("gemini", "4", "live")
        audioVisionInput()
        audioOutput()
        toolReasoningAbility()
    }

    val GEMINI_4_LIVE_TRANSLATE = defineModel {
        tokens("gemini", "4", "live", "translate")
        audioVisionInput()
        audioOutput()
        reasoningAbility()
    }

    private val GEMINI_GENERIC_LIVE = defineModel {
        tokens("gemini", "live")
        audioVisionInput()
        audioOutput()
        toolReasoningAbility()
    }

    private val GEMINI_NATIVE_AUDIO_LIVE = defineModel {
        tokens("gemini", "native", "audio")
        audioVisionInput()
        audioOutput()
        toolReasoningAbility()
    }

    val GEMINI_4_SERIES = defineModel {
        tokens("gemini", "4")
        visionInput()
        toolReasoningAbility()
    }

    val GEMINI_SERIES = defineGroup {
        add(
            GEMINI_20_FLASH,
            GEMINI_2_5_FLASH,
            GEMINI_2_5_PRO,
            GEMINI_3_SERIES,
            GEMINI_4_SERIES,
            GEMINI_HELIUM,
            GEMINI_NAMED_SERIES,
            GEMINI_LATEST,
        )
    }

    private val CLAUDE_SONNET_3_5 = defineModel {
        tokens("claude", "3", "5", "sonnet")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_SONNET_3_7 = defineModel {
        tokens("claude", "3", "7", "sonnet")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_4 = defineModel {
        tokens("claude", "4")
        visionInput()
        toolReasoningAbility()
    }

    val CLAUDE_4_5 = defineModel {
        tokens("claude", "4", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val CLAUDE_SONNET_4_6 = defineModel {
        tokens("claude", "sonnet", "4", "6")
        visionInput()
        toolReasoningAbility()
    }

    val CLAUDE_SERIES = defineGroup {
        add(CLAUDE_SONNET_3_5, CLAUDE_SONNET_3_7, CLAUDE_4, CLAUDE_4_5, CLAUDE_SONNET_4_6)
    }

    private val DEEPSEEK_V3_MODEL = defineModel {
        tokens("deepseek", "v", "3")
        toolAbility()
    }

    private val DEEPSEEK_CHAT = defineModel {
        tokens("deepseek", "chat")
        toolAbility()
    }

    private val DEEPSEEK_V3 = defineGroup {
        add(DEEPSEEK_V3_MODEL, DEEPSEEK_CHAT)
    }

    private val DEEPSEEK_R1_MODEL = defineModel {
        tokens("deepseek", "r", "1")
        toolReasoningAbility()
    }

    private val DEEPSEEK_REASONER = defineModel {
        tokens("deepseek", "reasoner")
        toolReasoningAbility()
    }

    private val DEEPSEEK_V4_FLASH = defineModel {
        tokens("deepseek", "v", "4", "flash")
        toolReasoningAbility()
    }

    private val DEEPSEEK_V4_PRO = defineModel {
        tokens("deepseek", "v", "4", "pro")
        toolReasoningAbility()
    }

    private val DEEPSEEK_R1 = defineGroup {
        add(DEEPSEEK_R1_MODEL, DEEPSEEK_REASONER)
    }

    private val DEEPSEEK_V3_1 = defineModel {
        tokens("deepseek", "v", "3", "1")
        toolReasoningAbility()
    }

    private val DEEPSEEK_V3_2 = defineModel {
        tokens("deepseek", "v", "3", "2")
        toolReasoningAbility()
    }

    private val QWEN_3 = defineModel {
        tokens("qwen", "3")
        toolReasoningAbility()
    }

    private val QWEN_3_5 = defineModel {
        tokens("qwen", "3", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val QWEN_3_6 = defineModel {
        tokens("qwen", "3", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val DOUBAO_1_6 = defineModel {
        tokens("doubao", "1", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val DOUBAO_1_8 = defineModel {
        tokens("doubao", "1", "8")
        visionInput()
        toolReasoningAbility()
    }

    val GROK_4 = defineModel {
        tokens("grok", "4")
        visionInput()
        toolReasoningAbility()
    }

    private val KIMI_K2 = defineModel {
        tokens("kimi", "k", "2")
        toolReasoningAbility()
    }

    private val KIMI_K2_5 = defineModel {
        tokens("kimi", "k", "2", "5")
        visionInput()
        toolReasoningAbility()
    }

    private val KIMI_K2_6 = defineModel {
        tokens("kimi", "k", "2", "6")
        visionInput()
        toolReasoningAbility()
    }

    private val STEP_3 = defineModel {
        tokens("step", "3")
        visionInput()
        toolReasoningAbility()
    }

    private val INTERN_S1 = defineModel {
        tokens("intern", "s", "1")
        visionInput()
        toolReasoningAbility()
    }

    private val GLM_4_5 = defineModel {
        tokens("glm", "4", "5")
        toolReasoningAbility()
    }

    private val GLM_4_6 = defineModel {
        tokens("glm", "4", "6")
        toolReasoningAbility()
    }

    private val GLM_4_7 = defineModel {
        tokens("glm", "4", "7")
        toolReasoningAbility()
    }

    private val GLM_5 = defineModel {
        tokens("glm", "5")
        toolReasoningAbility()
    }

    private val GLM_5_1 = defineModel {
        tokens("glm", "5", "1")
        toolReasoningAbility()
    }

    private val MINIMAX_M2 = defineModel {
        tokens("minimax", "m", "2")
        toolReasoningAbility()
    }

    private val MINIMAX_M2_5 = defineModel {
        tokens("minimax", "m", "2", "5")
        toolReasoningAbility()
    }

    private val MINIMAX_M2_7 = defineModel {
        tokens("minimax", "m", "2", "7")
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V2 = defineModel {
        tokens("mimo", "v", "2")
        toolReasoningAbility()
    }

    private val XIAOMI_MIMO_V2_PRO = defineModel {
        tokens("mimo", "v", "2", "pro")
        toolReasoningAbility()
    }

    val QWEN_MT = defineModel {
        tokens("qwen", "mt")
    }

    private val ALL_MODELS = listOf(
        GPT4O,
        GPT_4_1,
        OPENAI_O_MODELS,
        GPT_OSS,
        GPT_5,
        GPT_5_1,
        GPT_5_2,
        GPT_5_3,
        GPT_5_4,
        GPT_5_4_MINI,
        GPT_5_4_NANO,
        GPT_5_5,
        GPT_5_6,
        GEMINI_20_FLASH,
        GEMINI_2_5_FLASH,
        GEMINI_2_5_PRO,
        GEMINI_2_5_IMAGE,
        GEMINI_3_PRO_IMAGE,
        GEMINI_NANO_BANANA,
        GEMINI_3_PRO,
        GEMINI_3_FLASH,
        GEMINI_3_1_PRO_PREVIEW,
        GEMINI_3_1_PRO_PREVIEW_CUSTOMTOOLS,
        GEMINI_3_1_FLASH_IMAGE,
        GEMINI_4_LIVE,
        GEMINI_4_LIVE_TRANSLATE,
        GEMINI_GENERIC_LIVE,
        GEMINI_NATIVE_AUDIO_LIVE,
        GEMINI_4_SERIES,
        GEMINI_HELIUM,
        GEMINI_NAMED_SERIES,
        GEMINI_FLASH_LATEST,
        GEMINI_PRO_LATEST,
        CLAUDE_SONNET_3_5,
        CLAUDE_SONNET_3_7,
        CLAUDE_4,
        CLAUDE_4_5,
        CLAUDE_SONNET_4_6,
        DEEPSEEK_V3_MODEL,
        DEEPSEEK_CHAT,
        DEEPSEEK_R1_MODEL,
        DEEPSEEK_REASONER,
        DEEPSEEK_V4_FLASH,
        DEEPSEEK_V4_PRO,
        DEEPSEEK_V3_1,
        DEEPSEEK_V3_2,
        QWEN_3,
        QWEN_3_5,
        QWEN_3_6,
        DOUBAO_1_6,
        DOUBAO_1_8,
        GROK_4,
        KIMI_K2,
        KIMI_K2_5,
        KIMI_K2_6,
        STEP_3,
        INTERN_S1,
        GLM_4_5,
        GLM_4_6,
        GLM_4_7,
        GLM_5,
        GLM_5_1,
        MINIMAX_M2,
        MINIMAX_M2_5,
        MINIMAX_M2_7,
        XIAOMI_MIMO_V2,
        XIAOMI_MIMO_V2_PRO,
        QWEN_MT
    )

    val MODEL_INPUT_MODALITIES = ModelData { modelId ->
        resolveModalities(modelId) { it.inputModalities }
    }

    val MODEL_OUTPUT_MODALITIES = ModelData { modelId ->
        resolveModalities(modelId) { it.outputModalities }
    }

    val MODEL_ABILITIES = ModelData { modelId ->
        val abilities = resolveModels(modelId)
            .flatMap { it.abilities }
            .toSet()
        buildList {
            if (ModelAbility.TOOL in abilities) add(ModelAbility.TOOL)
            if (ModelAbility.REASONING in abilities) add(ModelAbility.REASONING)
        }
    }

    // 判断是否为 Gemini 系图片生成模型 (nano-banana / gemini-3 image / gemini-2.5 image 等)
    // 统一基于本注册表的 token 匹配, 避免在 Provider/能力推断里各自再写一套字符串规则导致漏识别
    // 匹配到 GEMINI_NANO_BANANA / GEMINI_3_PRO_IMAGE / GEMINI_3_1_FLASH_IMAGE / GEMINI_2_5_IMAGE 即视为此类
    val IS_GEMINI_IMAGE_MODEL = ModelData { modelId ->
        resolveModels(modelId).any { def ->
            def === GEMINI_NANO_BANANA ||
                def === GEMINI_3_PRO_IMAGE ||
                def === GEMINI_3_1_FLASH_IMAGE ||
                def === GEMINI_2_5_IMAGE
        }
    }

    // 判断是否为 Gemini Live API 实时语音/多模态模型
    // 覆盖 gemini-4-live* / gemini-4-live-translate / gemini-*-live* / gemini-*-native-audio*
    val IS_GEMINI_LIVE_MODEL = ModelData { modelId ->
        GEMINI_4_LIVE.match(modelId) ||
            GEMINI_4_LIVE_TRANSLATE.match(modelId) ||
            GEMINI_GENERIC_LIVE.match(modelId) ||
            GEMINI_NATIVE_AUDIO_LIVE.match(modelId)
    }

    // Pro 模式 (reasoning.mode=pro) 适用的模型: 仅 GPT-5.6 系列
    // (官方文档: 仅 GPT-5.6 支持 standard/pro 两种 reasoning mode)
    val IS_PRO_MODE_MODEL = ModelData { modelId ->
        resolveModels(modelId).any { it === GPT_5_6 }
    }

    // 快速模式 (service_tier=fast) 适用的模型: 来自 OpenAI Priority 定价表
    // 包括 5.6 系列, 5.5, 5.4/5.4-mini, 5.2, 5.1, 5, 5-mini, 4.1 系, 4o 系, o3, o4-mini
    // 排除: 长上下文版本 / -pro 变体 / 嵌入 / 微调模型
    val IS_FAST_MODE_MODEL = ModelData { modelId ->
        val id = modelId.lowercase()
        // 排除项先行
        if (id.contains("embed")) return@ModelData false
        if (id.contains("long-context") || id.contains("longctx") || id.contains("272k")) return@ModelData false
        if (id.contains("ft-") || id.endsWith("-ft")) return@ModelData false
        // gpt-*-pro 变体不在快速模式表内 (如 gpt-5.2-pro, gpt-5.4-pro, gpt-5.5-pro)
        // 但 gpt-5.6 系列的 pro 由 reasoning.mode 控制, 不是独立 -pro slug, 需放行
        if (id.contains("-pro") && !id.startsWith("gpt-5.6")) return@ModelData false
        // o 系列: 快速表只支持 o3 和 o4-mini, 排除 o1 / o1-mini / o3-mini / o3-pro
        if (id.startsWith("o1")) return@ModelData false
        if (id == "o3-mini" || id.contains("o3-pro")) return@ModelData false
        resolveModels(modelId).any { def ->
            def === GPT_5_6 ||
                def === GPT_5_5 ||
                def === GPT_5_4 ||
                def === GPT_5_4_MINI ||
                def === GPT_5_2 ||
                def === GPT_5_1 ||
                def === GPT_5 ||
                def === GPT_4_1 ||
                def === GPT4O ||
                def === OPENAI_O_MODELS
        }
    }

    private fun resolveModels(modelId: String): List<ModelDefinition> {
        var bestScore: Int? = null
        val matches = mutableListOf<ModelDefinition>()
        for (model in ALL_MODELS) {
            val score = model.matchScore(modelId) ?: continue
            when {
                bestScore == null || score > bestScore -> {
                    bestScore = score
                    matches.clear()
                    matches.add(model)
                }

                score == bestScore -> matches.add(model)
            }
        }
        return matches
    }

    private fun resolveModalities(
        modelId: String,
        selector: (ModelDefinition) -> Set<Modality>
    ): List<Modality> {
        val modalities = resolveModels(modelId)
            .flatMap { selector(it) }
            .toSet()
        return if (modalities.isEmpty()) {
            listOf(Modality.TEXT)
        } else {
            listOf(Modality.TEXT, Modality.IMAGE, Modality.AUDIO).filter { it in modalities }
        }
    }

    private fun ModelDefinitionBuilder.visionInput() {
        input(Modality.TEXT, Modality.IMAGE)
    }

    private fun ModelDefinitionBuilder.audioVisionInput() {
        input(Modality.TEXT, Modality.IMAGE, Modality.AUDIO)
    }

    private fun ModelDefinitionBuilder.imageOutput() {
        output(Modality.TEXT, Modality.IMAGE)
    }

    private fun ModelDefinitionBuilder.audioOutput() {
        output(Modality.TEXT, Modality.AUDIO)
    }

    private fun ModelDefinitionBuilder.toolAbility() {
        ability(ModelAbility.TOOL)
    }

    private fun ModelDefinitionBuilder.reasoningAbility() {
        ability(ModelAbility.REASONING)
    }

    private fun ModelDefinitionBuilder.toolReasoningAbility() {
        ability(ModelAbility.TOOL, ModelAbility.REASONING)
    }

    private val GEMINI_CODENAME_AFTER_PREFIX = Regex(
        """(?:^|[/:_\s-])gemini[-_/\s]([a-z]{2,})(?=$|[-_./:\s])""",
        RegexOption.IGNORE_CASE,
    )

    private val GEMINI_LEGACY_OR_NON_CHAT_HEADS = setOf(
        "pro",
        "flash",
        "ultra",
        "nano",
        "lite",
        "vision",
        "exp",
        "experimental",
        "thinking",
        "learnlm",
        "embedding",
        "embed",
        "tts",
        "image",
        "imagen",
        "veo",
        "live",
        "native",
        "audio",
        "robotics",
        "aqa",
        "tuned",
        "moderation",
        "safety",
        "gemma",
        "computer",
    )

    private val GEMINI_EXCLUDED_TOKENS = setOf(
        "image",
        "imagen",
        "veo",
        "live",
        "embedding",
        "embed",
        "tts",
        "audio",
        "robotics",
        "aqa",
        "tuned",
        "moderation",
        "safety",
    )

    private fun isVersionlessGeminiChatModel(modelId: String): Boolean {
        val match = GEMINI_CODENAME_AFTER_PREFIX.find(modelId) ?: return false
        val head = match.groupValues[1].lowercase()
        if (head in GEMINI_LEGACY_OR_NON_CHAT_HEADS) return false
        val tokens = modelId
            .lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() }
        return tokens.none { it in GEMINI_EXCLUDED_TOKENS }
    }
}
