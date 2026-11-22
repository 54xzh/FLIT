package me.rerere.rikkahub.service

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.rerere.common.http.await
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.mediagen.model.MediaGenerationModel
import me.rerere.mediagen.model.MediaGenerationOutput
import me.rerere.mediagen.model.MediaGenerationStatus
import me.rerere.mediagen.model.MediaGenerationTask
import me.rerere.mediagen.provider.MediaGenerationManager
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.mediagen.provider.capabilities
import me.rerere.mediagen.provider.providers.MediaGenerationApiException
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.MEDIA_CREATION_NOTIFICATION_CHANNEL_ID
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.MediaCreationFiles
import me.rerere.rikkahub.data.model.MediaCreationAsset
import me.rerere.rikkahub.data.model.MediaCreationOutput
import me.rerere.rikkahub.data.model.MediaCreationParams
import me.rerere.rikkahub.data.model.MediaCreationRecord
import me.rerere.rikkahub.data.model.MediaCreationStatus
import me.rerere.rikkahub.data.model.buildMediaGenerationRequest
import me.rerere.rikkahub.data.model.deriveMediaCreationTitle
import me.rerere.rikkahub.data.model.supportedBy
import me.rerere.rikkahub.data.repository.MediaCreationRepository
import okhttp3.Headers.Companion.toHeaders
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration
import kotlin.uuid.Uuid

private const val TAG = "MediaCreationService"

/**
 * 一次提交的内容。[assets] 可以指向任何已有的本地文件，提交时会复制一份到新记录自己的目录下。
 * [nodeId] 非空时新记录成为时间线上那一项的新版本，否则另起一项。
 */
data class MediaCreationSubmission(
    val sessionId: Uuid,
    val nodeId: Uuid? = null,
    val provider: MediaGenerationProviderSetting,
    val model: MediaGenerationModel,
    val prompt: String,
    val params: MediaCreationParams,
    val assets: List<MediaCreationAsset>,
)

/**
 * 媒体创作的生图任务调度服务。每条记录一个协程，挂在应用级作用域上，
 * 离开页面后继续运行并由 [MediaCreationForegroundService] 保活。
 */
class MediaCreationService(
    private val context: Application,
    private val appScope: AppScope,
    private val settingsStore: SettingsStore,
    private val repository: MediaCreationRepository,
    private val manager: MediaGenerationManager,
    private val okHttpClient: OkHttpClient,
) {
    private val jobs = ConcurrentHashMap<Uuid, Job>()

    suspend fun submit(submission: MediaCreationSubmission): MediaCreationRecord = inAppScope {
        val capabilities = submission.provider.capabilities(submission.model.kind)
            ?: error(context.getString(R.string.media_creation_error_kind_unsupported, submission.provider.name))
        val recordId = Uuid.random()
        val assets = submission.assets.supportedBy(capabilities)
        val record = MediaCreationRecord(
            id = recordId,
            sessionId = submission.sessionId,
            nodeId = submission.nodeId ?: Uuid.random(),
            providerId = submission.provider.id,
            providerName = submission.provider.name,
            modelId = submission.model.modelId,
            kind = submission.model.kind,
            prompt = submission.prompt.trim(),
            params = submission.params.supportedBy(capabilities),
            inputs = copyInputs(submission.sessionId, recordId, assets),
        )
        val job = register(record.id, record.sessionId)
            ?: error(context.getString(R.string.media_creation_error_task_exists))
        try {
            repository.insertRecord(record)
            repository.updateSession(record.sessionId) { session ->
                session.copy(
                    title = session.title.ifBlank { deriveMediaCreationTitle(record.prompt) },
                    updateAt = Instant.now(),
                )
            }
        } catch (e: Throwable) {
            jobs.remove(record.id, job)
            job.cancel()
            withContext(Dispatchers.IO) { repository.recordDir(record.sessionId, record.id).deleteRecursively() }
            throw e
        }
        job.start()
        record
    }

    suspend fun retry(recordId: Uuid) = inAppScope {
        val existing = repository.getRecord(recordId) ?: return@inAppScope
        val resumeDownload = withContext(Dispatchers.IO) { hasPendingOutputs(existing) }
        val job = register(recordId, existing.sessionId) ?: return@inAppScope
        var started = false
        try {
            val record = repository.updateRecord(recordId) { record ->
                if (record.status == MediaCreationStatus.SUCCEEDED) {
                    record
                } else {
                    record.copy(
                        status = when {
                            resumeDownload -> MediaCreationStatus.DOWNLOADING
                            record.taskId != null -> MediaCreationStatus.RUNNING
                            else -> MediaCreationStatus.PREPARING
                        },
                        error = null,
                        outputs = emptyList(),
                    )
                }
            }
            if (record != null && record.status != MediaCreationStatus.SUCCEEDED) {
                job.start()
                started = true
            }
        } finally {
            if (!started) {
                jobs.remove(recordId, job)
                job.cancel()
            }
        }
    }

    suspend fun cancel(recordId: Uuid) = inAppScope {
        jobs[recordId]?.cancelAndJoin()
        repository.updateRecord(recordId) { record ->
            if (record.status.isActive) record.copy(status = MediaCreationStatus.CANCELLED) else record
        }
    }

    suspend fun deleteRecord(recordId: Uuid) = inAppScope {
        jobs[recordId]?.cancelAndJoin()
        repository.getRecord(recordId)?.let { repository.deleteRecord(it) }
    }

    suspend fun deleteNodes(sessionId: Uuid, nodeIds: Collection<Uuid>): List<Uuid> = inAppScope {
        nodeIds.flatMap { nodeId ->
            val versions = repository.getVersionIds(nodeId)
            versions.forEach { jobs[it]?.cancelAndJoin() }
            repository.deleteNode(sessionId, nodeId)
            versions
        }
    }

    suspend fun deleteSession(sessionId: Uuid) = inAppScope {
        repository.getRecordsOfSession(sessionId).forEach { jobs[it.id]?.cancelAndJoin() }
        repository.deleteSession(sessionId)
    }

    /**
     * 进程启动后接管上次未完成的记录：有服务端任务 ID 或已持久化待下载结果的继续完成，其余标记为失败。
     */
    fun resumePending() {
        appScope.launch(Dispatchers.IO) {
            runCatching {
                repository.getActiveRecords().forEach { record ->
                    if (jobs.containsKey(record.id)) return@forEach
                    if (record.taskId != null || hasPendingOutputs(record)) {
                        register(record.id, record.sessionId)?.start()
                    } else {
                        repository.updateRecord(record.id) {
                            it.copy(
                                status = MediaCreationStatus.FAILED,
                                error = context.getString(R.string.media_creation_error_interrupted),
                            )
                        }
                    }
                }
            }.onFailure {
                Log.e(TAG, "resumePending failed", it)
            }
        }
    }

    internal fun register(recordId: Uuid, sessionId: Uuid): Job? {
        val job = appScope.launch(start = CoroutineStart.LAZY) {
            val foreground = MediaCreationForegroundService.acquire(context, recordId, sessionId)
            try {
                run(recordId)
            } finally {
                if (foreground) MediaCreationForegroundService.release(context, recordId)
            }
        }
        if (jobs.putIfAbsent(recordId, job) != null) {
            job.cancel()
            return null
        }
        // CoroutineStart.LAZY 在尚未 start() 前被取消时协程体不会执行，必须用 invokeOnCompletion 兜底清理
        job.invokeOnCompletion {
            jobs.remove(recordId, job)
        }
        return job
    }

    internal fun isTracked(recordId: Uuid): Boolean = jobs.containsKey(recordId)

    private suspend fun run(recordId: Uuid) {
        try {
            generate(recordId)
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            Log.e(TAG, "Generation $recordId failed", e)
            repository.updateRecord(recordId) {
                it.copy(status = MediaCreationStatus.FAILED, error = e.toDisplayMessage())
            }
        }
        repository.getRecord(recordId)?.let(::notifyFinished)
    }

    private suspend fun generate(recordId: Uuid) {
        val record = repository.getRecord(recordId) ?: return
        val settings = settingsStore.settingsFlow.first { !it.init }
        val setting = settings.mediaGenerationProviders.find { it.id == record.providerId }
            ?: error(context.getString(R.string.media_creation_error_provider_deleted, record.providerName))
        val model = MediaGenerationModel(modelId = record.modelId, kind = record.kind)

        // 若上次生图已成功拿到结果地址、只是下载失败/中断，直接复用已保存的结果继续下载，避免重复扣费
        val savedPending = loadPendingOutputs(record)
        val pendingOutputs = if (savedPending != null) {
            savedPending
        } else {
            val task = if (record.taskId != null) {
                awaitTask(setting, model, record.id, record.taskId, since = record.updateAt)
            } else {
                val created = create(setting, model, record)
                if (created.isTerminal) {
                    created
                } else {
                    withContext(NonCancellable) {
                        repository.updateRecord(record.id) {
                            it.copy(taskId = created.id, status = created.status.toCreationStatus(it.status))
                        }
                    }
                    delay(POLL_INTERVAL)
                    awaitTask(setting, model, record.id, created.id, since = Instant.now())
                }
            }

            if (task.status != MediaGenerationStatus.SUCCEEDED) {
                repository.updateRecord(record.id) {
                    it.copy(status = MediaCreationStatus.FAILED, taskId = null, error = task.failureMessage(context))
                }
                return
            }

            // 拿到生成结果后立刻把内联字节落盘并持久化待下载清单，防止后续下载失败重试时再次触发扣费
            withContext(NonCancellable + Dispatchers.IO) {
                persistPendingOutputs(record, task.outputs)
            }
        }

        repository.updateRecord(record.id) { it.copy(status = MediaCreationStatus.DOWNLOADING) }
        val outputs = downloadPendingOutputs(setting, record, pendingOutputs)
        withContext(NonCancellable) {
            repository.updateRecord(record.id) {
                if (outputs.isEmpty()) {
                    it.copy(
                        status = MediaCreationStatus.FAILED,
                        taskId = null,
                        error = context.getString(R.string.media_creation_error_no_output),
                    )
                } else {
                    it.copy(status = MediaCreationStatus.SUCCEEDED, outputs = outputs, error = null)
                }
            }
            withContext(Dispatchers.IO) { clearPendingOutputs(record) }
        }
    }

    private suspend fun create(
        setting: MediaGenerationProviderSetting,
        model: MediaGenerationModel,
        record: MediaCreationRecord,
    ): MediaGenerationTask {
        val capabilities = setting.capabilities(record.kind)
            ?: error(context.getString(R.string.media_creation_error_kind_unsupported, setting.name))
        val inputPaths = record.inputs.map { repository.resolve(it.path).absolutePath }
        repository.updateRecord(record.id) { it.copy(status = MediaCreationStatus.RUNNING) }
        val request = buildMediaGenerationRequest(record.prompt, record.params, record.inputs, inputPaths, capabilities)
        return manager.create(setting, model, request).getOrElse {
            currentCoroutineContext().ensureActive()
            throw it
        }
    }

    private suspend fun awaitTask(
        setting: MediaGenerationProviderSetting,
        model: MediaGenerationModel,
        recordId: Uuid,
        taskId: String,
        since: Instant,
    ): MediaGenerationTask {
        val deadline = since + MAX_WAIT.toJavaDuration()
        var failures = 0
        while (true) {
            val result = manager.query(setting, model, taskId)
            currentCoroutineContext().ensureActive()
            result.onSuccess { task ->
                failures = 0
                if (task.isTerminal) return task
                repository.updateRecord(recordId) { it.copy(status = task.status.toCreationStatus(it.status)) }
            }.onFailure { error ->
                failures++
                Log.w(TAG, "Query $taskId failed ($failures)", error)
                if (!error.isRetryable() || failures >= MAX_QUERY_FAILURES) throw error
            }
            check(Instant.now() < deadline) { context.getString(R.string.media_creation_error_timeout) }
            delay(pollDelay(failures))
        }
    }

    private suspend fun copyInputs(
        sessionId: Uuid,
        recordId: Uuid,
        assets: List<MediaCreationAsset>,
    ): List<MediaCreationAsset> = withContext(Dispatchers.IO) {
        if (assets.isEmpty()) return@withContext emptyList()
        val dir = repository.recordDir(sessionId, recordId)
        try {
            dir.mkdirs()
            assets.mapIndexed { index, asset ->
                val source = repository.resolve(asset.path)
                check(source.isFile) { context.getString(R.string.media_creation_error_asset_missing) }
                val target = File(dir, "in_$index.${source.extension.ifEmpty { "bin" }}")
                source.copyTo(target, overwrite = true)
                asset.copy(path = repository.relativePath(target))
            }
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
    }

    private fun pendingOutputsFile(record: MediaCreationRecord): File =
        File(repository.recordDir(record.sessionId, record.id), PENDING_OUTPUTS_FILE)

    private fun hasPendingOutputs(record: MediaCreationRecord): Boolean =
        pendingOutputsFile(record).isFile

    private suspend fun loadPendingOutputs(record: MediaCreationRecord): List<PendingDownloadOutput>? =
        withContext(Dispatchers.IO) {
            val file = pendingOutputsFile(record)
            if (!file.isFile) return@withContext null
            runCatching {
                JsonInstant.decodeFromString<List<PendingDownloadOutput>>(file.readText())
            }.getOrNull()
        }

    private fun persistPendingOutputs(
        record: MediaCreationRecord,
        outputs: List<MediaGenerationOutput>,
    ): List<PendingDownloadOutput> {
        val dir = repository.recordDir(record.sessionId, record.id).apply { mkdirs() }
        val pending = outputs.mapIndexedNotNull { index, output ->
            val data = output.data
            val url = output.url
            if (data == null && url == null) return@mapIndexedNotNull null
            val fileName = "$OUTPUT_PREFIX$index.${output.fileExtension()}"
            if (data != null) {
                val target = File(dir, fileName)
                val partial = File(dir, fileName + MediaCreationFiles.PARTIAL_SUFFIX)
                partial.writeBytes(data)
                if (!partial.renameTo(target)) {
                    partial.delete()
                    target.writeBytes(data)
                }
            }
            PendingDownloadOutput(
                fileName = fileName,
                url = url,
                mimeType = output.mimeType,
            )
        }
        if (pending.isNotEmpty()) {
            val file = pendingOutputsFile(record)
            val tmp = File(dir, PENDING_OUTPUTS_FILE + MediaCreationFiles.PARTIAL_SUFFIX)
            tmp.writeText(JsonInstant.encodeToString(pending))
            if (!tmp.renameTo(file)) {
                tmp.delete()
                file.writeText(JsonInstant.encodeToString(pending))
            }
        }
        return pending
    }

    private fun clearPendingOutputs(record: MediaCreationRecord) {
        pendingOutputsFile(record).delete()
    }

    private suspend fun downloadPendingOutputs(
        setting: MediaGenerationProviderSetting,
        record: MediaCreationRecord,
        pendingOutputs: List<PendingDownloadOutput>,
    ): List<MediaCreationOutput> = withContext(Dispatchers.IO) {
        val dir = repository.recordDir(record.sessionId, record.id).apply { mkdirs() }
        // 只清掉残留的未完成临时文件，保留已成功写入的 out_* 文件以便断点续传
        dir.listFiles { file -> file.name.endsWith(MediaCreationFiles.PARTIAL_SUFFIX) }?.forEach { it.delete() }

        pendingOutputs.mapIndexedNotNull { index, pending ->
            val file = File(dir, pending.fileName)
            if (!file.isFile || file.length() <= 0L) {
                val url = pending.url ?: return@mapIndexedNotNull null
                Log.i(TAG, "Downloading output $index (${pending.mimeType}) from $url")
                download(setting, url, file)
                Log.i(TAG, "Downloaded output $index: ${file.length()} bytes -> ${file.name}")
            }

            val info = MediaCreationFiles.imageInfo(file)
            MediaCreationOutput(
                path = repository.relativePath(file),
                mimeType = pending.mimeType,
                width = info?.width,
                height = info?.height,
            )
        }
    }

    private suspend fun download(
        setting: MediaGenerationProviderSetting,
        url: String,
        target: File,
        attempts: Int = DOWNLOAD_ATTEMPTS,
    ) {
        val request = Request.Builder().url(url).headers(setting.downloadHeaders(url).toHeaders()).build()
        var attempt = 0
        while (true) {
            attempt++
            try {
                downloadOnce(request, target)
                return
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (attempt >= attempts) throw e
                Log.w(TAG, "Download failed ($attempt/$attempts)", e)
                delay(POLL_INTERVAL)
            }
        }
    }

    private suspend fun downloadOnce(request: Request, target: File) {
        val partial = File(target.parentFile, target.name + MediaCreationFiles.PARTIAL_SUFFIX)
        val call = okHttpClient.newCall(request)
        try {
            coroutineScope {
                val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        call.cancel()
                    }
                }
                call.await().use { response ->
                    check(response.isSuccessful) {
                        context.getString(R.string.media_creation_error_download_failed, response.code)
                    }
                    response.body.byteStream().use { input ->
                        partial.outputStream().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                }
                canceller.cancel()
            }
            check(partial.renameTo(target)) { context.getString(R.string.media_creation_error_save_failed) }
        } finally {
            partial.delete()
        }
    }

    private fun notifyFinished(record: MediaCreationRecord) {
        if (record.status != MediaCreationStatus.SUCCEEDED && record.status != MediaCreationStatus.FAILED) return
        if (ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val succeeded = record.status == MediaCreationStatus.SUCCEEDED
        val titleRes = if (succeeded) {
            R.string.media_creation_notification_image_succeeded
        } else {
            R.string.media_creation_notification_image_failed
        }
        val notification = NotificationCompat.Builder(context, MEDIA_CREATION_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(titleRes))
            .setContentText(
                record.error?.takeIf { record.status == MediaCreationStatus.FAILED }
                    ?: record.prompt.ifBlank { record.modelId }
            )
            .setAutoCancel(true)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(MediaCreationForegroundService.sessionPendingIntent(context, record.sessionId.toString()))
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(record.id.hashCode(), notification)
        }.onFailure {
            Log.e(TAG, "Failed to post media creation notification", it)
        }
    }

    private suspend fun <T> inAppScope(block: suspend () -> T): T = appScope.async { block() }.await()

    companion object {
        private const val OUTPUT_PREFIX = "out_"
        private const val PENDING_OUTPUTS_FILE = "pending_outputs.json"
        private const val DOWNLOAD_ATTEMPTS = 3
        private const val MAX_QUERY_FAILURES = 20
        private val POLL_INTERVAL = 5.seconds
        private val MAX_POLL_INTERVAL = 60.seconds
        private val MAX_WAIT = 24.hours

        private fun pollDelay(failures: Int): Duration =
            (POLL_INTERVAL * (1 shl failures.coerceIn(0, 4))).coerceAtMost(MAX_POLL_INTERVAL)
    }
}

@Serializable
internal data class PendingDownloadOutput(
    val fileName: String,
    val url: String? = null,
    val mimeType: String,
)

private fun MediaGenerationStatus.toCreationStatus(current: MediaCreationStatus): MediaCreationStatus = when (this) {
    MediaGenerationStatus.QUEUED -> MediaCreationStatus.QUEUED
    MediaGenerationStatus.RUNNING -> MediaCreationStatus.RUNNING
    else -> current.takeIf { it == MediaCreationStatus.QUEUED } ?: MediaCreationStatus.RUNNING
}

private fun MediaGenerationTask.failureMessage(context: Context): String {
    val reason = error?.let { error -> listOfNotNull(error.code, error.message).joinToString("：") }
    return reason?.takeIf(String::isNotBlank) ?: when (status) {
        MediaGenerationStatus.CANCELLED -> context.getString(R.string.media_creation_error_cancelled_remotely)
        MediaGenerationStatus.EXPIRED -> context.getString(R.string.media_creation_error_expired)
        else -> context.getString(R.string.media_creation_status_failed)
    }
}

private fun Throwable.isRetryable(): Boolean =
    this !is MediaGenerationApiException || statusCode !in 400..499 || statusCode == 408 || statusCode == 429

private fun Throwable.toDisplayMessage(): String = when (this) {
    is MediaGenerationApiException -> listOfNotNull("HTTP $statusCode", code, message).joinToString(" · ")
    else -> message?.takeIf(String::isNotBlank) ?: javaClass.simpleName
}

private fun MediaGenerationOutput.fileExtension(): String = when (mimeType.lowercase()) {
    "image/png" -> "png"
    "image/jpeg" -> "jpg"
    "image/webp" -> "webp"
    "image/gif" -> "gif"
    "image/svg+xml" -> "svg"
    else -> url?.urlExtension() ?: "png"
}

private fun String.urlExtension(): String? =
    substringBefore('?').substringAfterLast('/').substringAfterLast('.', "")
        .lowercase()
        .takeIf { it.length in 2..4 && it.all(Char::isLetterOrDigit) }
