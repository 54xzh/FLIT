package me.rerere.rikkahub.data.model

import kotlinx.serialization.Serializable
import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaGenerationInput
import me.rerere.mediagen.model.MediaGenerationRequest
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationCapabilities
import me.rerere.mediagen.provider.MediaGenerationParameter
import java.time.Instant
import kotlin.uuid.Uuid

/**
 * 媒体创作的一个会话：一条生成记录的时间线，加上输入区的草稿。
 */
data class MediaCreationSession(
    val id: Uuid = Uuid.random(),
    val title: String = "",
    val draft: MediaCreationDraft = MediaCreationDraft(),
    val createAt: Instant = Instant.now(),
    val updateAt: Instant = Instant.now(),
    /** 时间线上的项数，同一项的多个版本只算一次。 */
    val nodeCount: Int = 0,
    val activeCount: Int = 0,
    /** 时间线上最新一项成功的生成的第一个产出，会话列表拿它当封面；还没有产出时为 null。 */
    val cover: MediaCreationOutput? = null,
)

/**
 * 输入区的内容。[modelId] 是 MediaGenerationModel.id，模型被删除后草稿里的选择自然失效。
 *
 * [editingNodeId] 非空表示输入区的内容是从时间线上那一项填回来修改的，生成的结果会成为它的新版本。
 */
@Serializable
data class MediaCreationDraft(
    val modelId: Uuid? = null,
    val prompt: String = "",
    val assets: List<MediaCreationAsset> = emptyList(),
    val params: MediaCreationParams = MediaCreationParams(),
    val editingNodeId: Uuid? = null,
)

@Serializable
enum class MediaCreationAssetType {
    IMAGE,
}

/**
 * 一份输入素材。[path] 相对于应用的 filesDir。
 */
@Serializable
data class MediaCreationAsset(
    val path: String,
    val type: MediaCreationAssetType = MediaCreationAssetType.IMAGE,
    val role: ImageRole = ImageRole.REFERENCE,
)

/**
 * 用户选择的公共参数，null 表示交给接口的默认值。
 */
@Serializable
data class MediaCreationParams(
    val count: Int? = null,
    val resolution: String? = null,
    val aspectRatio: String? = null,
    val watermark: Boolean? = null,
    val seed: Long? = null,
    val promptEnhancement: Boolean? = null,
)

/**
 * 一项已经落盘的产出，路径都相对于应用的 filesDir。
 */
@Serializable
data class MediaCreationOutput(
    val path: String,
    val mimeType: String,
    val width: Int? = null,
    val height: Int? = null,
)

enum class MediaCreationStatus {
    PREPARING,
    QUEUED,
    RUNNING,
    DOWNLOADING,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    val isActive: Boolean
        get() = this in ACTIVE

    companion object {
        val ACTIVE = setOf(PREPARING, QUEUED, RUNNING, DOWNLOADING)
    }
}

/**
 * 一次生成记录。
 */
data class MediaCreationRecord(
    val id: Uuid = Uuid.random(),
    val sessionId: Uuid,
    val nodeId: Uuid = Uuid.random(),
    val providerId: Uuid,
    val providerName: String,
    val modelId: String,
    val kind: MediaKind = MediaKind.IMAGE,
    val prompt: String,
    val params: MediaCreationParams = MediaCreationParams(),
    val inputs: List<MediaCreationAsset> = emptyList(),
    val status: MediaCreationStatus = MediaCreationStatus.PREPARING,
    val taskId: String? = null,
    val error: String? = null,
    val outputs: List<MediaCreationOutput> = emptyList(),
    val createAt: Instant = Instant.now(),
    val updateAt: Instant = Instant.now(),
)

/**
 * 时间线上的一项：同一个位置上的若干个版本，界面只显示选中的那一个 [record]。
 */
data class MediaCreationNode(
    val record: MediaCreationRecord,
    val versionIndex: Int = 0,
    val versionCount: Int = 1,
) {
    val id: Uuid
        get() = record.nodeId
}

/**
 * 只保留 [capabilities] 声明支持的参数：切换模型后，上一个模型留下的选项不应该被带进请求。
 */
fun MediaCreationParams.supportedBy(capabilities: MediaGenerationCapabilities): MediaCreationParams {
    fun <T> T?.takeIfSupported(parameter: MediaGenerationParameter): T? =
        takeIf { parameter in capabilities.parameters }
    return MediaCreationParams(
        count = count.takeIfSupported(MediaGenerationParameter.COUNT),
        resolution = resolution?.takeIf(String::isNotBlank).takeIfSupported(MediaGenerationParameter.RESOLUTION),
        aspectRatio = aspectRatio?.takeIf(String::isNotBlank).takeIfSupported(MediaGenerationParameter.ASPECT_RATIO),
        watermark = watermark.takeIfSupported(MediaGenerationParameter.WATERMARK),
        seed = seed.takeIfSupported(MediaGenerationParameter.SEED),
        promptEnhancement = promptEnhancement.takeIfSupported(MediaGenerationParameter.PROMPT_ENHANCEMENT),
    )
}

/**
 * 接口必填、但还没有设置的参数用 [defaults] 里的值补上，其余保持原样。
 */
fun MediaCreationParams.withRequired(
    capabilities: MediaGenerationCapabilities,
    defaults: MediaCreationParams,
): MediaCreationParams {
    fun <T> T?.orRequired(parameter: MediaGenerationParameter, default: T?): T? =
        this ?: default.takeIf { parameter in capabilities.requiredParameters }
    return MediaCreationParams(
        count = count.orRequired(MediaGenerationParameter.COUNT, defaults.count),
        resolution = resolution?.takeIf(String::isNotBlank)
            .orRequired(MediaGenerationParameter.RESOLUTION, defaults.resolution),
        aspectRatio = aspectRatio?.takeIf(String::isNotBlank)
            .orRequired(MediaGenerationParameter.ASPECT_RATIO, defaults.aspectRatio),
        watermark = watermark.orRequired(MediaGenerationParameter.WATERMARK, defaults.watermark),
        seed = seed.orRequired(MediaGenerationParameter.SEED, defaults.seed),
        promptEnhancement = promptEnhancement
            .orRequired(MediaGenerationParameter.PROMPT_ENHANCEMENT, defaults.promptEnhancement),
    )
}

/**
 * 把素材调整成 [capabilities] 能接受的形态。
 */
fun List<MediaCreationAsset>.supportedBy(capabilities: MediaGenerationCapabilities): List<MediaCreationAsset> {
    if (capabilities.imageRoles.isEmpty()) return emptyList()
    return map { asset ->
        if (asset.role in capabilities.imageRoles) asset else asset.copy(role = ImageRole.REFERENCE)
    }
}

/**
 * 草稿在 [capabilities] 下是否可以提交。
 */
fun MediaCreationDraft.canSubmit(capabilities: MediaGenerationCapabilities): Boolean =
    prompt.isNotBlank() || (!capabilities.requiresPrompt && assets.isNotEmpty())

/**
 * 组装下发给适配器的请求。[inputPaths] 与 [assets] 一一对应，是本地文件路径。
 */
fun buildMediaGenerationRequest(
    prompt: String,
    params: MediaCreationParams,
    assets: List<MediaCreationAsset>,
    inputPaths: List<String>,
    capabilities: MediaGenerationCapabilities,
): MediaGenerationRequest {
    require(assets.size == inputPaths.size) { "assets and inputPaths must have the same size" }
    val supported = params.supportedBy(capabilities)
    return MediaGenerationRequest(
        prompt = prompt.takeIf(String::isNotBlank),
        inputs = assets.zip(inputPaths) { asset, path ->
            MediaGenerationInput.Image(url = path, role = asset.role)
        },
        count = supported.count,
        resolution = supported.resolution,
        aspectRatio = supported.aspectRatio,
        watermark = supported.watermark,
        seed = supported.seed,
        promptEnhancement = supported.promptEnhancement,
    )
}

/** 会话还没有标题时，用第一条提示词的开头命名。 */
fun deriveMediaCreationTitle(prompt: String): String =
    prompt.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty().take(TITLE_MAX_LENGTH)

private const val TITLE_MAX_LENGTH = 24
