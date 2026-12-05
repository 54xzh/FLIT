package me.rerere.rikkahub.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.WorkspaceDao
import me.rerere.rikkahub.data.db.entity.SafWorkspaceEntity
import me.rerere.rikkahub.data.db.entity.SandboxRootfsStatus
import me.rerere.rikkahub.data.db.entity.SandboxWorkspaceEntity
import me.rerere.rikkahub.data.db.entity.SandboxWorkspaceMountEntity
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.db.entity.WorkspaceType
import me.rerere.rikkahub.data.sync.SANDBOX_RESTORE_SENTINEL
import me.rerere.rikkahub.data.db.entity.toolDefaultNeedsApproval
import me.rerere.rikkahub.data.db.entity.workspaceToolNames
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.TextFilePreviewResult
import me.rerere.rikkahub.utils.readTextFilePreview
import me.rerere.rikkahub.utils.createChatUploadFile
import me.rerere.ai.ui.ToolResultImage
import me.rerere.rikkahub.workspace.SANDBOX_MAX_READ_BYTES
import me.rerere.rikkahub.workspace.SANDBOX_UPLOAD_MOUNT_TARGET
import me.rerere.rikkahub.workspace.SandboxCommandResult
import me.rerere.rikkahub.workspace.SandboxBindMount
import me.rerere.rikkahub.workspace.chatSessionBindMounts
import me.rerere.rikkahub.workspace.chatUploadDir
import me.rerere.rikkahub.workspace.SandboxFileEntry
import me.rerere.rikkahub.workspace.SandboxRootfsInstallProgress
import me.rerere.rikkahub.workspace.SandboxRootfsInstaller
import me.rerere.rikkahub.workspace.SandboxStorageArea
import me.rerere.rikkahub.workspace.SandboxWorkspaceManager
import me.rerere.rikkahub.workspace.SandboxMountPathResolver
import me.rerere.rikkahub.workspace.SandboxMountSource
import me.rerere.rikkahub.workspace.SandboxProcessCoordinator
import me.rerere.rikkahub.workspace.WorkspaceTransferArchive
import me.rerere.rikkahub.workspace.WorkspaceTransferManifest
import me.rerere.rikkahub.workspace.WorkspaceTransferMount
import me.rerere.rikkahub.workspace.WorkspaceTransferProgress
import me.rerere.rikkahub.workspace.WorkspaceTransferStage
import me.rerere.rikkahub.workspace.estimateWorkspaceImportBytes
import me.rerere.rikkahub.service.ChatService
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

private const val TAG = "WorkspaceRepository"

/**
 * 根据已有名称集合，生成不重复的工作区名。
 * 未被占用则原样返回；否则依次尝试 `名字 2`、`名字 3`…（与导入逻辑一致）。
 */
fun uniqueWorkspaceName(
    sourceName: String,
    existingNames: Collection<String>,
    blankFallback: String = "Sandbox",
): String {
    val taken = existingNames.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val fallback = blankFallback.trim()
    val base = sourceName.trim().ifBlank { fallback }.take(200)
    if (base.isEmpty()) error("Workspace name is invalid")
    if (base !in taken) return base
    for (index in 2..10_000) {
        val suffix = " $index"
        val maxBaseLen = (200 - suffix.length).coerceAtLeast(1)
        val candidate = base.take(maxBaseLen).trimEnd() + suffix
        if (candidate !in taken) return candidate
    }
    error("Cannot create a unique workspace name")
}

internal fun normalizeSandboxMountParentPath(rawPath: String): String {
    val normalized = rawPath.replace('\\', '/').trim()
    require(normalized.startsWith('/')) { "Mount path must be absolute" }
    require(!normalized.contains('\u0000')) { "Mount path contains an invalid character" }
    val segments = normalized.split('/').filter { it.isNotBlank() }
    require(segments.isNotEmpty() && segments.first() == "workspace") { "Mount path must be inside /workspace" }
    require(segments.none { it == "." || it == ".." }) { "Mount path is invalid" }
    return "/" + segments.joinToString("/")
}

internal fun normalizeSandboxMountTarget(parentPath: String, rawName: String): String {
    val parent = normalizeSandboxMountParentPath(parentPath)
    val name = rawName.trim().take(200)
    require(name.isNotEmpty()) { "Folder name is required" }
    require(name != "." && name != ".." && !name.contains('/') && !name.contains('\\') && !name.contains('\u0000')) {
        "Folder name is invalid"
    }
    return "$parent/$name"
}

internal fun sandboxMountRelativePath(targetPath: String): String {
    if (targetPath.isBlank()) return ""
    return normalizeSandboxMountParentPath(targetPath).removePrefix("/workspace").trim('/')
}

internal fun uniqueSandboxMountName(sourceName: String, existingNames: Collection<String>): String {
    val taken = existingNames.toSet()
    val base = sourceName.trim().ifBlank { "Mounted folder" }.take(200)
    if (base !in taken) return base
    for (index in 2..10_000) {
        val suffix = " $index"
        val candidate = base.take((200 - suffix.length).coerceAtLeast(1)).trimEnd() + suffix
        if (candidate !in taken) return candidate
    }
    error("Cannot create a unique folder name")
}

enum class SandboxMountIssueReason {
    MISSING_ALL_FILES_ACCESS,
    MISSING_FOLDER_PERMISSION,
    SOURCE_UNAVAILABLE,
}

data class SandboxMountStatus(
    val mount: SandboxWorkspaceMountEntity,
    val workspaceName: String = "",
    val issue: SandboxMountIssueReason?,
) {
    val isAvailable: Boolean get() = issue == null
}

data class SandboxMountHealthSummary(
    val workspaceIds: Set<String> = emptySet(),
    val totalMounts: Int = 0,
    val invalidMounts: List<SandboxMountStatus> = emptyList(),
    val missingAllFilesAccess: Boolean = false,
) {
    val hasIssues: Boolean get() = invalidMounts.isNotEmpty()
}

internal data class ResolvedSandboxBindMounts(
    val bindMounts: List<SandboxBindMount>,
    val skippedMounts: List<SandboxMountStatus>,
)

data class SandboxMountDraft(
    val source: SandboxMountSource,
    val parentPath: String = "/workspace",
    val suggestedName: String,
)

data class Workspace(
    val id: String,
    val name: String,
    val type: WorkspaceType,
    val toolApprovals: String,
    val createdAt: Long,
    val updatedAt: Long,
    val lastAccessAt: Long?,
    val treeUri: String? = null,
    val sandbox: SandboxWorkspaceEntity? = null,
) {
    fun toolApprovalOverrides(): Map<String, Boolean> = runCatching {
        JsonInstant.decodeFromString<Map<String, Boolean>>(toolApprovals)
    }.getOrDefault(emptyMap())

    val sandboxStatus: SandboxRootfsStatus?
        get() = sandbox?.rootfsStatus
}

/** 统一工作区仓库。助手只通过 workspaceId 绑定，类型由这里解析。 */
class WorkspaceRepository(
    private val db: AppDatabase,
    private val dao: WorkspaceDao,
    private val settingsStore: SettingsStore,
    private val context: Context,
    private val sandboxManager: SandboxWorkspaceManager,
    private val rootfsInstaller: SandboxRootfsInstaller,
    private val workspaceTransferArchive: WorkspaceTransferArchive,
    private val conversationRepository: ConversationRepository,
    private val mountPathResolver: SandboxMountPathResolver,
    private val sandboxProcessCoordinator: SandboxProcessCoordinator,
    private val safRepository: SafRepository,
) : KoinComponent {
    private val sandboxLocks = ConcurrentHashMap<String, Mutex>()
    private val workspaceImportMutex = Mutex()
    private val workspaceStorageMutex = Mutex()

    fun listFlow(): Flow<List<Workspace>> = dao.listFlow().map { records ->
        val resolved = mutableListOf<Workspace>()
        for (record in records) {
            resolve(record)?.let(resolved::add)
        }
        resolved
    }

    suspend fun getById(id: String): Workspace? {
        val record = dao.getById(id) ?: return null
        return resolve(record)
    }

    suspend fun getAll(): List<Workspace> {
        val resolved = mutableListOf<Workspace>()
        for (record in dao.getAll()) {
            resolve(record)?.let(resolved::add)
        }
        return resolved
    }

    suspend fun getByTreeUri(treeUri: String): Workspace? {
        val workspaceId = dao.getSafDetailByTreeUri(treeUri)?.workspaceId ?: return null
        return getById(workspaceId)
    }

    /** 兼容既有调用：创建轻量 SAF 工作区。 */
    suspend fun create(name: String, treeUri: String): Workspace = createLightweight(name, treeUri)

    suspend fun createLightweight(name: String, treeUri: String): Workspace = withContext(Dispatchers.IO) {
        db.withTransaction {
            // 新建时自动避重：已有同名则变成「名字 2」「名字 3」…
            val finalName = nextAvailableName(name, blankFallback = "Workspace")
            require(dao.getSafDetailByTreeUri(treeUri) == null) { "Workspace folder is already used" }
            val now = System.currentTimeMillis()
            val record = WorkspaceEntity(
                id = Uuid.random().toString(),
                name = finalName,
                type = WorkspaceType.LIGHTWEIGHT,
                createdAt = now,
                updatedAt = now,
            )
            dao.upsert(record)
            dao.upsertSafDetail(SafWorkspaceEntity(record.id, treeUri))
            resolve(record) ?: error("Failed to create workspace")
        }
    }

    suspend fun createSandbox(name: String): Workspace = workspaceStorageMutex.withLock {
        withContext(Dispatchers.IO) {
            db.withTransaction {
                // 新建时自动避重：默认 Sandbox 被占用则变成 Sandbox 2…
                val finalName = nextAvailableName(name, blankFallback = "Sandbox")
                val now = System.currentTimeMillis()
                val record = WorkspaceEntity(
                    id = Uuid.random().toString(),
                    name = finalName,
                    type = WorkspaceType.SANDBOX,
                    createdAt = now,
                    updatedAt = now,
                )
                sandboxManager.ensureWorkspace(record.id)
                dao.upsert(record)
                dao.upsertSandboxDetail(SandboxWorkspaceEntity(workspaceId = record.id))
                resolve(record) ?: error("Failed to create sandbox")
            }
        }
    }

    suspend fun exportSandboxWorkspace(
        id: String,
        output: OutputStream,
        onProgress: (WorkspaceTransferProgress) -> Unit = {},
    ) = sandboxLock(id).withLock {
        sandboxProcessCoordinator.withWorkspaceMaintenance(id) {
        val workspace = requireSandbox(id)
        val detail = workspace.sandbox ?: error("Sandbox details are missing")
        val transferMounts = dao.getSandboxMounts(id).map { mount ->
            WorkspaceTransferMount(
                treeUri = mount.treeUri,
                sourcePath = mount.sourcePath,
                targetPath = mount.targetPath,
            )
        }
        runInterruptible(Dispatchers.IO) {
            val workspaceDir = sandboxManager.workspaceDirForAccess(id)
            val summary = workspaceTransferArchive.scan(workspaceDir, onProgress)
            val manifest = WorkspaceTransferManifest(
                sourceWorkspaceId = workspace.id,
                name = workspace.name,
                toolApprovals = workspace.toolApprovals,
                rootfsStatus = detail.rootfsStatus.name,
                rootfsSourceUrl = detail.rootfsSourceUrl,
                rootfsVersion = detail.rootfsVersion,
                rootfsInstalledAt = detail.rootfsInstalledAt,
                sourceAbi = Build.SUPPORTED_ABIS.firstOrNull(),
                createdAt = System.currentTimeMillis(),
                payloadBytes = summary.bytes,
                payloadEntries = summary.entries,
                mounts = transferMounts,
            )
            workspaceTransferArchive.export(workspaceDir, manifest, output, onProgress)
            onProgress(
                WorkspaceTransferProgress(
                    stage = WorkspaceTransferStage.FINALIZING,
                    processedBytes = summary.bytes,
                    totalBytes = summary.bytes,
                    processedEntries = summary.entries,
                    totalEntries = summary.entries,
                )
            )
        }
        }
    }

    suspend fun importSandboxWorkspace(
        input: InputStream,
        onProgress: (WorkspaceTransferProgress) -> Unit = {},
    ): Workspace = workspaceStorageMutex.withLock {
        workspaceImportMutex.withLock {
            sandboxProcessCoordinator.withGlobalMaintenance {
        val newId = Uuid.random().toString()
        val staging = withContext(Dispatchers.IO) { sandboxManager.prepareImportStaging(newId) }
        var movedToFinal = false
        var databaseCommitted = false
        try {
            val manifest = runInterruptible(Dispatchers.IO) {
                workspaceTransferArchive.import(
                    input = input,
                    stagingDir = staging,
                    onManifest = ::validateWorkspaceImportCapacity,
                    onProgress = onProgress,
                )
            }
            val importedName = nextAvailableName(manifest.name)
            val importedApprovals = runCatching {
                JsonInstant.decodeFromString<Map<String, Boolean>>(manifest.toolApprovals)
            }.getOrElse { error("Workspace tool settings are invalid") }
                .filterKeys { it in workspaceToolNames(WorkspaceType.SANDBOX) }
            val importedStatus = SandboxRootfsStatus.entries
                .firstOrNull { it.name == manifest.rootfsStatus }
                ?: error("Workspace Linux status is invalid")
            val status = if (importedStatus == SandboxRootfsStatus.READY && !File(staging, "linux/bin/sh").isFile) {
                SandboxRootfsStatus.BROKEN
            } else {
                importedStatus
            }
            val now = System.currentTimeMillis()
            val record = WorkspaceEntity(
                id = newId,
                name = importedName,
                type = WorkspaceType.SANDBOX,
                toolApprovals = JsonInstant.encodeToString(importedApprovals),
                createdAt = now,
                updatedAt = now,
            )
            onProgress(WorkspaceTransferProgress(stage = WorkspaceTransferStage.FINALIZING))
            db.withTransaction {
                withContext(Dispatchers.IO) {
                    sandboxManager.commitImportStaging(newId, staging)
                    movedToFinal = true
                }
                dao.upsert(record)
                dao.upsertSandboxDetail(
                    SandboxWorkspaceEntity(
                        workspaceId = newId,
                        rootfsStatus = status,
                        rootfsSourceUrl = manifest.rootfsSourceUrl,
                        rootfsVersion = manifest.rootfsVersion,
                        rootfsInstalledAt = manifest.rootfsInstalledAt,
                    )
                )
            }
            databaseCommitted = true
            val imported = resolve(record) ?: error("Failed to import workspace")
            manifest.mounts.forEach { mount ->
                runCatching {
                    restoreSandboxMountMarker(imported.id, mount)
                }.onFailure { error ->
                    Log.i(TAG, "importSandboxWorkspace: skipped unavailable mount ${mount.targetPath}: ${error.message}")
                }
            }
            imported
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                sandboxManager.discardImportStaging(newId)
                if (movedToFinal && !databaseCommitted) sandboxManager.deleteWorkspace(newId)
            }
        }
            }
        }
    }

    private fun validateWorkspaceImportCapacity(manifest: WorkspaceTransferManifest) {
        val sourceAbi = manifest.sourceAbi
        if (
            manifest.rootfsStatus != SandboxRootfsStatus.DISABLED.name &&
            !sourceAbi.isNullOrBlank() && sourceAbi !in Build.SUPPORTED_ABIS
        ) {
            error("Workspace Linux environment is not compatible with this device")
        }
        val storage = StatFs(context.filesDir.absolutePath)
        val required = estimateWorkspaceImportBytes(
            payloadBytes = manifest.payloadBytes,
            payloadEntries = manifest.payloadEntries,
            blockSizeBytes = storage.blockSizeLong,
        )
        val available = storage.availableBytes
        require(available >= required) { "Not enough storage space to import this workspace" }
    }

    /**
     * 为新建/导入工作区挑选不重复名称。
     * 规则与 [uniqueWorkspaceName] 一致：先用原名，被占用则追加 ` 2`、` 3`…
     */
    suspend fun nextAvailableName(sourceName: String, blankFallback: String = "Sandbox"): String {
        val existing = dao.getAll().map { it.name }
        return uniqueWorkspaceName(sourceName, existing, blankFallback)
    }

    suspend fun rename(id: String, name: String): Boolean = withContext(Dispatchers.IO) {
        val workspace = dao.getById(id) ?: return@withContext false
        dao.upsert(workspace.copy(name = validateName(name, workspace.name, workspace.id), updatedAt = System.currentTimeMillis()))
        true
    }

    suspend fun isNameTaken(name: String, excludeId: String?): Boolean {
        val target = name.trim()
        return dao.getAll().any { it.id != excludeId && it.name.trim() == target }
    }

    suspend fun setToolApproval(id: String, toolName: String, needsApproval: Boolean): Boolean {
        val workspace = getById(id) ?: return false
        require(toolName in workspaceToolNames(workspace.type)) { "Tool is not available for this workspace" }
        return setToolApprovals(id, workspace.toolApprovalOverrides() + (toolName to needsApproval))
    }

    suspend fun setToolApprovals(id: String, overrides: Map<String, Boolean>): Boolean {
        val workspace = getById(id) ?: return false
        val validNames = workspaceToolNames(workspace.type).toSet()
        dao.updateToolApprovals(
            id = id,
            toolApprovals = JsonInstant.encodeToString(overrides.filterKeys(validNames::contains)),
            updatedAt = System.currentTimeMillis(),
        )
        return true
    }

    suspend fun installSandboxRootfs(
        id: String,
        sourceUrl: String,
        onProgress: (SandboxRootfsInstallProgress) -> Unit = {},
    ): Boolean = sandboxLock(id).withLock {
        sandboxProcessCoordinator.withWorkspaceMaintenance(id) {
        val workspace = requireSandbox(id)
        val previous = workspace.sandbox ?: error("Sandbox details are missing")
        val now = System.currentTimeMillis()
        updateSandboxStatus(id, SandboxRootfsStatus.INSTALLING, sourceUrl, previous.rootfsVersion, previous.rootfsInstalledAt)
        try {
            runInterruptible(Dispatchers.IO) {
                rootfsInstaller.install(id, sourceUrl, onProgress)
            }
            updateSandboxStatus(id, SandboxRootfsStatus.READY, sourceUrl, rootfsVersion(sourceUrl), now)
            true
        } catch (error: CancellationException) {
            withContext(NonCancellable) {
                val recovered = if (sandboxManager.hasRootfs(id)) SandboxRootfsStatus.READY else SandboxRootfsStatus.DISABLED
                updateSandboxStatus(id, recovered, previous.rootfsSourceUrl, previous.rootfsVersion, previous.rootfsInstalledAt)
            }
            throw error
        } catch (error: Throwable) {
            updateSandboxStatus(id, SandboxRootfsStatus.BROKEN, sourceUrl, previous.rootfsVersion, previous.rootfsInstalledAt)
            throw error
        }
        }
    }

    suspend fun delete(id: String): Boolean = workspaceStorageMutex.withLock {
        val workspace = getById(id) ?: return@withLock false
        if (workspace.type == WorkspaceType.SANDBOX) {
            sandboxLock(id).withLock {
                sandboxProcessCoordinator.withWorkspaceMaintenance(id) {
                    deleteInternal(workspace)
                }
            }
        } else {
            deleteInternal(workspace)
        }
        true
    }

    private suspend fun deleteInternal(workspace: Workspace) {
        if (workspace.type == WorkspaceType.SANDBOX) {
            val mountUris = dao.getSandboxMounts(workspace.id).map { it.treeUri }.distinct()
            dao.deleteSandboxMountsByWorkspace(workspace.id)
            withContext(Dispatchers.IO) { sandboxManager.deleteWorkspace(workspace.id) }
            dao.deleteSandboxDetail(workspace.id)
            mountUris.forEach { releaseTreePermissionIfUnused(it) }
        } else {
            dao.deleteSafDetail(workspace.id)
        }
        dao.deleteById(workspace.id)
        cleanupAssistantReferences(workspace.id)
    }

    suspend fun checkIntegrity() = workspaceStorageMutex.withLock {
        withContext(Dispatchers.IO) {
            sandboxProcessCoordinator.withGlobalMaintenance {
        sandboxManager.cleanupImportStagingDirectories()
        val workspaceRecords = dao.getAll()
        sandboxManager.cleanupOrphanedWorkspaceDirectories(
            workspaceRecords.filter { it.type == WorkspaceType.SANDBOX }.mapTo(mutableSetOf()) { it.id }
        )
        // 检测沙盒恢复 sentinel：恢复成功后由 WebdavSync 写入，标志本次启动需要把所有沙盒工作区
        // 的旧 rootfs（linux/ 与 tmp/）清掉并降级状态。备份不含 rootfs，恢复到本机后旧 linux/
        // 残留会让 hasRootfs 误判已就绪；按 zip 条目清理会漏掉 files/ 为空的工作区，所以集中到
        // 这里遍历全部工作区统一处理。清理完成后删除 sentinel，下次启动走正常分支。
        val pendingSandboxClean = File(context.filesDir, SANDBOX_RESTORE_SENTINEL).exists()
        if (pendingSandboxClean) {
            Log.i(TAG, "checkIntegrity: 检测到沙盒恢复 sentinel，开始清理旧 rootfs 残留")
        }
        workspaceRecords.forEach { record ->
            val workspace = resolve(dao.getById(record.id) ?: return@forEach) ?: return@forEach
            when (workspace.type) {
                WorkspaceType.LIGHTWEIGHT -> {
                    if (workspace.treeUri == null || !isTreeUriAccessible(workspace.treeUri)) {
                        dao.deleteSafDetail(workspace.id)
                        dao.deleteById(workspace.id)
                        cleanupAssistantReferences(workspace.id)
                    } else if (workspace.toolApprovalOverrides().isEmpty()) {
                        migrateDefaultToolApprovals(workspace)
                    }
                }
                WorkspaceType.SANDBOX -> sandboxLock(workspace.id).withLock {
                    val currentRecord = dao.getById(workspace.id) ?: return@withLock
                    val current = resolve(currentRecord) ?: return@withLock
                    val detail = current.sandbox ?: return@withLock
                    if (!sandboxManager.workspaceDirAvailable(current.id)) {
                        sandboxManager.deleteWorkspace(current.id)
                        dao.deleteSandboxDetail(current.id)
                        dao.deleteById(current.id)
                        cleanupAssistantReferences(current.id)
                    } else if (pendingSandboxClean) {
                        // 恢复后清理：删掉本机残留的旧 rootfs，状态降级为未安装，由用户重装。
                        // 无论 DB 状态是 READY/INSTALLING/DISABLED 都清，避免旧 linux/ 让 hasRootfs 误判。
                        val cleaned = sandboxManager.cleanRootfsResidue(current.id)
                        if (!cleaned) {
                            Log.w(TAG, "checkIntegrity: 工作区 ${current.id} 的旧 rootfs 未完全删除，下次启动会重试")
                        }
                        updateSandboxStatus(current.id, SandboxRootfsStatus.DISABLED, detail.rootfsSourceUrl, detail.rootfsVersion, null)
                    } else if (detail.rootfsStatus == SandboxRootfsStatus.INSTALLING) {
                        // 安装中进程被杀会残留 INSTALLING。rootfs 实际是否落盘决定回收还是降级，
                        // 同时清掉强杀时 finally 来不及清理的 tmp/ 残留（下载包与解压 staging）。
                        val hasRootfs = sandboxManager.hasRootfs(current.id)
                        val recovered: SandboxRootfsStatus
                        val cleaned: Boolean
                        if (hasRootfs) {
                            // rootfs 完整：上次安装已成功、只是收尾前被杀。只清 tmp/，保留 linux/。
                            recovered = SandboxRootfsStatus.READY
                            cleaned = sandboxManager.cleanTempResidue(current.id)
                        } else {
                            // rootfs 不完整：清 linux/（可能半写残骸或不存在）与 tmp/。
                            recovered = SandboxRootfsStatus.DISABLED
                            cleaned = sandboxManager.cleanRootfsResidue(current.id)
                        }
                        if (!cleaned) {
                            Log.w(TAG, "checkIntegrity: 工作区 ${current.id} 的 INSTALLING 残留未完全清理，下次启动会重试")
                        }
                        updateSandboxStatus(
                            current.id,
                            recovered,
                            detail.rootfsSourceUrl,
                            detail.rootfsVersion,
                            if (recovered == SandboxRootfsStatus.READY) detail.rootfsInstalledAt else null,
                        )
                    } else if (detail.rootfsStatus == SandboxRootfsStatus.READY
                        && !sandboxManager.hasRootfs(current.id)
                    ) {
                        updateSandboxStatus(current.id, SandboxRootfsStatus.DISABLED, detail.rootfsSourceUrl, detail.rootfsVersion, null)
                    } else if (current.toolApprovalOverrides().isEmpty()) {
                        migrateDefaultToolApprovals(current)
                    }
                }
            }
        }
        if (pendingSandboxClean) {
            runCatching { File(context.filesDir, SANDBOX_RESTORE_SENTINEL).delete() }
                .onFailure { Log.w(TAG, "checkIntegrity: 删除沙盒恢复 sentinel 失败: ${it.message}") }
            Log.i(TAG, "checkIntegrity: 沙盒恢复清理完成")
        }

        val currentRecords = dao.getAll().associateBy { it.id }
        dao.getAllSandboxMounts().forEach { mount ->
            sandboxLock(mount.workspaceId).withLock {
                val owner = currentRecords[mount.workspaceId]
                val structurallyValid = owner?.type == WorkspaceType.SANDBOX && runCatching {
                    check(normalizeSandboxMountTarget(
                        mount.targetPath.substringBeforeLast('/', "/workspace"),
                        mount.targetPath.substringAfterLast('/'),
                    ) == mount.targetPath)
                    sandboxMountRelativePath(mount.targetPath)
                }.isSuccess
                if (!structurallyValid) {
                    dao.deleteSandboxMount(mount.id)
                    releaseTreePermissionIfUnused(mount.treeUri)
                } else {
                    sandboxManager.ensureFilesDirectory(
                        mount.workspaceId,
                        sandboxMountRelativePath(mount.targetPath.substringBeforeLast('/', "/workspace")),
                    )
                    if (!mountPathResolver.hasPersistedReadWritePermission(mount.treeUri) ||
                        !mountPathResolver.sourceMarkerMatches(mount.treeUri, mount.sourcePath)
                    ) {
                        Log.w(TAG, "checkIntegrity: 保留暂时不可用的沙盒挂载 ${mount.workspaceId}:${mount.targetPath}")
                    }
                }
            }
        }
        cleanupOrphanedMountPermissions()
            }
        }
    }

    fun hasAllFilesAccess(): Boolean = mountPathResolver.hasAllFilesAccess()

    fun observeSandboxMounts(workspaceId: String): Flow<List<SandboxWorkspaceMountEntity>> =
        dao.observeSandboxMounts(workspaceId)

    fun observeAllSandboxMounts(): Flow<List<SandboxWorkspaceMountEntity>> =
        dao.observeAllSandboxMounts()

    suspend fun getSandboxMountHealth(workspaceId: String): SandboxMountHealthSummary =
        withContext(Dispatchers.IO) {
            val mounts = dao.getSandboxMounts(workspaceId)
            if (mounts.isEmpty()) return@withContext SandboxMountHealthSummary()
            val workspaceName = dao.getById(workspaceId)?.name.orEmpty()
            buildMountHealthSummary(mounts) { workspaceName }
        }

    suspend fun getAllSandboxMountHealth(): SandboxMountHealthSummary =
        withContext(Dispatchers.IO) {
            val mounts = dao.getAllSandboxMounts()
            if (mounts.isEmpty()) return@withContext SandboxMountHealthSummary()
            val namesById = dao.getAll().associate { it.id to it.name }
            buildMountHealthSummary(mounts) { mount -> namesById[mount.workspaceId].orEmpty() }
        }

    suspend fun reauthorizeSandboxMount(
        workspaceId: String,
        mountId: String,
        treeUri: String,
    ): SandboxWorkspaceMountEntity = sandboxLock(workspaceId).withLock {
        withContext(Dispatchers.IO) {
            requireSandbox(workspaceId)
            val existing = dao.getSandboxMount(mountId) ?: error("Mounted folder not found")
            require(existing.workspaceId == workspaceId) { "Mounted folder belongs to another workspace" }
            registerMountPermission(treeUri)
            try {
                context.contentResolver.takePersistableUriPermission(
                    Uri.parse(treeUri),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                require(mountPathResolver.hasPersistedReadWritePermission(treeUri)) { "Folder permission was not saved" }
                val source = mountPathResolver.resolve(Uri.parse(treeUri))
                val canonicalSource = File(source.sourcePath).canonicalFile
                val otherMounts = dao.getSandboxMounts(workspaceId).filter { it.id != mountId }
                require(otherMounts.none { File(it.sourcePath).canonicalFile == canonicalSource }) {
                    "This folder is already mounted"
                }
                dao.updateSandboxMountSource(mountId, source.treeUri, canonicalSource.absolutePath)
                if (existing.treeUri != source.treeUri) {
                    releaseTreePermissionIfUnused(existing.treeUri)
                }
                existing.copy(
                    treeUri = source.treeUri,
                    sourcePath = canonicalSource.absolutePath,
                )
            } catch (error: Throwable) {
                if (treeUri != existing.treeUri) {
                    releaseTreePermissionIfUnused(treeUri)
                }
                throw error
            }
        }
    }

    suspend fun prepareSandboxMount(id: String, treeUri: String): SandboxMountDraft = withContext(Dispatchers.IO) {
        requireSandbox(id)
        registerMountPermission(treeUri)
        context.contentResolver.takePersistableUriPermission(
            Uri.parse(treeUri),
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        require(mountPathResolver.hasPersistedReadWritePermission(treeUri)) { "Folder permission was not saved" }
        val source = mountPathResolver.resolve(Uri.parse(treeUri))
        val parentPath = "/workspace"
        val existingNames = sandboxMountChildNames(id, parentPath)
        SandboxMountDraft(
            source = source,
            parentPath = parentPath,
            suggestedName = uniqueSandboxMountName(source.displayName, existingNames),
        )
    }

    suspend fun createSandboxMount(
        id: String,
        treeUri: String,
        parentPath: String,
        name: String,
    ): SandboxWorkspaceMountEntity = sandboxLock(id).withLock {
        withContext(Dispatchers.IO) {
            requireSandbox(id)
            require(mountPathResolver.hasPersistedReadWritePermission(treeUri)) { "Folder permission is unavailable" }
            val source = mountPathResolver.resolve(Uri.parse(treeUri))
            val targetPath = normalizeSandboxMountTarget(parentPath, name)
            insertSandboxMountRecord(id, source.treeUri, source.sourcePath, targetPath)
        }
    }

    suspend fun removeSandboxMount(workspaceId: String, mountId: String): Boolean = sandboxLock(workspaceId).withLock {
        withContext(Dispatchers.IO) {
            requireSandbox(workspaceId)
            val mount = dao.getSandboxMount(mountId) ?: return@withContext false
            require(mount.workspaceId == workspaceId) { "Mounted folder belongs to another workspace" }
            val deleted = dao.deleteSandboxMount(mountId) > 0
            if (deleted) releaseTreePermissionIfUnused(mount.treeUri)
            deleted
        }
    }

    suspend fun releaseUnusedMountPermission(treeUri: String) = withContext(Dispatchers.IO) {
        releaseTreePermissionIfUnused(treeUri)
    }

    suspend fun listSandboxFiles(
        id: String,
        path: String,
        area: SandboxStorageArea = SandboxStorageArea.FILES,
    ): List<WorkspaceFileEntry> = withContext(Dispatchers.IO) {
        requireSandbox(id)
        if (area != SandboxStorageArea.FILES) {
            return@withContext sandboxManager.listFiles(id, path, area).map(SandboxFileEntry::toWorkspaceEntry)
        }
        val normalizedPath = normalizeWorkspaceRelativePath(path)
        val mounts = dao.getSandboxMounts(id)
        mounts.forEach { mount ->
            sandboxManager.ensureFilesDirectory(id, mountParentRelative(mount))
        }
        val resolved = resolveSandboxMount(mounts, normalizedPath)
        if (resolved != null) {
            return@withContext sandboxManager.listExternalFiles(mountSourceFile(resolved.mount), resolved.relativePath)
                .map { entry -> entry.toWorkspaceEntry(resolved.mount, joinRelative(resolved.targetRelative, entry.path)) }
        }
        val localEntries = sandboxManager.listFiles(id, normalizedPath, area).map(SandboxFileEntry::toWorkspaceEntry).toMutableList()
        mounts.filter { mountParentRelative(it) == normalizedPath }.forEach { mount ->
            val targetRelative = sandboxMountRelativePath(mount.targetPath)
            localEntries.removeAll { it.path == targetRelative }
            val issue = inspectSandboxMount(mount)
            val source = File(mount.sourcePath)
            localEntries += WorkspaceFileEntry(
                path = targetRelative,
                name = mount.targetPath.substringAfterLast('/'),
                isDirectory = true,
                sizeBytes = 0,
                updatedAt = if (issue == null) source.lastModified() else 0L,
                mountId = mount.id,
                isMountRoot = true,
                mountIssue = issue,
            )
        }
        localEntries.sortedWith(compareBy<WorkspaceFileEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
    }

    suspend fun readSandboxText(
        id: String,
        path: String,
        conversationId: String? = null,
    ): String = withContext(Dispatchers.IO) {
        requireSandbox(id)
        // /upload 指向当前会话的上传目录（只读），与工作区自身的挂载解析分开处理
        if (path == SANDBOX_UPLOAD_MOUNT_TARGET || path.startsWith("$SANDBOX_UPLOAD_MOUNT_TARGET/")) {
            check(!conversationId.isNullOrBlank()) { "No conversation upload directory is mounted" }
            val uploadRelative = path.removePrefix(SANDBOX_UPLOAD_MOUNT_TARGET).removePrefix("/")
            val uploadDir = context.chatUploadDir(conversationId)
            val file = uploadDir.resolve(normalizeWorkspaceRelativePath(uploadRelative))
            check(file.isFile) { "File not found: $path" }
            // 防软链接越界：解析真实路径后仍必须位于会话上传目录内
            val canonicalFile = file.canonicalFile
            val canonicalRoot = uploadDir.canonicalFile
            check(canonicalFile.path.startsWith("${canonicalRoot.path}${File.separator}")) {
                "File escapes the upload directory: $path"
            }
            // 上限与沙盒工作区读文件一致，避免超大附件整体进工具结果
            check(file.length() <= SANDBOX_MAX_READ_BYTES) { "File is too large to read: $path" }
            return@withContext file.readText()
        }
        val normalized = normalizeWorkspaceRelativePath(path)
        val resolved = resolveSandboxMount(dao.getSandboxMounts(id), normalized)
        if (resolved == null) sandboxManager.readText(id, normalized)
        else sandboxManager.readExternalText(mountSourceFile(resolved.mount), resolved.relativePath)
    }

    /**
     * 从沙盒工作区或本轮 /upload 读取受限原始字节，供读文件工具识别图片使用。
     * 不对字节做解码或转码；超过上限会抛出可由工具转换为结构化错误的异常。
     */
    suspend fun readSandboxFileBytes(
        id: String,
        path: String,
        conversationId: String? = null,
        maxBytes: Long = SANDBOX_MAX_READ_BYTES,
    ): ByteArray = withContext(Dispatchers.IO) {
        require(maxBytes in 1..Int.MAX_VALUE.toLong()) { "Invalid maximum read size" }
        requireSandbox(id)
        if (path == SANDBOX_UPLOAD_MOUNT_TARGET || path.startsWith("$SANDBOX_UPLOAD_MOUNT_TARGET/")) {
            check(!conversationId.isNullOrBlank()) { "No conversation upload directory is mounted" }
            val uploadRelative = path.removePrefix(SANDBOX_UPLOAD_MOUNT_TARGET).removePrefix("/")
            val uploadDir = context.chatUploadDir(conversationId)
            val file = uploadDir.resolve(normalizeWorkspaceRelativePath(uploadRelative))
            check(file.isFile) { "File not found: $path" }
            val canonicalFile = file.canonicalFile
            val canonicalRoot = uploadDir.canonicalFile
            check(canonicalFile.path.startsWith("${canonicalRoot.path}${File.separator}")) {
                "File escapes the upload directory: $path"
            }
            check(file.length() <= maxBytes) { "File is too large to read: $path" }
            return@withContext file.readBytes()
        }

        val normalized = normalizeWorkspaceRelativePath(path)
        val entry = resolveSandboxWorkspaceEntry(
            manager = sandboxManager,
            workspaceId = id,
            mounts = dao.getSandboxMounts(id),
            normalizedPath = normalized,
            sourceForMount = ::mountSourceFile,
        ) ?: error("File not found: $path")
        check(!entry.isDirectory) { "Not a file: $path" }
        check(entry.sizeBytes <= maxBytes) { "File is too large to read: $path" }
        val output = ByteArrayOutputStream(entry.sizeBytes.toInt().coerceAtLeast(0))
        exportSandboxFile(id, normalized, output)
        output.toByteArray()
    }

    /** 将读到的图片作为会话托管副本保存，供历史、预览与模型请求共同使用。 */
    suspend fun persistToolResultImage(
        conversationId: String?,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): ToolResultImage? = withContext(Dispatchers.IO) {
        if (conversationId.isNullOrBlank() || bytes.size.toLong() > SANDBOX_MAX_READ_BYTES) return@withContext null
        val saved = context.createChatUploadFile(conversationId, fileName) { output -> output.write(bytes) }
            ?: return@withContext null
        ToolResultImage(
            url = saved.uri.toString(),
            mimeType = mimeType,
            fileName = saved.fileName,
        )
    }

    suspend fun writeSandboxText(id: String, path: String, text: String, overwrite: Boolean): WorkspaceFileEntry =
        sandboxLock(id).withLock {
            withContext(Dispatchers.IO) {
                requireSandbox(id)
                val normalized = normalizeWorkspaceRelativePath(path)
                val resolved = resolveSandboxMount(dao.getSandboxMounts(id), normalized)
                if (resolved == null) {
                    sandboxManager.writeText(id, normalized, text, overwrite).toWorkspaceEntry()
                } else {
                    sandboxManager.writeExternalText(mountSourceFile(resolved.mount), resolved.relativePath, text, overwrite)
                        .toWorkspaceEntry(resolved.mount, normalized)
                }
            }
        }

    suspend fun importSandboxFile(
        id: String,
        path: String,
        fileName: String,
        input: InputStream,
        area: SandboxStorageArea = SandboxStorageArea.FILES,
    ): WorkspaceFileEntry =
        sandboxLock(id).withLock {
            withContext(Dispatchers.IO) {
                requireSandbox(id)
                val normalized = normalizeWorkspaceRelativePath(path)
                val resolved = if (area == SandboxStorageArea.FILES) resolveSandboxMount(dao.getSandboxMounts(id), normalized) else null
                if (resolved == null) {
                    sandboxManager.importFile(id, normalized, fileName, input, area).toWorkspaceEntry()
                } else {
                    val entry = sandboxManager.importExternalFile(mountSourceFile(resolved.mount), resolved.relativePath, fileName, input)
                    entry.toWorkspaceEntry(resolved.mount, joinRelative(resolved.targetRelative, entry.path))
                }
            }
        }

    suspend fun exportSandboxFile(
        id: String,
        path: String,
        output: OutputStream,
        area: SandboxStorageArea = SandboxStorageArea.FILES,
    ) =
        sandboxLock(id).withLock {
            withContext(Dispatchers.IO) {
                requireSandbox(id)
                val normalized = normalizeWorkspaceRelativePath(path)
                val resolved = if (area == SandboxStorageArea.FILES) resolveSandboxMount(dao.getSandboxMounts(id), normalized) else null
                if (resolved == null) sandboxManager.exportFile(id, normalized, output, area)
                else sandboxManager.exportExternalFile(mountSourceFile(resolved.mount), resolved.relativePath, output)
            }
        }

    suspend fun deleteSandboxFile(
        id: String,
        path: String,
        recursive: Boolean,
        area: SandboxStorageArea = SandboxStorageArea.FILES,
    ): Boolean =
        sandboxLock(id).withLock {
            val deleteAction: suspend () -> Boolean = {
                withContext(Dispatchers.IO) {
                val workspace = requireSandbox(id)
                val normalized = normalizeWorkspaceRelativePath(path)
                val mounts = if (area == SandboxStorageArea.FILES) dao.getSandboxMounts(id) else emptyList()
                require(mounts.none { mount -> isMountDescendantOf(mount, normalized) }) {
                    "Unmount mounted folders inside this directory before deleting it"
                }
                val resolved = resolveSandboxMount(mounts, normalized)
                require(resolved?.relativePath?.isNotBlank() != false) { "Unmount the folder instead of deleting it" }
                val deleted = if (resolved == null) {
                    sandboxManager.deleteFile(id, normalized, recursive, area)
                } else {
                    sandboxManager.deleteExternalFile(mountSourceFile(resolved.mount), resolved.relativePath, recursive)
                }
                if (deleted && area == SandboxStorageArea.ROOTFS && !sandboxManager.hasRootfs(id)) {
                    val detail = workspace.sandbox
                    updateSandboxStatus(
                        id = id,
                        status = SandboxRootfsStatus.BROKEN,
                        sourceUrl = detail?.rootfsSourceUrl,
                        version = detail?.rootfsVersion,
                        installedAt = detail?.rootfsInstalledAt,
                    )
                }
                deleted
                }
            }
            if (area == SandboxStorageArea.ROOTFS) {
                sandboxProcessCoordinator.withWorkspaceMaintenance(id, deleteAction)
            } else {
                deleteAction()
            }
        }

    suspend fun executeSandboxCommand(
        id: String,
        command: String,
        cwd: String,
        timeoutMillis: Long,
        stdin: ByteArray? = null,
        conversationId: String? = null,
    ): SandboxCommandResult = sandboxLock(id).withLock {
        val workspace = requireSandbox(id)
        check(workspace.sandboxStatus == SandboxRootfsStatus.READY) { "Rootfs is not ready" }
        val resolved = resolveSandboxBindMounts(id, conversationId)
        val skippedLabels = resolved.skippedMounts.map(::formatSkippedMountLabel)
        val touchedSkipped = findTouchedSkippedMount(cwd, command, resolved.skippedMounts)
        if (touchedSkipped != null) {
            return@withLock SandboxCommandResult(
                exitCode = 1,
                stdout = "",
                stderr = formatSkippedMountError(touchedSkipped),
                skippedMounts = skippedLabels,
            )
        }
        runInterruptible(Dispatchers.IO) {
            sandboxManager.executeCommand(id, command, cwd, timeoutMillis, stdin, resolved.bindMounts)
        }.copy(skippedMounts = skippedLabels)
    }

    suspend fun getSandboxBindMounts(id: String, conversationId: String? = null): List<SandboxBindMount> =
        withContext(Dispatchers.IO) {
            requireSandbox(id)
            resolveSandboxBindMounts(id, conversationId).bindMounts
        }

    /**
     * 统计所有沙盒工作区在存储管理里展示的占用：每个工作区按 `files/`、`linux/`、`tmp/`
     * 三块分别算大小，附带工作区名与 rootfs 状态。
     *
     * `linux/` 通常几十~百 MB，是存储管理与系统显示差额的主要来源；放在这里是因为本仓库
     * 持有 [sandboxManager] 与工作区记录。各工作区并发扫描，避免大 rootfs 拖慢整体。
     */
    suspend fun getSandboxWorkspacesUsage(): List<SandboxWorkspaceUsage> = withContext(Dispatchers.IO) {
        val sandboxes = getAll().filter { it.type == WorkspaceType.SANDBOX && it.sandbox != null }
        if (sandboxes.isEmpty()) return@withContext emptyList()
        coroutineScope {
            sandboxes.map { workspace ->
                async(Dispatchers.IO) {
                    SandboxWorkspaceUsage(
                        workspaceId = workspace.id,
                        name = workspace.name,
                        rootfsStatus = workspace.sandboxStatus ?: SandboxRootfsStatus.DISABLED,
                        filesUsage = countDir(sandboxManager.filesDir(workspace.id)),
                        linuxUsage = countDir(sandboxManager.linuxDir(workspace.id)),
                        tmpUsage = countDir(sandboxManager.tempDir(workspace.id)),
                    )
                }
            }.awaitAll().sortedByDescending { it.totalBytes }
        }
    }

    /**
     * 清理单个沙盒工作区的 rootfs（`linux/` 与 `tmp/`），保留 `files/` 用户文件，并把
     * DB 状态降级为 DISABLED。供存储管理页"清理 rootfs"按钮调用。
     *
     * 与 [installSandboxRootfs] / [executeSandboxCommand] 共享 [sandboxLock]，互斥避免与正在
     * 运行的沙盒命令或安装冲突。返回 [cleanRootfsResidue] 的结果：删不干净返回 false（调用方
     * 应提示用户关闭使用该工作区的对话后重试），rootfs 本就不存在返回 true。
     */
    suspend fun cleanSandboxRootfs(id: String): Boolean = withContext(Dispatchers.IO) {
        sandboxLock(id).withLock {
            sandboxProcessCoordinator.withWorkspaceMaintenance(id) {
            requireSandbox(id)
            val detail = dao.getSandboxDetail(id)
            val cleaned = sandboxManager.cleanRootfsResidue(id)
            updateSandboxStatus(id, SandboxRootfsStatus.DISABLED, detail?.rootfsSourceUrl, detail?.rootfsVersion, null)
            cleaned
            }
        }
    }

    /**
     * 统计沙盒工作区某个子目录（files/linux/tmp）的占用，口径对齐 Android 系统设置"按真实磁盘块统计"：
     * - **不跟随符号链接**：rootfs 里常见 `/bin → /usr/bin`、`/lib → /usr/lib` 这类目录符号链接，
     *   跟随会把同一棵子树遍历两遍，几百 MB 的 rootfs 被累加成好几 GB（应用内显示与 Android 系统
     *   设置存储统计出入巨大的主因）。符号链接自身按一个文件计入，不再展开其目标。
     * - **按 (设备号, inode) 给硬链接去重**：rootfs 大量用硬链接省空间（同一磁盘块多个名字），
     *   每个名字的 size 都是完整大小；按 (dev, ino) 去重后每块只算一次，与 `du`/系统统计一致。
     *   key 含 st_dev 是为不同文件系统上 inode 号重复时也能正确区分（虽然单次扫描通常同 fs）。
     * - **按块占用计大小**：用 `st_blocks * 512`（实际占用的磁盘块）而非 `length()`（逻辑大小），
     *   稀疏文件不会被按逻辑大小虚高统计，与系统设置数字更接近。
     *
     * 用 `Os.lstat`（不跟随链接）取类型与 inode。任何一步失败都回退到 `File` 自身的目录/文件判断，
     * 保证子树不被漏算；lstat 失败的文件按普通文件计入（size 用 `length()` 回退），不去重。
     */
    private fun countDir(root: File): SandboxWorkspaceDirUsage {
        if (!root.exists()) return SandboxWorkspaceDirUsage(bytes = 0L, fileCount = 0)
        var count = 0
        var bytes = 0L
        val seenDevIno = HashSet<Pair<Long, Long>>()
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            current.listFiles().orEmpty().forEach { entry ->
                val stat: StructStat? = runCatching { Os.lstat(entry.absolutePath) }.getOrNull()
                val mode = stat?.st_mode ?: 0
                when {
                    OsConstants.S_ISLNK(mode) -> {
                        // 符号链接：算一个文件，不跟随，避免重复遍历被链接的子树。
                        count += 1
                    }
                    OsConstants.S_ISDIR(mode) -> {
                        stack.addLast(entry)
                    }
                    OsConstants.S_ISREG(mode) -> {
                        // 普通文件（含硬链接）：按 (dev, ino) 去重，同一磁盘块只计一次；按块占用计大小。
                        val dev = stat?.st_dev ?: 0L
                        val ino = stat?.st_ino ?: 0L
                        if (ino > 0 && !seenDevIno.add(dev to ino)) return@forEach
                        count += 1
                        // st_blocks * 512 是真实磁盘块占用；lstat 失败（stat==null）或 st_blocks 不可得时回退 length()。
                        val blockBytes = stat?.st_blocks?.let { it * 512L }
                        bytes += blockBytes ?: runCatching { entry.length() }.getOrNull() ?: 0L
                    }
                    else -> {
                        // mode == 0（lstat 失败）或其他类型：用 File 回退判断，避免目录子树被漏算。
                        if (entry.isDirectory) {
                            stack.addLast(entry)
                        } else if (entry.isFile) {
                            count += 1
                            bytes += runCatching { entry.length() }.getOrNull() ?: 0L
                        }
                    }
                }
            }
        }
        return SandboxWorkspaceDirUsage(bytes = bytes, fileCount = count)
    }

    fun friendlyName(treeUri: String, fallback: String): String {
        val doc = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(treeUri)) }.getOrNull()
        return doc?.name?.takeIf { it.isNotBlank() } ?: fallback
    }

    fun friendlyShortPath(treeUri: String): String {
        val decoded = runCatching {
            val raw = Uri.parse(treeUri)
            val path = Uri.decode(raw.pathSegments.dropWhile { it != "tree" }.drop(1).joinToString("/")).replace(':', '/')
            path.substringAfter('/').takeIf { it.isNotBlank() }
        }.getOrNull()
        if (!decoded.isNullOrBlank()) return "/$decoded"
        val friendly = friendlyName(treeUri, treeUri)
        return if (friendly != treeUri) "/$friendly" else treeUri
    }

    fun resolveRoot(treeUri: String): DocumentFile? = runCatching {
        DocumentFile.fromTreeUri(context, Uri.parse(treeUri))
    }.getOrNull()?.takeIf { it.isDirectory }

    /** Resolve a workspace path without reading its contents. */
    suspend fun resolveWorkspaceEntry(id: String, path: String): WorkspaceFileEntry? = withContext(Dispatchers.IO) {
        val workspace = getById(id) ?: return@withContext null
        val normalized = runCatching { normalizeWorkspaceRelativePath(path) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return@withContext null
        when (workspace.type) {
            WorkspaceType.LIGHTWEIGHT -> {
                val root = workspace.treeUri?.let(::resolveRoot) ?: return@withContext null
                val target = safRepository.resolve(root, normalized)
                    ?: return@withContext null
                WorkspaceFileEntry(
                    path = normalized,
                    name = target.name ?: normalized.substringAfterLast('/'),
                    isDirectory = target.isDirectory,
                    sizeBytes = target.length().coerceAtLeast(0L),
                    updatedAt = target.lastModified(),
                )
            }

            WorkspaceType.SANDBOX -> try {
                resolveSandboxWorkspaceEntry(
                    manager = sandboxManager,
                    workspaceId = id,
                    mounts = dao.getSandboxMounts(id),
                    normalizedPath = normalized,
                    sourceForMount = { mount -> mountSourceFile(mount) },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Resolve a regular file from either workspace implementation without reading its contents. */
    suspend fun resolveWorkspaceFile(id: String, path: String): WorkspaceFileEntry? =
        resolveWorkspaceEntry(id, path)?.takeIf { !it.isDirectory }

    /**
     * 列出工作区内指定目录下的子目录，用于工作目录（cwd）选择器。
     * 轻量工作区与沙盒工作区（含外部挂载手机目录）统一走此入口。
     */
    suspend fun listWorkspaceDirectories(id: String, path: String = ""): List<WorkspaceFileEntry> =
        withContext(Dispatchers.IO) {
            val workspace = getById(id) ?: error("Workspace is unavailable")
            val normalized = normalizeWorkspaceRelativePath(path)
            when (workspace.type) {
                WorkspaceType.LIGHTWEIGHT -> {
                    val root = workspace.treeUri?.let(::resolveRoot)
                        ?: error("Workspace folder is unavailable")
                    val target = if (normalized.isEmpty()) root else safRepository.resolve(root, normalized)
                    require(target != null && target.isDirectory) { "Directory is unavailable" }
                    safRepository.listChildren(root, normalized).filter { it.isDirectory }
                }

                WorkspaceType.SANDBOX -> {
                    listSandboxFiles(id, normalized, SandboxStorageArea.FILES).filter { it.isDirectory }
                }
            }
        }

    /**
     * 在工作区内创建子目录，供工作目录选择器内“新建文件夹”使用。
     */
    suspend fun createWorkspaceDirectory(
        id: String,
        parentPath: String,
        folderName: String,
    ): WorkspaceFileEntry = withContext(Dispatchers.IO) {
        val workspace = getById(id) ?: error("Workspace is unavailable")
        val normalizedParent = normalizeWorkspaceRelativePath(parentPath)
        val cleanName = folderName.trim().take(200)
        require(cleanName.isNotEmpty()) { "Folder name is required" }
        require(
            cleanName != "." &&
                cleanName != ".." &&
                !cleanName.contains('/') &&
                !cleanName.contains('\\') &&
                !cleanName.contains('\u0000')
        ) {
            "Folder name is invalid"
        }
        val targetRel = joinRelative(normalizedParent, cleanName)
        when (workspace.type) {
            WorkspaceType.LIGHTWEIGHT -> {
                val root = workspace.treeUri?.let(::resolveRoot)
                    ?: error("Workspace folder is unavailable")
                val parent = if (normalizedParent.isEmpty()) {
                    root
                } else {
                    safRepository.resolve(root, normalizedParent)
                } ?: error("Parent directory not found")
                require(parent.isDirectory) { "Parent path is not a directory" }
                val existing = parent.findFile(cleanName)
                if (existing != null) {
                    require(existing.isDirectory) { "A file with the same name already exists" }
                    WorkspaceFileEntry(
                        path = targetRel,
                        name = existing.name ?: cleanName,
                        isDirectory = true,
                        sizeBytes = 0L,
                        updatedAt = existing.lastModified(),
                    )
                } else {
                    val created = parent.createDirectory(cleanName)
                        ?: error("Failed to create directory")
                    WorkspaceFileEntry(
                        path = targetRel,
                        name = created.name ?: cleanName,
                        isDirectory = true,
                        sizeBytes = 0L,
                        updatedAt = created.lastModified(),
                    )
                }
            }

            WorkspaceType.SANDBOX -> sandboxLock(id).withLock {
                val mounts = dao.getSandboxMounts(id)
                val resolvedTarget = resolveSandboxMount(mounts, targetRel)
                if (resolvedTarget != null) {
                    val sourceRoot = mountSourceFile(resolvedTarget.mount)
                    val targetDir = if (resolvedTarget.relativePath.isEmpty()) {
                        sourceRoot
                    } else {
                        File(sourceRoot, resolvedTarget.relativePath)
                    }
                    val canonicalRoot = sourceRoot.canonicalFile
                    val canonicalParent = targetDir.parentFile?.canonicalFile ?: canonicalRoot
                    require(
                        canonicalParent.path == canonicalRoot.path ||
                            canonicalParent.path.startsWith(canonicalRoot.path + File.separator)
                    ) { "Path escapes mounted folder" }
                    if (targetDir.exists()) {
                        require(targetDir.isDirectory) { "A file with the same name already exists" }
                    } else {
                        require(targetDir.mkdirs() || targetDir.isDirectory) { "Failed to create directory" }
                    }
                    WorkspaceFileEntry(
                        path = targetRel,
                        name = targetDir.name,
                        isDirectory = true,
                        sizeBytes = 0L,
                        updatedAt = targetDir.lastModified(),
                        mountId = resolvedTarget.mount.id,
                    )
                } else {
                    val existing = sandboxManager.resolveEntry(id, targetRel)
                    if (existing != null) {
                        require(existing.isDirectory) { "A file with the same name already exists" }
                        existing.toWorkspaceEntry()
                    } else {
                        sandboxManager.ensureFilesDirectory(id, targetRel)
                        sandboxManager.resolveEntry(id, targetRel)?.toWorkspaceEntry()
                            ?: WorkspaceFileEntry(
                                path = targetRel,
                                name = cleanName,
                                isDirectory = true,
                                sizeBytes = 0L,
                                updatedAt = System.currentTimeMillis(),
                            )
                    }
                }
            }
        }
    }

    /** 检查工作区内某目录当前是否存在（空路径检查工作区根目录本身）。 */
    suspend fun workspaceDirectoryExists(id: String, path: String): Boolean = withContext(Dispatchers.IO) {
        val workspace = getById(id) ?: return@withContext false
        val normalized = runCatching { normalizeWorkspaceRelativePath(path) }.getOrNull()
            ?: return@withContext false
        if (normalized.isEmpty()) {
            return@withContext when (workspace.type) {
                WorkspaceType.LIGHTWEIGHT -> workspace.treeUri?.let(::resolveRoot) != null
                WorkspaceType.SANDBOX -> sandboxManager.workspaceDirAvailable(id)
            }
        }
        resolveWorkspaceEntry(id, normalized)?.isDirectory == true
    }

    /**
     * 统一解析工作区内实际存在的目录（轻量 SAF 与沙盒工作区共用）。
     *
     * 若目标目录已不存在，逐级向上回退到最近一个真实存在的上级目录（最远退回根目录 `""`），
     * 不擅自重建已删除目录，保证界面选择器、模型提示词、文件工具和沙盒命令看到同一目录。
     */
    suspend fun resolveExistingWorkspaceDirectory(
        id: String,
        preferredCwd: String,
    ): me.rerere.rikkahub.data.model.ResolvedWorkspaceDirectory = withContext(Dispatchers.IO) {
        me.rerere.rikkahub.data.model.resolveExistingWorkspaceDirectoryPath(preferredCwd) { candidate ->
            workspaceDirectoryExists(id, candidate)
        }
    }

    /**
     * 解析沙盒命令的默认工作目录（相对 `/workspace` 的路径）。
     * 复用于统一的存在性解析逻辑，绝不擅自重建已删除的目录，也避免 `proot -w` 启动报错。
     */
    suspend fun resolveEffectiveSandboxCwd(id: String, preferredCwd: String): String =
        resolveExistingWorkspaceDirectory(id, preferredCwd).resolvedCwd

    /** Return a direct URI when the file is SAF-backed; sandbox files need a temporary export. */
    suspend fun resolveWorkspaceFileUri(id: String, path: String): Uri? = withContext(Dispatchers.IO) {
        val workspace = getById(id) ?: return@withContext null
        if (workspace.type != WorkspaceType.LIGHTWEIGHT) return@withContext null
        val normalized = runCatching { normalizeWorkspaceRelativePath(path) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return@withContext null
        val root = workspace.treeUri?.let(::resolveRoot) ?: return@withContext null
        safRepository.resolve(root, normalized)?.takeIf { it.isFile }?.uri
    }

    /** Stream the current file into [output], rechecking the workspace path at click time. */
    suspend fun exportWorkspaceFile(
        id: String,
        path: String,
        output: OutputStream,
        area: SandboxStorageArea = SandboxStorageArea.FILES,
    ) = withContext(Dispatchers.IO) {
        val workspace = getById(id) ?: error("Workspace is unavailable")
        val normalized = runCatching { normalizeWorkspaceRelativePath(path) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: error("Invalid workspace file path")
        when (workspace.type) {
            WorkspaceType.LIGHTWEIGHT -> {
                val root = workspace.treeUri?.let(::resolveRoot) ?: error("Workspace folder is unavailable")
                val target = safRepository.resolve(root, normalized)?.takeIf { it.isFile }
                    ?: error("File is unavailable")
                context.contentResolver.openInputStream(target.uri)?.use { input ->
                    input.copyTo(output)
                } ?: error("Unable to read file")
            }

            WorkspaceType.SANDBOX -> exportSandboxFile(id, normalized, output, area)
        }
    }

    /**
     * 读取工作区文件的文本内容，用于应用内查看器预览。沙盒与 SAF 工作区统一走此入口。
     *
     * - 流式读取，最多读 [maxChars] 个字符后截断，避免大文件整文件入内存。
     * - 读取前先嗅探前 [binarySniffBytes] 字节，含 NUL 字节则判定为二进制并返回 [ReadTextResult.Binary]。
     * - 按 UTF-8 宽容模式解码；检测到替换字符时标记 [ReadTextResult.encodingSuspect]。
     */
    suspend fun readWorkspaceFileText(
        id: String,
        path: String,
        maxChars: Int = 200_000,
        binarySniffBytes: Int = 8_192,
        area: SandboxStorageArea = SandboxStorageArea.FILES,
    ): ReadTextResult = withContext(Dispatchers.IO) {
        val workspace = getById(id) ?: return@withContext ReadTextResult.Unavailable
        val normalized = runCatching { normalizeWorkspaceRelativePath(path) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return@withContext ReadTextResult.Unavailable

        // 沙盒工作区需要先导出临时副本再读；tempFile 用于读完即删，避免缓存累积。
        var tempFile: File? = null
        val input: InputStream? = when (workspace.type) {
            WorkspaceType.LIGHTWEIGHT -> {
                val root = workspace.treeUri?.let(::resolveRoot)
                root?.let { safRepository.resolve(it, normalized)?.takeIf { it.isFile }?.uri }
                    ?.let { context.contentResolver.openInputStream(it) }
            }
            WorkspaceType.SANDBOX -> {
                val tempDir = File(context.cacheDir, "workspace_readtext/${id}").apply { mkdirs() }
                runCatching {
                    val temp = File.createTempFile("read_", ".tmp", tempDir)
                    temp.outputStream().use { out -> exportSandboxFile(id, normalized, out, area) }
                    tempFile = temp
                    temp.inputStream()
                }.getOrNull()
            }
        }

        if (input == null) return@withContext ReadTextResult.Unavailable
        try {
            input.use { stream ->
                when (val preview = stream.readTextFilePreview(maxChars, binarySniffBytes)) {
                    is TextFilePreviewResult.Success -> ReadTextResult.Success(
                        content = preview.content,
                        truncated = preview.truncated,
                        encodingSuspect = preview.encodingSuspect,
                    )

                    TextFilePreviewResult.Binary -> ReadTextResult.Binary
                    TextFilePreviewResult.Unavailable -> ReadTextResult.Unavailable
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            ReadTextResult.Unavailable
        } finally {
            tempFile?.let { runCatching { it.delete() } }
        }
    }

    /**
     * 读取工作区文件的原始字节，用于二进制文件（如 docx）的应用内预览。
     *
     * 与 [readWorkspaceFileText] 不同：不做文本/二进制嗅探，原样返回文件字节（最多 [maxBytes]）。
     * 文件不可用、读取失败、或超过 [maxBytes] 上限（避免大文件整文件入内存导致 OOM）时返回 null，
     * 调用方应回退到"用其他应用打开"。
     */
    suspend fun readWorkspaceFileBytes(
        id: String,
        path: String,
        area: SandboxStorageArea = SandboxStorageArea.FILES,
        maxBytes: Int = 20 * 1024 * 1024, // 20MB：docx 预览的合理上限，超出视为不适合应用内渲染
    ): ByteArray? = withContext(Dispatchers.IO) {
        val workspace = getById(id) ?: return@withContext null
        val normalized = runCatching { normalizeWorkspaceRelativePath(path) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: return@withContext null

        var tempFile: File? = null
        val input: InputStream? = when (workspace.type) {
            WorkspaceType.LIGHTWEIGHT -> {
                val root = workspace.treeUri?.let(::resolveRoot)
                root?.let { safRepository.resolve(it, normalized)?.takeIf { it.isFile }?.uri }
                    ?.let { context.contentResolver.openInputStream(it) }
            }
            WorkspaceType.SANDBOX -> {
                val tempDir = File(context.cacheDir, "workspace_readbytes/${id}").apply { mkdirs() }
                runCatching {
                    val temp = File.createTempFile("read_", ".tmp", tempDir)
                    temp.outputStream().use { out -> exportSandboxFile(id, normalized, out, area) }
                    tempFile = temp
                    temp.inputStream()
                }.getOrNull()
            }
        }

        if (input == null) return@withContext null
        try {
            // 限量读取：读到上限后再多读 1 字节判断是否超限，超限返回 null。
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8 * 1024)
            var total = 0
            while (total <= maxBytes) {
                val read = input.read(chunk, 0, minOf(chunk.size, maxBytes + 1 - total))
                if (read <= 0) break
                buffer.write(chunk, 0, read)
                total += read
            }
            if (total > maxBytes) return@withContext null
            buffer.toByteArray()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            null
        } finally {
            runCatching { input.close() }
            tempFile?.let { runCatching { it.delete() } }
        }
    }

    /** [readWorkspaceFileText] 的结果。 */
    sealed class ReadTextResult {
        data class Success(
            val content: String,
            val truncated: Boolean,
            val encodingSuspect: Boolean,
        ) : ReadTextResult()

        /** 文件内容疑似二进制（检测到 NUL 字节），不适合文本查看器。 */
        data object Binary : ReadTextResult()

        /** 文件不可用或读取失败。 */
        data object Unavailable : ReadTextResult()
    }

    private suspend fun resolve(record: WorkspaceEntity): Workspace? = when (record.type) {
        WorkspaceType.LIGHTWEIGHT -> dao.getSafDetail(record.id)?.let { detail -> record.toWorkspace(treeUri = detail.treeUri) }
        WorkspaceType.SANDBOX -> dao.getSandboxDetail(record.id)?.let { detail -> record.toWorkspace(sandbox = detail) }
    }

    private fun WorkspaceEntity.toWorkspace(treeUri: String? = null, sandbox: SandboxWorkspaceEntity? = null) = Workspace(
        id = id,
        name = name,
        type = type,
        toolApprovals = toolApprovals,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastAccessAt = lastAccessAt,
        treeUri = treeUri,
        sandbox = sandbox,
    )

    private suspend fun requireSandbox(id: String): Workspace {
        val workspace = getById(id) ?: error("Workspace not found")
        require(workspace.type == WorkspaceType.SANDBOX) { "Workspace is not a sandbox" }
        return workspace
    }

    private suspend fun sandboxMountChildNames(id: String, parentPath: String): Set<String> {
        val normalizedParent = normalizeSandboxMountParentPath(parentPath)
        val parentRelative = sandboxMountRelativePath(normalizedParent)
        val localNames = runCatching {
            sandboxManager.listFiles(id, parentRelative, SandboxStorageArea.FILES).map { it.name }
        }.getOrDefault(emptyList())
        val mountNames = dao.getSandboxMounts(id)
            .filter { mountParentRelative(it) == parentRelative }
            .map { it.targetPath.substringAfterLast('/') }
        return (localNames + mountNames).toSet()
    }

    private suspend fun restoreSandboxMountMarker(id: String, marker: WorkspaceTransferMount) =
        sandboxLock(id).withLock {
            withContext(Dispatchers.IO) {
                requireSandbox(id)
                require(mountPathResolver.hasPersistedReadWritePermission(marker.treeUri)) {
                    "Folder permission is unavailable"
                }
                require(mountPathResolver.sourceMarkerMatches(marker.treeUri, marker.sourcePath)) {
                    "Mounted folder marker is invalid"
                }
                val targetPath = normalizeSandboxMountTarget(
                    marker.targetPath.substringBeforeLast('/', "/workspace"),
                    marker.targetPath.substringAfterLast('/'),
                )
                insertSandboxMountRecord(id, marker.treeUri, marker.sourcePath, targetPath)
            }
        }

    private suspend fun insertSandboxMountRecord(
        id: String,
        treeUri: String,
        sourcePath: String,
        targetPath: String,
    ): SandboxWorkspaceMountEntity {
        val canonicalSource = File(sourcePath).canonicalFile
        val targetRelative = sandboxMountRelativePath(targetPath)
        val parentPath = targetPath.substringBeforeLast('/', "/workspace")
        val mounts = dao.getSandboxMounts(id)
        require(mounts.none { File(it.sourcePath).canonicalFile == canonicalSource }) {
            "This folder is already mounted"
        }
        require(mounts.none { pathsOverlap(it.targetPath, targetPath) }) {
            "The mount path overlaps another mounted folder"
        }
        sandboxManager.ensureFilesDirectory(id, sandboxMountRelativePath(parentPath))
        require(!sandboxManager.filesPathExists(id, targetRelative)) { "A file or folder already exists at the mount path" }
        val mount = SandboxWorkspaceMountEntity(
            id = Uuid.random().toString(),
            workspaceId = id,
            treeUri = treeUri,
            sourcePath = canonicalSource.absolutePath,
            targetPath = targetPath,
            createdAt = System.currentTimeMillis(),
        )
        dao.insertSandboxMount(mount)
        registerMountPermission(treeUri)
        return mount
    }

    private suspend fun releaseTreePermissionIfUnused(treeUri: String) {
        if (dao.countSandboxMountsByTreeUri(treeUri) > 0) return
        unregisterMountPermission(treeUri)
        if (dao.getSafDetailByTreeUri(treeUri) != null) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(treeUri),
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }.onFailure { Log.w(TAG, "releaseTreePermissionIfUnused: ${it.message}") }
    }

    private suspend fun cleanupOrphanedMountPermissions() {
        registeredMountPermissions().forEach { treeUri ->
            releaseTreePermissionIfUnused(treeUri)
        }
    }

    private fun registerMountPermission(treeUri: String) {
        synchronized(MOUNT_PERMISSION_LOCK) {
            val prefs = context.getSharedPreferences(MOUNT_PERMISSION_PREFS, Context.MODE_PRIVATE)
            val updated = prefs.getStringSet(MOUNT_PERMISSION_URIS, emptySet()).orEmpty().toMutableSet()
            if (updated.add(treeUri)) prefs.edit().putStringSet(MOUNT_PERMISSION_URIS, updated).commit()
        }
    }

    private fun unregisterMountPermission(treeUri: String) {
        synchronized(MOUNT_PERMISSION_LOCK) {
            val prefs = context.getSharedPreferences(MOUNT_PERMISSION_PREFS, Context.MODE_PRIVATE)
            val updated = prefs.getStringSet(MOUNT_PERMISSION_URIS, emptySet()).orEmpty().toMutableSet()
            if (updated.remove(treeUri)) prefs.edit().putStringSet(MOUNT_PERMISSION_URIS, updated).commit()
        }
    }

    private fun registeredMountPermissions(): Set<String> = synchronized(MOUNT_PERMISSION_LOCK) {
        context.getSharedPreferences(MOUNT_PERMISSION_PREFS, Context.MODE_PRIVATE)
            .getStringSet(MOUNT_PERMISSION_URIS, emptySet())
            .orEmpty()
            .toSet()
    }

    private fun inspectSandboxMount(
        mount: SandboxWorkspaceMountEntity,
        allFilesGranted: Boolean = hasAllFilesAccess(),
    ): SandboxMountIssueReason? {
        if (!allFilesGranted) return SandboxMountIssueReason.MISSING_ALL_FILES_ACCESS
        if (!mountPathResolver.hasPersistedReadWritePermission(mount.treeUri)) {
            return SandboxMountIssueReason.MISSING_FOLDER_PERMISSION
        }
        val valid = runCatching {
            val resolved = mountPathResolver.resolve(Uri.parse(mount.treeUri))
            val stored = File(mount.sourcePath).canonicalFile
            val selected = File(resolved.sourcePath).canonicalFile
            stored == selected && stored.isDirectory && stored.canRead() && stored.canWrite()
        }.getOrDefault(false)
        return if (valid) null else SandboxMountIssueReason.SOURCE_UNAVAILABLE
    }

    private fun buildMountHealthSummary(
        mounts: List<SandboxWorkspaceMountEntity>,
        workspaceNameProvider: (SandboxWorkspaceMountEntity) -> String,
    ): SandboxMountHealthSummary {
        val allFilesGranted = hasAllFilesAccess()
        val invalid = mounts.mapNotNull { mount ->
            val issue = inspectSandboxMount(mount, allFilesGranted) ?: return@mapNotNull null
            SandboxMountStatus(
                mount = mount,
                workspaceName = workspaceNameProvider(mount),
                issue = issue,
            )
        }
        return SandboxMountHealthSummary(
            workspaceIds = invalid.map { it.mount.workspaceId }.toSet(),
            totalMounts = mounts.size,
            invalidMounts = invalid,
            missingAllFilesAccess = !allFilesGranted && mounts.isNotEmpty(),
        )
    }

    private fun mountSourceFile(mount: SandboxWorkspaceMountEntity): File {
        check(hasAllFilesAccess()) {
            "Mounted folder ${mount.targetPath} requires All files access permission; please re-authorize it in Workspace settings"
        }
        check(mountPathResolver.hasPersistedReadWritePermission(mount.treeUri)) {
            "Mounted folder ${mount.targetPath} permission is unavailable; please re-authorize it in Workspace settings"
        }
        val resolved = mountPathResolver.resolve(Uri.parse(mount.treeUri))
        val stored = File(mount.sourcePath).canonicalFile
        val selected = File(resolved.sourcePath).canonicalFile
        check(stored == selected) { "Mounted folder path no longer matches its permission: ${mount.targetPath}" }
        check(stored.isDirectory) { "Mounted folder is unavailable: ${mount.targetPath}" }
        return stored
    }

    private suspend fun resolveSandboxBindMounts(id: String, conversationId: String? = null): ResolvedSandboxBindMounts {
        val mounts = dao.getSandboxMounts(id)
        val allFilesGranted = hasAllFilesAccess()
        val activeBindMounts = mutableListOf<SandboxBindMount>()
        val skippedMounts = mutableListOf<SandboxMountStatus>()
        mounts.forEach { mount ->
            val issue = inspectSandboxMount(mount, allFilesGranted)
            if (issue != null) {
                Log.w(TAG, "resolveSandboxBindMounts: skipping unavailable mount ${mount.targetPath} ($issue)")
                skippedMounts += SandboxMountStatus(mount = mount, issue = issue)
            } else {
                val source = runCatching { mountSourceFile(mount) }.getOrNull()
                if (source == null) {
                    Log.w(TAG, "resolveSandboxBindMounts: skipping mount ${mount.targetPath} after resolve failure")
                    skippedMounts += SandboxMountStatus(mount = mount, issue = SandboxMountIssueReason.SOURCE_UNAVAILABLE)
                } else {
                    sandboxManager.ensureFilesDirectory(id, mountParentRelative(mount))
                    activeBindMounts += SandboxBindMount(source, mount.targetPath)
                }
            }
        }
        return ResolvedSandboxBindMounts(
            bindMounts = activeBindMounts + chatSessionBindMounts(context, conversationId),
            skippedMounts = skippedMounts,
        )
    }

    private suspend fun updateSandboxStatus(id: String, status: SandboxRootfsStatus, sourceUrl: String?, version: String?, installedAt: Long?) {
        dao.updateSandboxRootfs(id, status, sourceUrl, version, installedAt)
    }

    private fun rootfsVersion(url: String): String = url.substringBefore('?').substringAfterLast('/').take(128)

    private suspend fun validateName(name: String, fallback: String = "Workspace", excludeId: String? = null): String {
        // 重命名仍严格禁止重名；新建走 nextAvailableName 自动加序号
        val finalName = name.trim().ifBlank { fallback }.take(200)
        require(finalName.isNotEmpty()) { "Workspace name is invalid" }
        require(!isNameTaken(finalName, excludeId)) { "Workspace name already exists: $finalName" }
        return finalName
    }

    private suspend fun migrateDefaultToolApprovals(workspace: Workspace) {
        setToolApprovals(workspace.id, workspaceToolNames(workspace.type).associateWith(::toolDefaultNeedsApproval))
    }

    private fun isTreeUriAccessible(uriString: String): Boolean {
        val root = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(uriString)) }.getOrNull()
        return root?.isDirectory == true
    }

    private suspend fun cleanupAssistantReferences(workspaceId: String) {
        settingsStore.update { settings ->
            settings.copy(assistants = settings.assistants.map { assistant ->
                if (assistant.workspaceId == workspaceId) assistant.copy(workspaceId = null) else assistant
            })
        }
        // 同步清空会话侧的工作区覆写，避免指向已删除工作区的悬空引用。
        // 不静默吞异常：DB 写失败要留痕，否则旧覆写会持续被读到。
        try {
            conversationRepository.clearWorkspaceOverrideByWorkspaceId(workspaceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "cleanupAssistantReferences: clearWorkspaceOverrideByWorkspaceId failed for $workspaceId (${e.message})", e)
        }
        // 同步清空项目侧绑定到该工作区的引用，避免项目设置指向已删除工作区。
        try {
            db.projectDao().clearWorkspaceByWorkspaceId(workspaceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "cleanupAssistantReferences: clearWorkspaceByWorkspaceId failed for $workspaceId (${e.message})", e)
        }
        // 同步清内存：已加载到 ChatService 的会话里残留的覆写也一并置空，
        // UI 和下次工具装配都立刻看到「跟随助手」。
        runCatching { get<ChatService>().clearWorkspaceOverrideFromMemory(workspaceId) }
            .onFailure { Log.w(TAG, "cleanupAssistantReferences: clearWorkspaceOverrideFromMemory failed (${it.message})", it) }
    }

    private fun sandboxLock(id: String): Mutex = sandboxLocks.getOrPut(id) { Mutex() }

    private companion object {
        const val MOUNT_PERMISSION_PREFS = "sandbox_mount_permissions"
        const val MOUNT_PERMISSION_URIS = "tree_uris"
        val MOUNT_PERMISSION_LOCK = Any()
    }
}

private fun SandboxFileEntry.toWorkspaceEntry() = WorkspaceFileEntry(path, name, isDirectory, sizeBytes, updatedAt)

private fun SandboxFileEntry.toWorkspaceEntry(
    mount: SandboxWorkspaceMountEntity,
    workspacePath: String,
) = WorkspaceFileEntry(
    path = workspacePath,
    name = name,
    isDirectory = isDirectory,
    sizeBytes = sizeBytes,
    updatedAt = updatedAt,
    mountId = mount.id,
)

internal data class ResolvedSandboxMount(
    val mount: SandboxWorkspaceMountEntity,
    val targetRelative: String,
    val relativePath: String,
)

internal fun resolveSandboxWorkspaceEntry(
    manager: SandboxWorkspaceManager,
    workspaceId: String,
    mounts: List<SandboxWorkspaceMountEntity>,
    normalizedPath: String,
    sourceForMount: (SandboxWorkspaceMountEntity) -> File,
): WorkspaceFileEntry? {
    val resolved = resolveSandboxMount(mounts, normalizedPath)
    return if (resolved == null) {
        manager.resolveEntry(workspaceId, normalizedPath)?.toWorkspaceEntry()
    } else {
        manager.resolveExternalEntry(sourceForMount(resolved.mount), resolved.relativePath)
            ?.toWorkspaceEntry(resolved.mount, normalizedPath)
    }
}

internal fun resolveSandboxMount(
    mounts: List<SandboxWorkspaceMountEntity>,
    workspaceRelativePath: String,
): ResolvedSandboxMount? = mounts.mapNotNull { mount ->
    val target = sandboxMountRelativePath(mount.targetPath)
    when {
        workspaceRelativePath == target -> ResolvedSandboxMount(mount, target, "")
        workspaceRelativePath.startsWith("$target/") ->
            ResolvedSandboxMount(mount, target, workspaceRelativePath.removePrefix("$target/"))
        else -> null
    }
}.maxByOrNull { it.targetRelative.length }

private fun mountParentRelative(mount: SandboxWorkspaceMountEntity): String =
    sandboxMountRelativePath(mount.targetPath.substringBeforeLast('/', "/workspace"))

private fun isMountDescendantOf(mount: SandboxWorkspaceMountEntity, workspaceRelativePath: String): Boolean {
    return sandboxMountTargetIsDescendantOf(mount.targetPath, workspaceRelativePath)
}

internal fun sandboxMountTargetIsDescendantOf(targetPath: String, workspaceRelativePath: String): Boolean {
    if (workspaceRelativePath.isBlank()) return true
    val target = sandboxMountRelativePath(targetPath)
    return target.startsWith("${workspaceRelativePath.trimEnd('/')}/")
}

private fun pathsOverlap(first: String, second: String): Boolean =
    first == second || first.startsWith("$second/") || second.startsWith("$first/")

internal fun normalizeWorkspaceFileReferencePath(rawPath: String): String? {
    val normalized = runCatching { normalizeWorkspaceRelativePath(rawPath) }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
        ?: return null
    if (normalized.split('/').any { it.isBlank() }) return null
    return normalized
}

private fun normalizeWorkspaceRelativePath(rawPath: String): String {
    val normalized = rawPath.replace('\\', '/').trim().trim('/')
    require(!normalized.contains('\u0000')) { "Path contains an invalid character" }
    require(normalized.split('/').none { it == "." || it == ".." }) { "Path is invalid" }
    return normalized
}

private fun joinRelative(parent: String, child: String): String = when {
    parent.isBlank() -> child.trim('/')
    child.isBlank() -> parent.trim('/')
    else -> "${parent.trimEnd('/')}/${child.trimStart('/')}"
}

internal fun formatSkippedMountLabel(status: SandboxMountStatus): String = when (status.issue) {
    SandboxMountIssueReason.MISSING_ALL_FILES_ACCESS ->
        "${status.mount.targetPath} (missing All files access)"
    SandboxMountIssueReason.MISSING_FOLDER_PERMISSION ->
        "${status.mount.targetPath} (folder permission needs re-authorization)"
    SandboxMountIssueReason.SOURCE_UNAVAILABLE, null ->
        "${status.mount.targetPath} (folder unavailable)"
}

internal fun formatSkippedMountError(status: SandboxMountStatus): String = when (status.issue) {
    SandboxMountIssueReason.MISSING_ALL_FILES_ACCESS ->
        "Mounted folder ${status.mount.targetPath} requires All files access permission. Please re-authorize it in Workspace settings before accessing this folder."
    SandboxMountIssueReason.MISSING_FOLDER_PERMISSION ->
        "Mounted folder ${status.mount.targetPath} lost its folder access permission (for example after reinstalling or restoring a backup). Please re-authorize it in Workspace settings before accessing this folder."
    SandboxMountIssueReason.SOURCE_UNAVAILABLE, null ->
        "Mounted folder ${status.mount.targetPath} is currently unavailable on the phone. Please re-authorize or unmount it in Workspace settings."
}

private data class ShellCommandToken(
    val value: String,
    val isCommandPosition: Boolean,
)

/**
 * 检查命令行是否直接访问了被跳过的失效挂载目录：
 * - 工作目录位于失效挂载内时直接拦截；
 * - 命令参数或路径（绝对路径、相对路径、重定向目标、选项赋值等）解析后落在失效挂载内时拦截；
 * - 不碰失效挂载的普通命令（例如操作 /workspace 其他文件或 /upload）放行。
 */
internal fun findTouchedSkippedMount(
    cwdRelative: String,
    command: String,
    skippedMounts: List<SandboxMountStatus>,
): SandboxMountStatus? {
    if (skippedMounts.isEmpty()) return null
    val statusByMountId = skippedMounts.associateBy { it.mount.id }
    val skippedEntities = skippedMounts.map { it.mount }
    val normalizedCwd = cwdRelative.replace('\\', '/').trim().trim('/')
    if (normalizedCwd.isNotEmpty()) {
        resolveSandboxMount(skippedEntities, normalizedCwd)?.let { matched ->
            return statusByMountId[matched.mount.id]
        }
    }
    val cwdAbsolute = if (normalizedCwd.isEmpty()) "/workspace" else "/workspace/$normalizedCwd"
    for (token in tokenizeShellCommand(command)) {
        for (candidate in extractPathCandidates(token)) {
            val resolvedRelative = resolveCandidateWorkspaceRelativePath(candidate, cwdAbsolute) ?: continue
            if (resolvedRelative.isEmpty()) continue
            resolveSandboxMount(skippedEntities, resolvedRelative)?.let { matched ->
                return statusByMountId[matched.mount.id]
            }
        }
    }
    return null
}

private fun tokenizeShellCommand(command: String): List<ShellCommandToken> {
    val tokens = mutableListOf<ShellCommandToken>()
    val current = StringBuilder()
    var inSingleQuote = false
    var inDoubleQuote = false
    var escaped = false
    var hasTokenContent = false
    var expectCommand = true

    fun flushToken() {
        if (!hasTokenContent) return
        val value = current.toString()
        val isEnvAssignment = expectCommand && isShellEnvAssignment(value)
        tokens += ShellCommandToken(value = value, isCommandPosition = expectCommand && !isEnvAssignment)
        if (!isEnvAssignment) {
            expectCommand = false
        }
        current.setLength(0)
        hasTokenContent = false
    }

    var index = 0
    while (index < command.length) {
        val ch = command[index]
        if (escaped) {
            current.append(ch)
            hasTokenContent = true
            escaped = false
            index++
            continue
        }
        if (inSingleQuote) {
            if (ch == '\'') {
                inSingleQuote = false
            } else {
                current.append(ch)
            }
            index++
            continue
        }
        if (inDoubleQuote) {
            when (ch) {
                '"' -> inDoubleQuote = false
                '\\' -> escaped = true
                else -> current.append(ch)
            }
            index++
            continue
        }
        when (ch) {
            '\\' -> {
                escaped = true
                hasTokenContent = true
            }
            '\'' -> {
                inSingleQuote = true
                hasTokenContent = true
            }
            '"' -> {
                inDoubleQuote = true
                hasTokenContent = true
            }
            '#' -> {
                if (!hasTokenContent) {
                    while (index < command.length && command[index] != '\n') index++
                    continue
                } else {
                    current.append(ch)
                }
            }
            ' ', '\t' -> flushToken()
            '\n', '\r', ';', '|', '&', '(', ')', '{', '}' -> {
                flushToken()
                expectCommand = true
            }
            '<', '>' -> {
                flushToken()
            }
            else -> {
                current.append(ch)
                hasTokenContent = true
            }
        }
        index++
    }
    flushToken()
    return tokens
}

private fun isShellEnvAssignment(token: String): Boolean {
    val eq = token.indexOf('=')
    if (eq <= 0) return false
    val name = token.substring(0, eq)
    return name.first().let { it == '_' || it.isLetter() } &&
        name.all { it == '_' || it.isLetterOrDigit() }
}

private fun extractPathCandidates(token: ShellCommandToken): List<String> {
    val raw = token.value.trim()
    if (raw.isEmpty()) return emptyList()
    val eqIndex = raw.indexOf('=')
    if (eqIndex in 1 until raw.lastIndex) {
        val rhs = raw.substring(eqIndex + 1).trim()
        return if (rhs.isNotEmpty() && !rhs.startsWith('-')) listOf(rhs) else emptyList()
    }
    if (raw.startsWith('-')) return emptyList()
    if (token.isCommandPosition && '/' !in raw) return emptyList()
    return listOf(raw)
}

private fun resolveCandidateWorkspaceRelativePath(candidate: String, cwdAbsolute: String): String? {
    val normalizedRaw = candidate.replace('\\', '/').trim()
    if (normalizedRaw.isEmpty() || '\u0000' in normalizedRaw) return null
    val combined = if (normalizedRaw.startsWith('/')) {
        normalizedRaw
    } else {
        "$cwdAbsolute/$normalizedRaw"
    }
    val segments = mutableListOf<String>()
    for (part in combined.split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            else -> segments.add(part)
        }
    }
    if (segments.isEmpty() || segments.first() != "workspace") return null
    return segments.drop(1).joinToString("/")
}
