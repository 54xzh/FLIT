package me.rerere.mediagen.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
sealed class MediaGenerationInput {
    abstract val extra: JsonObject

    /**
     * 图像输入支持公网地址、data URI 或本地文件路径：
     * OpenAI 以文件形式上传（只接受本地文件），
     * 火山、阿里和 OpenRouter 把本地文件编码成 data URI 内联进请求，公网地址和 data URI 原样下发。
     */
    @Serializable
    @SerialName("image")
    data class Image(
        val url: String,
        val role: ImageRole = ImageRole.REFERENCE,
        override val extra: JsonObject = JsonObject(emptyMap()),
    ) : MediaGenerationInput()

    /**
     * 尚未进入公共抽象的供应商输入项，原样交给适配器。
     */
    @Serializable
    @SerialName("raw")
    data class Raw(
        val value: JsonObject,
        override val extra: JsonObject = JsonObject(emptyMap()),
    ) : MediaGenerationInput()
}

@Serializable
enum class ImageRole {
    @SerialName("first_frame")
    FIRST_FRAME,

    @SerialName("last_frame")
    LAST_FRAME,

    @SerialName("reference")
    REFERENCE,
}
