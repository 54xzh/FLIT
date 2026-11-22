package me.rerere.mediagen.provider

import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaGenerationRequest
import me.rerere.mediagen.model.MediaKind

/** [MediaGenerationRequest] 里可选的公共字段。 */
enum class MediaGenerationParameter {
    /** [MediaGenerationRequest.count]：一次请求的产出数量。 */
    COUNT,

    /** [MediaGenerationRequest.resolution]：档位或像素尺寸（`2K`、`1536x1024`）。 */
    RESOLUTION,

    /** [MediaGenerationRequest.aspectRatio]：宽高比（`16:9`）。 */
    ASPECT_RATIO,

    /** [MediaGenerationRequest.watermark]：是否加上「AI 生成」水印。 */
    WATERMARK,

    /** [MediaGenerationRequest.seed]：随机种子，用来尽量复现同一个结果。 */
    SEED,

    /** [MediaGenerationRequest.promptEnhancement]：是否让厂商先改写提示词再生成。 */
    PROMPT_ENHANCEMENT,
}

/**
 * 厂商适配器在一种 [MediaKind] 下接受的请求形态，供上层决定展示哪些选项。
 */
data class MediaGenerationCapabilities(
    val parameters: Set<MediaGenerationParameter>,
    /** 接口没有默认值、需要调用方给出的字段，是 [parameters] 的子集。 */
    val requiredParameters: Set<MediaGenerationParameter> = emptySet(),
    /** 可用的图片输入角色，为空表示不接受图片输入。 */
    val imageRoles: Set<ImageRole>,
    /** 只用公共字段时提示词是否必填。 */
    val requiresPrompt: Boolean = false,
)

/** 适配器没有实现 [kind] 时返回 null。 */
fun MediaGenerationProviderSetting.capabilities(kind: MediaKind): MediaGenerationCapabilities? =
    when (this) {
        is MediaGenerationProviderSetting.OpenAI -> when (kind) {
            MediaKind.IMAGE -> OPENAI_IMAGE
            MediaKind.VIDEO -> null
        }

        is MediaGenerationProviderSetting.Aliyun -> when (kind) {
            MediaKind.IMAGE -> ALIYUN_IMAGE
            MediaKind.VIDEO -> null
        }

        is MediaGenerationProviderSetting.Volcengine -> when (kind) {
            MediaKind.IMAGE -> VOLCENGINE_IMAGE
            MediaKind.VIDEO -> null
        }

        is MediaGenerationProviderSetting.OpenRouter -> when (kind) {
            MediaKind.IMAGE -> OPENROUTER_IMAGE
            MediaKind.VIDEO -> null
        }
    }

// 图像接口不区分图片角色，统一当作参考图
private val REFERENCE_ONLY = setOf(ImageRole.REFERENCE)

private val OPENAI_IMAGE = MediaGenerationCapabilities(
    parameters = setOf(MediaGenerationParameter.COUNT, MediaGenerationParameter.RESOLUTION),
    imageRoles = REFERENCE_ONLY,
    requiresPrompt = true,
)

private val ALIYUN_IMAGE = MediaGenerationCapabilities(
    parameters = setOf(
        MediaGenerationParameter.COUNT,
        MediaGenerationParameter.RESOLUTION,
        MediaGenerationParameter.WATERMARK,
        MediaGenerationParameter.SEED,
        MediaGenerationParameter.PROMPT_ENHANCEMENT,
    ),
    imageRoles = REFERENCE_ONLY,
    requiresPrompt = true,
)

private val VOLCENGINE_IMAGE = MediaGenerationCapabilities(
    parameters = setOf(MediaGenerationParameter.RESOLUTION, MediaGenerationParameter.WATERMARK),
    imageRoles = REFERENCE_ONLY,
    requiresPrompt = true,
)

private val OPENROUTER_IMAGE = MediaGenerationCapabilities(
    parameters = setOf(
        MediaGenerationParameter.COUNT,
        MediaGenerationParameter.RESOLUTION,
        MediaGenerationParameter.ASPECT_RATIO,
        MediaGenerationParameter.SEED,
    ),
    imageRoles = REFERENCE_ONLY,
    requiresPrompt = true,
)
