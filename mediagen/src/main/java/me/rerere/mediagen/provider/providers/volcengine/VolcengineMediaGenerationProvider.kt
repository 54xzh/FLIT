package me.rerere.mediagen.provider.providers.volcengine

import me.rerere.mediagen.model.MediaGenerationModel
import me.rerere.mediagen.model.MediaGenerationRequest
import me.rerere.mediagen.model.MediaGenerationTask
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationProvider
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import okhttp3.OkHttpClient

/**
 * 火山方舟：Seedream 图像同步返回结果。
 */
class VolcengineMediaGenerationProvider(
    client: OkHttpClient,
) : MediaGenerationProvider<MediaGenerationProviderSetting.Volcengine> {
    override val id: String = PROVIDER_ID

    private val image = VolcengineImageGeneration(client)

    override suspend fun create(
        setting: MediaGenerationProviderSetting.Volcengine,
        model: MediaGenerationModel,
        request: MediaGenerationRequest,
    ): Result<MediaGenerationTask> = runCatching {
        when (model.kind) {
            MediaKind.IMAGE -> image.create(setting, model, request)
            MediaKind.VIDEO -> throw UnsupportedOperationException("$id does not support VIDEO generation")
        }
    }

    internal companion object {
        const val PROVIDER_ID = "volcengine"
    }
}
