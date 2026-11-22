package me.rerere.rikkahub.data.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import me.rerere.rikkahub.utils.ImageUtils
import java.io.File
import kotlin.uuid.Uuid

/**
 * 媒体创作用到的本地图片处理：把相册里的素材导入应用目录、读取尺寸。
 * 都是阻塞调用，需要在 Dispatchers.IO 上使用。
 */
object MediaCreationFiles {
    data class MediaInfo(
        val width: Int,
        val height: Int,
    )

    /**
     * 解码并按 EXIF 摆正后重新编码：各家接口对 HEIC、超大尺寸和 EXIF 方向的处理不一致，统一成它们都接受的格式。
     */
    fun importImage(context: Context, uri: Uri, dir: File): File {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_IMAGE_SIZE) sampleSize *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("Unable to read image")
        val bitmap = ImageUtils.correctImageOrientation(context, uri, decoded)
        try {
            val (format, extension) = if (bitmap.hasAlpha()) {
                Bitmap.CompressFormat.PNG to "png"
            } else {
                Bitmap.CompressFormat.JPEG to "jpg"
            }
            dir.mkdirs()
            return File(dir, "${Uuid.random()}.$extension").also { file ->
                file.outputStream().use { bitmap.compress(format, JPEG_QUALITY, it) }
            }
        } finally {
            bitmap.recycle()
        }
    }

    fun imageInfo(file: File): MediaInfo? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return MediaInfo(width = bounds.outWidth, height = bounds.outHeight)
    }

    /** 还没下载完的结果文件带这个后缀，下载完成后改名去掉。 */
    const val PARTIAL_SUFFIX = ".part"

    private const val MAX_IMAGE_SIZE = 4096
    private const val JPEG_QUALITY = 95
}
