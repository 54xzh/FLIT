package me.rerere.rikkahub.ui.pages.mediacreation

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.MediaCreationParams
import me.rerere.rikkahub.data.model.MediaCreationStatus
import me.rerere.rikkahub.utils.getActivity
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val MediaCreationStatus.label: String
    @Composable get() = when (this) {
        MediaCreationStatus.PREPARING -> stringResource(R.string.media_creation_status_preparing)
        MediaCreationStatus.QUEUED -> stringResource(R.string.media_creation_status_queued)
        MediaCreationStatus.RUNNING -> stringResource(R.string.media_creation_status_running)
        MediaCreationStatus.DOWNLOADING -> stringResource(R.string.media_creation_status_downloading)
        MediaCreationStatus.SUCCEEDED -> stringResource(R.string.media_creation_status_succeeded)
        MediaCreationStatus.FAILED -> stringResource(R.string.media_creation_status_failed)
        MediaCreationStatus.CANCELLED -> stringResource(R.string.media_creation_status_cancelled)
    }

@Composable
internal fun MediaCreationParams.summary(): List<String> = listOfNotNull(
    aspectRatio,
    resolution,
    count?.let { stringResource(R.string.media_creation_page_summary_image_count, it) },
    watermark?.let {
        stringResource(
            if (it) R.string.media_creation_page_summary_watermark_on
            else R.string.media_creation_page_summary_watermark_off
        )
    },
    promptEnhancement?.let {
        stringResource(
            if (it) R.string.media_creation_page_param_prompt_enhancement
            else R.string.media_creation_page_summary_prompt_enhancement_off
        )
    },
    seed?.let { stringResource(R.string.media_creation_page_summary_seed, it) },
)

internal data class MediaCreationPresets(
    val resolutions: List<String> = emptyList(),
    val aspectRatios: List<String> = emptyList(),
    val counts: List<Int> = emptyList(),
) {
    val defaults: MediaCreationParams
        get() = MediaCreationParams(
            count = counts.firstOrNull(),
            resolution = resolutions.firstOrNull(),
            aspectRatio = aspectRatios.firstOrNull(),
        )
}

internal fun MediaGenerationProviderSetting.presets(): MediaCreationPresets = when (this) {
    is MediaGenerationProviderSetting.OpenAI -> MediaCreationPresets(
        resolutions = listOf("1024x1024", "1536x1024", "1024x1536"),
        counts = IMAGE_COUNTS,
    )

    is MediaGenerationProviderSetting.Volcengine -> MediaCreationPresets(
        resolutions = listOf("1K", "1.5K", "2K", "3K", "4K"),
    )

    is MediaGenerationProviderSetting.Aliyun -> MediaCreationPresets(
        resolutions = listOf("1024x1024", "1536x1024", "1024x1536", "2048x2048"),
        counts = IMAGE_COUNTS,
    )

    is MediaGenerationProviderSetting.OpenRouter -> MediaCreationPresets(
        resolutions = listOf("1K", "2K", "4K"),
        aspectRatios = listOf("1:1", "3:2", "2:3", "4:3", "3:4", "16:9", "9:16"),
        counts = IMAGE_COUNTS,
    )
}

private val IMAGE_COUNTS = listOf(1, 2, 3, 4)

@Composable
internal fun MediaThumbnail(
    file: File,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = file,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

internal fun Instant.formatShortTime(): String {
    val zone = ZoneId.systemDefault()
    val dt = atZone(zone).toLocalDateTime()
    val today = LocalDate.now(zone)
    return when {
        dt.toLocalDate() == today -> TIME_ONLY_FORMAT.format(dt)
        dt.year == today.year -> MONTH_DAY_TIME_FORMAT.format(dt)
        else -> YEAR_MONTH_DAY_FORMAT.format(dt)
    }
}

private val TIME_ONLY_FORMAT = DateTimeFormatter.ofPattern("HH:mm")
private val MONTH_DAY_TIME_FORMAT = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private val YEAR_MONTH_DAY_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd")

/**
 * 把生成的图片存进系统相册。
 */
internal suspend fun saveMediaToGallery(context: Context, file: File, mimeType: String) = withContext(Dispatchers.IO) {
    check(file.isFile) { context.getString(R.string.media_creation_page_file_missing) }
    val ext = file.extension.ifBlank { "png" }
    val name = "FLIT_${System.currentTimeMillis()}.$ext"
    val directory = Environment.DIRECTORY_PICTURES
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, directory)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error(context.getString(R.string.media_creation_page_gallery_write_failed))
        try {
            val output = resolver.openOutputStream(uri)
                ?: error(context.getString(R.string.media_creation_page_gallery_write_failed))
            output.use { target -> file.inputStream().use { it.copyTo(target) } }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    } else {
        val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
            context.getActivity()?.let { ActivityCompat.requestPermissions(it, arrayOf(permission), 1) }
            error(context.getString(R.string.media_creation_page_storage_permission_required))
        }
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(directory)
        val target = generateSequence(0) { it + 1 }
            .map { if (it == 0) File(dir, name) else File(dir, "${name.substringBeforeLast('.')}_$it.$ext") }
            .first { !it.exists() }
        file.copyTo(target)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType), null)
    }
}

internal fun shareMedia(context: Context, file: File, mimeType: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, null))
}

@Composable
internal fun RenameSessionDialog(
    initialTitle: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.media_creation_page_rename_session)) },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(title) }) {
                Text(stringResource(R.string.confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
