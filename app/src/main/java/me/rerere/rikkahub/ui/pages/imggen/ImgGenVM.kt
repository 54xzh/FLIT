package me.rerere.rikkahub.ui.pages.imggen

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.rerere.ai.provider.ImageEditParams
import me.rerere.ai.provider.ImageGenerationMethod
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.ImageGenerationItem
import me.rerere.ai.ui.ImageQuality
import me.rerere.ai.ui.ImageSizeOptions
import me.rerere.ai.ui.ResolutionTier
import me.rerere.common.android.appTempFolder
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.db.entity.GenMediaEntity
import me.rerere.rikkahub.data.repository.GenMediaRepository
import me.rerere.rikkahub.utils.ImageUtils
import me.rerere.rikkahub.utils.createImageFileFromBase64
import me.rerere.rikkahub.utils.getImagesDir
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.Uuid

@Serializable
data class GeneratedImage(
    val id: Int,
    val prompt: String,
    val filePath: String,
    val timestamp: Long,
    val model: String
)

// 模型名可能含 "/"（如 OpenRouter 的 vendor/model），直接拼进文件名会变成子目录
internal fun String.toSafeImageFileNamePart(): String = replace(Regex("""[\\/:*?"<>|]"""), "_")

internal fun resolveGenMediaFilePath(imagesDir: File, entity: GenMediaEntity): String {
    val name = entity.path.removePrefix("images/")
    val file = File(imagesDir, name)
    // 旧版本直接把含 "/" 的模型名拼进文件名，图片实际落在子目录里，而记录只存了最后一段
    return if (file.exists() || '/' !in entity.modelId) {
        file.absolutePath
    } else {
        File(imagesDir, "${entity.createAt}_${entity.modelId.substringBeforeLast('/')}/$name").absolutePath
    }
}

private fun GenMediaEntity.toGeneratedImage(context: Application): GeneratedImage {
    val imagesDir = context.getImagesDir()
    val fullPath = resolveGenMediaFilePath(imagesDir, this)

    return GeneratedImage(
        id = this.id,
        prompt = this.prompt,
        filePath = fullPath,
        timestamp = this.createAt,
        model = this.modelId
    )
}

class ImgGenVM(
    context: Application,
    val settingsStore: SettingsStore,
    val providerManager: ProviderManager,
    val genMediaRepository: GenMediaRepository,
) : AndroidViewModel(context) {
    private val _prompt = MutableStateFlow("")
    val prompt: StateFlow<String> = _prompt

    private val _numberOfImages = MutableStateFlow(1)
    val numberOfImages: StateFlow<Int> = _numberOfImages

    private val _sizeOptions = MutableStateFlow(ImageSizeOptions())
    val sizeOptions: StateFlow<ImageSizeOptions> = _sizeOptions

    private val _referenceImages = MutableStateFlow<List<String>>(emptyList())
    val referenceImages: StateFlow<List<String>> = _referenceImages

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating
    private var cancelJob: Job? = null

    private val _isDeletingImages = MutableStateFlow(false)
    val isDeletingImages: StateFlow<Boolean> = _isDeletingImages

    private var sessionToken = 0L
    private val activeImportJobs = mutableSetOf<Job>()
    private val inFlightRefCounts = mutableMapOf<String, Int>()
    private val pendingDeleteRefPaths = mutableSetOf<String>()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _currentGeneratedImages = MutableStateFlow<List<GeneratedImage>>(emptyList())
    val currentGeneratedImages: StateFlow<List<GeneratedImage>> = _currentGeneratedImages

    val pager = Pager(
        config = PagingConfig(pageSize = 20, enablePlaceholders = false),
        pagingSourceFactory = { genMediaRepository.getAllMedia() }
    )
    val generatedImages: Flow<PagingData<GeneratedImage>> = pager.flow
        .map { pagingData ->
            pagingData.map { entity -> entity.toGeneratedImage(getApplication()) }
        }
        .cachedIn(viewModelScope)

    fun updatePrompt(prompt: String) {
        _prompt.value = prompt
    }

    fun updateNumberOfImages(count: Int) {
        _numberOfImages.value = count.coerceIn(1, 4)
    }

    fun updateAspectRatio(ratio: String) {
        _sizeOptions.value = _sizeOptions.value.copy(aspectRatio = ratio, customSize = "")
    }

    fun updateResolutionTier(tier: ResolutionTier) {
        _sizeOptions.value = _sizeOptions.value.copy(resolutionTier = tier, customSize = "")
    }

    fun updateQuality(quality: ImageQuality) {
        _sizeOptions.value = _sizeOptions.value.copy(quality = quality)
    }

    fun updateCustomSize(customSize: String) {
        _sizeOptions.value = _sizeOptions.value.copy(customSize = customSize)
    }

    fun importReferenceImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val context = getApplication<Application>()
        val targetSession = sessionToken
        lateinit var job: Job
        job = viewModelScope.launch {
            val createdPaths = mutableListOf<String>()
            try {
                val paths = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri ->
                        ensureActive()
                        try {
                            val bitmap = ImageUtils.loadOptimizedBitmap(context, uri, maxSize = 2048)
                                ?: error("Failed to decode image")
                            try {
                                val dir = context.appTempFolder.apply { mkdirs() }
                                val file = File(dir, "imggen_ref_${Uuid.random()}.png")
                                file.outputStream().use { out ->
                                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                                }
                                file.absolutePath.also { createdPaths.add(it) }
                            } finally {
                                bitmap.recycle()
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to import reference image $uri", e)
                            null
                        }
                    }
                }
                if (targetSession != sessionToken) {
                    deleteReferenceFiles(paths)
                    return@launch
                }
                addReferenceImages(paths)
            } catch (e: CancellationException) {
                if (createdPaths.isNotEmpty()) {
                    deleteReferenceFiles(createdPaths.toList())
                }
                throw e
            } finally {
                activeImportJobs.remove(job)
            }
        }
        activeImportJobs.add(job)
    }

    fun addReferenceImages(paths: List<String>) {
        if (paths.isEmpty()) return
        val merged = (_referenceImages.value + paths).distinct()
        val kept = merged.take(MAX_REFERENCE_IMAGES)
        val dropped = merged.drop(MAX_REFERENCE_IMAGES)
        _referenceImages.value = kept
        if (dropped.isNotEmpty()) {
            deleteReferenceFiles(dropped)
        }
    }

    fun removeReferenceImage(path: String) {
        _referenceImages.value = _referenceImages.value.filterNot { it == path }
        deleteReferenceFiles(listOf(path))
    }

    fun clearReferenceImages() {
        val current = _referenceImages.value
        _referenceImages.value = emptyList()
        if (current.isNotEmpty()) {
            deleteReferenceFiles(current)
        }
    }

    fun startNewSession() {
        sessionToken += 1
        activeImportJobs.toList().forEach { it.cancel() }
        activeImportJobs.clear()
        cancelJob?.cancel()
        clearReferenceImages()
        _prompt.value = ""
        _currentGeneratedImages.value = emptyList()
        _error.value = null
        _isGenerating.value = false
    }

    fun clearError() {
        _error.value = null
    }

    fun generateImage() {
        if (prompt.value.isBlank()) return
        cancelJob?.cancel()
        val requestPrompt = _prompt.value
        val sourceImages = _referenceImages.value.toList()
        retainInFlightReferencePaths(sourceImages)

        cancelJob = viewModelScope.launch {
            try {
                _isGenerating.value = true
                _error.value = null
                _currentGeneratedImages.value = emptyList()

                val settings = settingsStore.settingsFlow.first { !it.init }
                val model = settings.findModelById(settings.imageGenerationModelId)
                    ?: throw IllegalStateException("No model selected")

                val provider = model.findProvider(settings.providers)
                    ?: throw IllegalStateException("Provider not found")

                val method = model.imageGenerationMethod ?: ImageGenerationMethod.DIFFUSION

                val items = when (method) {
                    ImageGenerationMethod.MULTIMODAL -> {
                        generateImageViaChat(model, provider, requestPrompt, sourceImages)
                    }

                    ImageGenerationMethod.DIFFUSION -> {
                        val aiProvider = providerManager.getProviderByType(provider)
                        if (sourceImages.isNotEmpty()) {
                            val params = ImageEditParams(
                                model = model,
                                prompt = requestPrompt,
                                images = sourceImages,
                                numOfImages = _numberOfImages.value,
                                sizeOptions = _sizeOptions.value,
                                customHeaders = model.customHeaders,
                                customBody = model.customBodies,
                            )
                            aiProvider.editImage(provider, params).items
                        } else {
                            val params = ImageGenerationParams(
                                model = model,
                                prompt = requestPrompt,
                                numOfImages = _numberOfImages.value,
                                sizeOptions = _sizeOptions.value,
                                customHeaders = model.customHeaders,
                                customBody = model.customBodies,
                            )
                            aiProvider.generateImage(provider, params).items
                        }
                    }
                }

                val newImages = mutableListOf<GeneratedImage>()
                items.forEachIndexed { index, item ->
                    val imageFile = saveImageToStorage(
                        item = item,
                        prompt = requestPrompt,
                        modelName = model.displayName,
                        index = index,
                    )
                    newImages.add(
                        GeneratedImage(
                            id = 0,
                            prompt = requestPrompt,
                            filePath = imageFile.absolutePath,
                            timestamp = System.currentTimeMillis(),
                            model = model.displayName,
                        )
                    )
                }

                _currentGeneratedImages.value = newImages
            } catch (e: Exception) {
                if (e is CancellationException) return@launch
                Log.e(TAG, "Failed to generate image", e)
                _error.value = e.message ?: "Unknown error occurred"
            } finally {
                releaseInFlightReferencePaths(sourceImages)
                _isGenerating.value = false
            }
        }
    }

    /**
     * Generate image via chat/text generation API for multimodal models.
     */
    private suspend fun generateImageViaChat(
        model: Model,
        provider: ProviderSetting,
        requestPrompt: String,
        sourceImages: List<String>,
    ): List<ImageGenerationItem> {
        val modelWithImageOutput = model.copy(
            outputModalities = model.outputModalities + Modality.IMAGE
        )

        val params = TextGenerationParams(
            model = modelWithImageOutput,
            temperature = null,
            topP = null,
            maxTokens = null,
            tools = emptyList(),
            reasoningLevel = me.rerere.ai.core.ReasoningLevel.AUTO,
            customHeaders = model.customHeaders,
            customBody = model.customBodies,
        )

        val imageParts = withContext(Dispatchers.IO) {
            sourceImages.mapNotNull { path ->
                runCatching {
                    val file = File(path)
                    if (!file.exists()) return@runCatching null
                    val bytes = file.readBytes()
                    val base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    val mimeType = when (file.extension.lowercase()) {
                        "jpg", "jpeg" -> "image/jpeg"
                        "webp" -> "image/webp"
                        else -> "image/png"
                    }
                    me.rerere.ai.ui.UIMessagePart.Image(url = "data:$mimeType;base64,$base64")
                }.onFailure {
                    Log.e(TAG, "Failed to read reference image $path", it)
                }.getOrNull()
            }
        }

        val parts = imageParts + me.rerere.ai.ui.UIMessagePart.Text(requestPrompt)
        val messages = listOf(
            me.rerere.ai.ui.UIMessage(
                role = me.rerere.ai.core.MessageRole.USER,
                parts = parts,
            )
        )

        val result = providerManager.getProviderByType(provider)
            .generateText(provider, messages, params)

        val images = mutableListOf<ImageGenerationItem>()
        result.choices.forEach { choice ->
            choice.message?.parts?.forEach { part ->
                if (part is me.rerere.ai.ui.UIMessagePart.Image) {
                    images.add(
                        ImageGenerationItem(
                            data = part.url,
                            mimeType = "image/png",
                        )
                    )
                }
            }
        }

        if (images.isEmpty()) {
            throw IllegalStateException("No images generated. The model may not support image output or the prompt was rejected.")
        }

        return images
    }

    fun cancelGeneration() {
        cancelJob?.cancel()
    }

    private suspend fun saveImageToStorage(
        item: ImageGenerationItem,
        prompt: String,
        modelName: String,
        index: Int,
    ): File = withContext(Dispatchers.IO) {
        val context = getApplication<Application>()
        val imagesDir = context.getImagesDir()

        val timestamp = System.currentTimeMillis()
        val filename = "${timestamp}_${modelName.toSafeImageFileNamePart()}_$index.png"
        val imageFile = File(imagesDir, filename)

        val createdFile = context.createImageFileFromBase64(item.data, imageFile.absolutePath)

        val relativePath = "images/${imageFile.name}"
        val entity = GenMediaEntity(
            path = relativePath,
            modelId = modelName,
            prompt = prompt,
            createAt = timestamp,
        )
        genMediaRepository.insertMedia(entity)

        createdFile
    }

    fun deleteImage(image: GeneratedImage) {
        viewModelScope.launch {
            try {
                genMediaRepository.deleteMedia(image.id)
                withContext(Dispatchers.IO) {
                    val file = File(image.filePath)
                    if (file.exists()) {
                        file.delete()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete image", e)
                _error.value = "Failed to delete image"
            }
        }
    }

    suspend fun deleteImages(images: List<GeneratedImage>): List<GeneratedImage> {
        val job = viewModelScope.async(Dispatchers.IO) {
            _isDeletingImages.value = true
            try {
                images.filter { image ->
                    try {
                        // 先删数据库记录再删文件，避免中途取消时图库留下打不开的空白条目
                        genMediaRepository.deleteMedia(image.id)
                        val file = File(image.filePath)
                        if (file.exists() && !file.delete()) {
                            Log.w(TAG, "Deleted DB record ${image.id} but failed to delete file: ${image.filePath}")
                        }
                        false
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to delete image ${image.id}", e)
                        true
                    }
                }
            } finally {
                _isDeletingImages.value = false
            }
        }
        return job.await()
    }

    private fun retainInFlightReferencePaths(paths: List<String>) {
        paths.forEach { path ->
            inFlightRefCounts[path] = (inFlightRefCounts[path] ?: 0) + 1
        }
    }

    private fun releaseInFlightReferencePaths(paths: List<String>) {
        val readyToDelete = mutableListOf<String>()
        paths.forEach { path ->
            val remaining = (inFlightRefCounts[path] ?: 0) - 1
            if (remaining <= 0) {
                inFlightRefCounts.remove(path)
                if (pendingDeleteRefPaths.remove(path)) {
                    readyToDelete.add(path)
                }
            } else {
                inFlightRefCounts[path] = remaining
            }
        }
        if (readyToDelete.isNotEmpty()) {
            deleteFilesImmediately(readyToDelete)
        }
    }

    private fun deleteReferenceFiles(paths: List<String>) {
        val immediate = mutableListOf<String>()
        paths.forEach { path ->
            if ((inFlightRefCounts[path] ?: 0) > 0) {
                pendingDeleteRefPaths.add(path)
            } else {
                immediate.add(path)
            }
        }
        if (immediate.isNotEmpty()) {
            deleteFilesImmediately(immediate)
        }
    }

    private fun deleteFilesImmediately(paths: List<String>) {
        viewModelScope.launch(Dispatchers.IO) {
            paths.forEach { path ->
                runCatching {
                    val file = File(path)
                    if (file.exists()) file.delete()
                }
            }
        }
    }

    override fun onCleared() {
        val files = (_referenceImages.value + pendingDeleteRefPaths).distinct()
        if (files.isNotEmpty()) {
            files.forEach { path -> runCatching { File(path).delete() } }
        }
        super.onCleared()
    }

    companion object {
        private const val TAG = "ImgGenVM"
        const val MAX_REFERENCE_IMAGES = 16
    }
}
