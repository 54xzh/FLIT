package me.rerere.rikkahub.data.repository

import androidx.room.withTransaction
import androidx.work.WorkInfo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.dao.ChatEpisodeDAO
import me.rerere.rikkahub.data.db.dao.ChatEpisodeSummarySourceRow
import me.rerere.rikkahub.data.db.dao.MemoryDAO
import me.rerere.rikkahub.data.db.dao.MemorySummaryDao
import me.rerere.rikkahub.data.db.dao.MemorySummarySourceRow
import me.rerere.rikkahub.data.db.entity.MemorySummaryChangeEntity
import me.rerere.rikkahub.data.db.entity.MemorySummaryChangeType
import me.rerere.rikkahub.data.db.entity.MemorySummaryRequirementEntity
import me.rerere.rikkahub.data.db.entity.MemorySummaryStateEntity
import me.rerere.rikkahub.data.db.entity.MemorySummaryUpdateMode
import me.rerere.rikkahub.data.db.entity.MemorySummaryVersionEntity
import me.rerere.rikkahub.data.db.entity.MemoryType
import me.rerere.rikkahub.data.db.entity.MemoryEntity
import me.rerere.rikkahub.data.db.entity.ChatEpisodeEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

data class MemorySummaryStatus(
    val activeVersion: MemorySummaryVersionEntity? = null,
    val pendingChangeCount: Int = 0,
    val activeRevision: Long = 0,
    val requiresFullUpdate: Boolean = false,
)

data class MemorySummaryActiveSnapshot(
    val activeVersion: MemorySummaryVersionEntity? = null,
    val revision: Long = 0,
    val requiresFullUpdate: Boolean = false,
)

data class MemorySummaryRequirementChangePublishResult(
    val operation: MemorySummaryVersionOperationResult,
    val versionId: Long? = null,
)

enum class MemorySummaryMemoryScope {
    ADDED,
    ALL,
}

data class MemorySummaryUpdateOptions(
    val includeActiveSummary: Boolean = true,
    val includeRecentRequirements: Boolean = true,
    val memoryScope: MemorySummaryMemoryScope = MemorySummaryMemoryScope.ADDED,
)

enum class MemorySummaryVersionOperationResult {
    SUCCESS,
    VERSION_NOT_FOUND,
    STALE_ACTIVE_VERSION,
    CANNOT_DELETE_ACTIVE,
    EMPTY_CONTENT,
    UNCHANGED_CONTENT,
    SUMMARY_DISABLED,
}

data class MemorySummarySource(
    val type: Int,
    val id: Int,
    val content: String,
    val timestamp: Long,
    val timestampLabel: String,
)

private fun MemoryEntity.toSummarySource() = MemorySummarySource(
    type = MemoryType.CORE,
    id = id,
    content = content,
    timestamp = updatedAt ?: createdAt,
    timestampLabel = if (updatedAt != null) "Updated" else "Created",
)

private fun ChatEpisodeEntity.toSummarySource() = MemorySummarySource(
    type = MemoryType.EPISODIC,
    id = id,
    content = content,
    timestamp = updatedAt ?: endTime,
    timestampLabel = if (updatedAt != null) "Updated" else "Ended",
)

private fun MemorySummarySourceRow.toSummarySource() = MemorySummarySource(
    type = MemoryType.CORE,
    id = id,
    content = content,
    timestamp = updatedAt ?: createdAt,
    timestampLabel = if (updatedAt != null) "Updated" else "Created",
)

private fun ChatEpisodeSummarySourceRow.toSummarySource() = MemorySummarySource(
    type = MemoryType.EPISODIC,
    id = id,
    content = content,
    timestamp = updatedAt ?: endTime,
    timestampLabel = if (updatedAt != null) "Updated" else "Ended",
)

/** A summary is either the assistant-wide history or a private project history. */
sealed interface MemorySummaryTarget {
    val assistantId: String
    val storageKey: String

    data class Global(override val assistantId: String) : MemorySummaryTarget {
        override val storageKey: String = assistantId
    }

    data class Project(
        override val assistantId: String,
        val projectId: String,
    ) : MemorySummaryTarget {
        override val storageKey: String = "project:$assistantId:$projectId"
    }
}

class MemorySummaryRepository(
    private val summaryDao: MemorySummaryDao,
    private val memoryDao: MemoryDAO,
    private val episodeDao: ChatEpisodeDAO,
    private val database: AppDatabase,
    private val scheduler: MemorySummaryScheduler,
) {
    fun observeVersions(target: MemorySummaryTarget): Flow<List<MemorySummaryVersionEntity>> =
        observeVersions(target.storageKey)

    fun observeStatus(target: MemorySummaryTarget): Flow<MemorySummaryStatus> =
        observeStatus(target.storageKey)

    suspend fun getActiveVersion(target: MemorySummaryTarget): MemorySummaryVersionEntity? =
        getActiveVersion(target.storageKey)

    suspend fun getActiveContent(target: MemorySummaryTarget): String =
        getActiveContent(target.storageKey)

    suspend fun getActiveSnapshot(target: MemorySummaryTarget): MemorySummaryActiveSnapshot =
        getActiveSnapshot(target.storageKey)

    suspend fun getPendingChanges(target: MemorySummaryTarget): List<MemorySummaryChangeEntity> =
        getPendingChanges(target.storageKey)

    suspend fun getCurrentMemoryCount(target: MemorySummaryTarget): Int = when (target) {
        is MemorySummaryTarget.Global -> getCurrentMemoryCount(target.assistantId)
        is MemorySummaryTarget.Project -> memoryDao.getMemoryCountOfProject(target.assistantId, target.projectId) +
            episodeDao.getEpisodeCountOfProject(target.assistantId, target.projectId)
    }

    suspend fun getAllSources(target: MemorySummaryTarget): List<MemorySummarySource> = when (target) {
        is MemorySummaryTarget.Global -> getAllSources(target.assistantId)
        is MemorySummaryTarget.Project -> sourcesOfProject(target)
    }

    suspend fun getAddedSources(
        target: MemorySummaryTarget,
        changes: List<MemorySummaryChangeEntity>,
    ): List<MemorySummarySource> = when (target) {
        is MemorySummaryTarget.Global -> getAddedSources(target.assistantId, changes)
        is MemorySummaryTarget.Project -> getAddedProjectSources(target, changes)
    }

    suspend fun getRecentRequirements(target: MemorySummaryTarget): List<String> =
        getRecentRequirements(target.storageKey)

    private suspend fun isTargetWritableInTransaction(
        target: MemorySummaryTarget,
        requireSummaryEnabled: Boolean,
    ): Boolean = when (target) {
        is MemorySummaryTarget.Global -> true
        is MemorySummaryTarget.Project -> {
            val project = database.projectDao().getProjectById(target.projectId)
            project != null &&
                project.assistantId == target.assistantId &&
                (!requireSummaryEnabled || project.enableMemorySummary)
        }
    }

    suspend fun publishVersion(
        target: MemorySummaryTarget,
        content: String,
        updateMode: Int,
        snapshotChanges: List<MemorySummaryChangeEntity>,
        expectedActiveVersionId: Long?,
        expectedRevision: Long,
    ): Boolean {
        val storageKey = target.storageKey
        return database.withTransaction {
            if (!isTargetWritableInTransaction(target, requireSummaryEnabled = true)) {
                return@withTransaction false
            }
            val currentState = summaryDao.getState(storageKey)
            val matchesExpectedState = if (expectedActiveVersionId == null) {
                currentState == null && expectedRevision == 0L
            } else {
                currentState?.activeVersionId == expectedActiveVersionId &&
                    currentState.revision == expectedRevision
            }
            if (!matchesExpectedState) return@withTransaction false

            val versionId = summaryDao.insertVersion(
                MemorySummaryVersionEntity(
                    assistantId = storageKey,
                    content = content.trim(),
                    generatedAt = System.currentTimeMillis(),
                    updateMode = updateMode,
                    sourceChangeCount = snapshotChanges.size,
                )
            )
            summaryDao.upsertState(
                MemorySummaryStateEntity(
                    assistantId = storageKey,
                    activeVersionId = versionId,
                    requiresFullUpdate = false,
                    revision = expectedRevision + 1,
                )
            )
            val staleIds = memorySummaryVersionIdsToPrune(
                versionsNewestFirst = summaryDao.getVersions(storageKey),
                activeVersionId = versionId,
            )
            if (staleIds.isNotEmpty()) summaryDao.deleteVersions(staleIds)
            snapshotChanges.forEach { change ->
                summaryDao.deleteChangeIfTokenMatches(
                    assistantId = change.assistantId,
                    memoryType = change.memoryType,
                    memoryId = change.memoryId,
                    changeToken = change.changeToken,
                )
            }
            true
        }
    }

    fun requestManualUpdate(target: MemorySummaryTarget, options: MemorySummaryUpdateOptions): UUID =
        scheduler.enqueueManual(target, options)

    suspend fun markRequiresFullUpdate(target: MemorySummaryTarget) {
        markRequiresFullUpdate(target.storageKey)
    }

    suspend fun recordChange(
        target: MemorySummaryTarget,
        memoryType: Int,
        memoryId: Int,
        requestedType: Int,
    ) = recordChangeForTarget(target, memoryType, memoryId, requestedType)

    private suspend fun sourcesOfProject(target: MemorySummaryTarget.Project): List<MemorySummarySource> = buildList {
        memoryDao.getProjectMemorySummarySources(target.assistantId, target.projectId).forEach { memory ->
            add(memory.toSummarySource())
        }
        episodeDao.getProjectEpisodeSummarySources(target.assistantId, target.projectId).forEach { episode ->
            add(episode.toSummarySource())
        }
    }.filter { it.content.isNotBlank() }.sortedBy { it.timestamp }

    private suspend fun getAddedProjectSources(
        target: MemorySummaryTarget.Project,
        changes: List<MemorySummaryChangeEntity>,
    ): List<MemorySummarySource> = buildList {
        changes.filter { it.changeType == MemorySummaryChangeType.ADDED }.forEach { change ->
            when (change.memoryType) {
                MemoryType.CORE -> memoryDao.getMemoryById(change.memoryId)
                    ?.takeIf { it.assistantId == target.assistantId && it.projectId == target.projectId }
                    ?.let { add(it.toSummarySource()) }
                MemoryType.EPISODIC -> episodeDao.getEpisodeById(change.memoryId)
                    ?.takeIf { it.assistantId == target.assistantId && it.projectId == target.projectId }
                    ?.let { add(it.toSummarySource()) }
            }
        }
    }.filter { it.content.isNotBlank() }.sortedBy { it.timestamp }
    fun observeVersions(assistantId: String): Flow<List<MemorySummaryVersionEntity>> =
        summaryDao.observeVersions(assistantId)

    fun observeStatus(assistantId: String): Flow<MemorySummaryStatus> = combine(
        summaryDao.observeActiveVersion(assistantId),
        summaryDao.observeState(assistantId),
        summaryDao.observeChangeCount(assistantId),
    ) { activeVersion, state, pending ->
        MemorySummaryStatus(
            activeVersion = activeVersion,
            pendingChangeCount = pending,
            activeRevision = state?.revision ?: 0,
            requiresFullUpdate = state?.requiresFullUpdate ?: false,
        )
    }

    suspend fun getActiveVersion(assistantId: String): MemorySummaryVersionEntity? =
        summaryDao.getActiveVersion(assistantId)

    suspend fun getActiveSnapshot(assistantId: String): MemorySummaryActiveSnapshot =
        database.withTransaction {
            val state = summaryDao.getState(assistantId)
            MemorySummaryActiveSnapshot(
                activeVersion = summaryDao.getActiveVersion(assistantId),
                revision = state?.revision ?: 0,
                requiresFullUpdate = state?.requiresFullUpdate ?: false,
            )
        }

    suspend fun getVersion(assistantId: String, versionId: Long): MemorySummaryVersionEntity? =
        summaryDao.getVersion(assistantId, versionId)

    suspend fun getActiveContent(assistantId: String): String =
        summaryDao.getActiveVersion(assistantId)?.content.orEmpty()

    suspend fun getPendingChanges(assistantId: String): List<MemorySummaryChangeEntity> =
        summaryDao.getChanges(assistantId)

    suspend fun getPendingChangeCount(assistantId: String): Int =
        summaryDao.getChangeCount(assistantId)

    suspend fun getRecentRequirements(assistantId: String): List<String> =
        summaryDao.getLatestRequirements(assistantId, RECENT_REQUIREMENT_LIMIT)
            .asReversed()
            .map(MemorySummaryRequirementEntity::requirement)

    suspend fun getCurrentMemoryCount(assistantId: String): Int =
        memoryDao.getExposedMemoryCountOfAssistant(assistantId) + episodeDao.getExposedEpisodeCountOfAssistant(assistantId)

    suspend fun markRequiresFullUpdate(assistantId: String) {
        summaryDao.markRequiresFullUpdate(assistantId)
    }

    suspend fun getAllSources(assistantId: String): List<MemorySummarySource> = buildList {
        memoryDao.getExposedMemorySummarySourcesOfAssistant(assistantId).forEach { memory ->
            add(memory.toSummarySource())
        }
        episodeDao.getExposedEpisodeSummarySourcesOfAssistant(assistantId).forEach { episode ->
            add(episode.toSummarySource())
        }
    }.filter { it.content.isNotBlank() }.sortedBy { it.timestamp }

    suspend fun getAddedSources(
        assistantId: String,
        changes: List<MemorySummaryChangeEntity>,
    ): List<MemorySummarySource> = buildList {
        changes.filter { it.changeType == MemorySummaryChangeType.ADDED }.forEach { change ->
            when (change.memoryType) {
                MemoryType.CORE -> memoryDao.getExposedMemoryById(change.memoryId)?.takeIf { it.assistantId == assistantId }?.let { memory ->
                    add(
                        MemorySummarySource(
                            type = MemoryType.CORE,
                            id = memory.id,
                            content = memory.content,
                            timestamp = memory.updatedAt ?: memory.createdAt,
                            timestampLabel = if (memory.updatedAt != null) "Updated" else "Created",
                        )
                    )
                }

                MemoryType.EPISODIC -> episodeDao.getExposedEpisodeById(change.memoryId)?.takeIf { it.assistantId == assistantId }?.let { episode ->
                    add(
                        MemorySummarySource(
                            type = MemoryType.EPISODIC,
                            id = episode.id,
                            content = episode.content,
                            timestamp = episode.updatedAt ?: episode.endTime,
                            timestampLabel = if (episode.updatedAt != null) "Updated" else "Ended",
                        )
                    )
                }
            }
        }
    }.filter { it.content.isNotBlank() }.sortedBy { it.timestamp }

    fun formatSources(sources: List<MemorySummarySource>): String = sources.joinToString("\n\n") { source ->
        val type = if (source.type == MemoryType.CORE) "CORE" else "EPISODIC"
        val date = Instant.ofEpochMilli(source.timestamp)
            .atZone(ZoneId.systemDefault())
            .toLocalDate()
            .format(DateTimeFormatter.ISO_LOCAL_DATE)
        "[$type][ID: ${source.id}][${source.timestampLabel}: $date]\n${source.content.trim()}"
    }

    suspend fun recordChange(
        assistantId: String,
        memoryType: Int,
        memoryId: Int,
        requestedType: Int,
    ) = recordChangeForTarget(MemorySummaryTarget.Global(assistantId), memoryType, memoryId, requestedType)

    private suspend fun recordChangeForTarget(
        target: MemorySummaryTarget,
        memoryType: Int,
        memoryId: Int,
        requestedType: Int,
    ) {
        val storageKey = target.storageKey
        val recorded = database.withTransaction {
            if (!isTargetWritableInTransaction(target, requireSummaryEnabled = false)) {
                return@withTransaction false
            }
            val existing = summaryDao.getChange(storageKey, memoryType, memoryId)
            val mergedType = mergeMemorySummaryChangeType(existing?.changeType, requestedType)
            if (mergedType == null) {
                summaryDao.deleteChange(storageKey, memoryType, memoryId)
            } else {
                summaryDao.upsertChange(
                    MemorySummaryChangeEntity(
                        assistantId = storageKey,
                        memoryType = memoryType,
                        memoryId = memoryId,
                        changeType = mergedType,
                        changedAt = System.currentTimeMillis(),
                        changeToken = UUID.randomUUID().toString(),
                    )
                )
            }
            true
        }
        if (recorded) {
            scheduler.enqueueAutomatic(target)
        }
    }

    /**
     * Records a large episodic deletion in one transaction. The caller decides
     * whether a summary job should be scheduled now; bulk maintenance uses the
     * next normal cycle to avoid an unexpected second model bill.
     */
    suspend fun recordEpisodeDeletions(
        episodeIdsByAssistant: Map<String, List<Int>>,
        scheduleAutomatically: Boolean,
    ) {
        if (episodeIdsByAssistant.isEmpty()) return
        database.withTransaction {
            episodeIdsByAssistant.forEach { (assistantId, episodeIds) ->
                episodeIds.distinct().forEach { episodeId ->
                    val existing = summaryDao.getChange(
                        assistantId,
                        MemoryType.EPISODIC,
                        episodeId,
                    )
                    val mergedType = mergeMemorySummaryChangeType(
                        existing?.changeType,
                        MemorySummaryChangeType.DELETED,
                    )
                    if (mergedType == null) {
                        summaryDao.deleteChange(assistantId, MemoryType.EPISODIC, episodeId)
                    } else {
                        summaryDao.upsertChange(
                            MemorySummaryChangeEntity(
                                assistantId = assistantId,
                                memoryType = MemoryType.EPISODIC,
                                memoryId = episodeId,
                                changeType = mergedType,
                                changedAt = System.currentTimeMillis(),
                                changeToken = UUID.randomUUID().toString(),
                            ),
                        )
                    }
                }
            }
        }
        if (scheduleAutomatically) {
            episodeIdsByAssistant.keys.forEach(scheduler::enqueueAutomatic)
        }
    }

    fun scheduleAutomaticAfter(assistantId: String, delayMillis: Long) {
        scheduler.enqueueAutomatic(assistantId, delayMillis.coerceAtLeast(0L))
    }

    /**
     * Persists a generated version only when the active selection has not changed since generation
     * began. A stale response is discarded so explicit user choices always win.
     */
    suspend fun publishVersion(
        assistantId: String,
        content: String,
        updateMode: Int,
        snapshotChanges: List<MemorySummaryChangeEntity>,
        expectedActiveVersionId: Long?,
        expectedRevision: Long,
    ): Boolean {
        return database.withTransaction {
            val currentState = summaryDao.getState(assistantId)
            val matchesExpectedState = if (expectedActiveVersionId == null) {
                currentState == null && expectedRevision == 0L
            } else {
                currentState?.activeVersionId == expectedActiveVersionId &&
                    currentState.revision == expectedRevision
            }
            if (!matchesExpectedState) return@withTransaction false

            val versionId = summaryDao.insertVersion(
                MemorySummaryVersionEntity(
                    assistantId = assistantId,
                    content = content.trim(),
                    generatedAt = System.currentTimeMillis(),
                    updateMode = updateMode,
                    sourceChangeCount = snapshotChanges.size,
                )
            )
            summaryDao.upsertState(
                MemorySummaryStateEntity(
                    assistantId = assistantId,
                    activeVersionId = versionId,
                    requiresFullUpdate = false,
                    revision = expectedRevision + 1,
                )
            )
            val staleIds = memorySummaryVersionIdsToPrune(
                versionsNewestFirst = summaryDao.getVersions(assistantId),
                activeVersionId = versionId,
            )
            if (staleIds.isNotEmpty()) summaryDao.deleteVersions(staleIds)
            snapshotChanges.forEach { change ->
                summaryDao.deleteChangeIfTokenMatches(
                    assistantId = change.assistantId,
                    memoryType = change.memoryType,
                    memoryId = change.memoryId,
                    changeToken = change.changeToken,
                )
            }
            true
        }
    }

    suspend fun activateVersion(
        assistantId: String,
        versionId: Long,
    ): MemorySummaryVersionOperationResult = activateVersion(
        target = MemorySummaryTarget.Global(assistantId),
        versionId = versionId,
    )

    suspend fun activateVersion(
        target: MemorySummaryTarget,
        versionId: Long,
    ): MemorySummaryVersionOperationResult {
        val storageKey = target.storageKey
        val result = database.withTransaction {
            if (!isTargetWritableInTransaction(target, requireSummaryEnabled = false)) {
                return@withTransaction MemorySummaryVersionOperationResult.VERSION_NOT_FOUND
            }
            val version = summaryDao.getVersion(storageKey, versionId)
                ?: return@withTransaction MemorySummaryVersionOperationResult.VERSION_NOT_FOUND
            val currentState = summaryDao.getState(storageKey)
            if (currentState?.activeVersionId == version.id) {
                return@withTransaction MemorySummaryVersionOperationResult.SUCCESS
            }
            summaryDao.upsertState(
                MemorySummaryStateEntity(
                    assistantId = storageKey,
                    activeVersionId = version.id,
                    requiresFullUpdate = true,
                    revision = (currentState?.revision ?: 0) + 1,
                )
            )
            resyncPendingChanges(target)
            MemorySummaryVersionOperationResult.SUCCESS
        }
        if (result == MemorySummaryVersionOperationResult.SUCCESS) {
            scheduler.enqueueAutomatic(target)
        }
        return result
    }

    suspend fun createManualVersion(
        target: MemorySummaryTarget,
        baseVersionId: Long,
        content: String,
    ): MemorySummaryVersionOperationResult = database.withTransaction {
        if (!isTargetWritableInTransaction(target, requireSummaryEnabled = false)) {
            return@withTransaction MemorySummaryVersionOperationResult.VERSION_NOT_FOUND
        }
        createManualVersionInternal(
            assistantId = target.storageKey,
            baseVersionId = baseVersionId,
            content = content,
        )
    }

    suspend fun createManualVersion(
        assistantId: String,
        baseVersionId: Long,
        content: String,
    ): MemorySummaryVersionOperationResult = database.withTransaction {
        createManualVersionInternal(
            assistantId = assistantId,
            baseVersionId = baseVersionId,
            content = content,
        )
    }

    private suspend fun createManualVersionInternal(
        assistantId: String,
        baseVersionId: Long,
        content: String,
    ): MemorySummaryVersionOperationResult {
        val baseVersion = summaryDao.getVersion(assistantId, baseVersionId)
            ?: return MemorySummaryVersionOperationResult.VERSION_NOT_FOUND
        val normalizedContent = content.trim()
        if (normalizedContent.isEmpty()) {
            return MemorySummaryVersionOperationResult.EMPTY_CONTENT
        }
        if (normalizedContent == baseVersion.content.trim()) {
            return MemorySummaryVersionOperationResult.UNCHANGED_CONTENT
        }
        val currentState = summaryDao.getState(assistantId)
        val editingHistory = currentState?.activeVersionId != baseVersion.id
        val versionId = summaryDao.insertVersion(
            MemorySummaryVersionEntity(
                assistantId = assistantId,
                content = normalizedContent,
                generatedAt = System.currentTimeMillis(),
                updateMode = MemorySummaryUpdateMode.MANUAL,
                sourceChangeCount = 0,
            )
        )
        summaryDao.upsertState(
            MemorySummaryStateEntity(
                assistantId = assistantId,
                activeVersionId = versionId,
                requiresFullUpdate = (currentState?.requiresFullUpdate ?: false) || editingHistory,
                revision = (currentState?.revision ?: 0) + 1,
            )
        )
        val staleIds = memorySummaryVersionIdsToPrune(
            versionsNewestFirst = summaryDao.getVersions(assistantId),
            activeVersionId = versionId,
        )
        if (staleIds.isNotEmpty()) summaryDao.deleteVersions(staleIds)
        return MemorySummaryVersionOperationResult.SUCCESS
    }

    /**
     * Saves a model-generated revision only when the summary that was sent to the model is still
     * active. Pending memory changes are deliberately left untouched: this operation only revises
     * the summary, not the memory library it was built from.
     */
    suspend fun publishRequirementChangeVersion(
        target: MemorySummaryTarget,
        expectedActiveVersionId: Long,
        expectedRevision: Long,
        content: String,
        requirement: String,
    ): MemorySummaryRequirementChangePublishResult = database.withTransaction {
        if (!isTargetWritableInTransaction(target, requireSummaryEnabled = true)) {
            return@withTransaction MemorySummaryRequirementChangePublishResult(
                operation = MemorySummaryVersionOperationResult.SUMMARY_DISABLED,
            )
        }
        publishRequirementChangeVersionInternal(
            assistantId = target.storageKey,
            expectedActiveVersionId = expectedActiveVersionId,
            expectedRevision = expectedRevision,
            content = content,
            requirement = requirement,
        )
    }

    suspend fun publishRequirementChangeVersion(
        assistantId: String,
        expectedActiveVersionId: Long,
        expectedRevision: Long,
        content: String,
        requirement: String,
    ): MemorySummaryRequirementChangePublishResult = database.withTransaction {
        publishRequirementChangeVersionInternal(
            assistantId = assistantId,
            expectedActiveVersionId = expectedActiveVersionId,
            expectedRevision = expectedRevision,
            content = content,
            requirement = requirement,
        )
    }

    private suspend fun publishRequirementChangeVersionInternal(
        assistantId: String,
        expectedActiveVersionId: Long,
        expectedRevision: Long,
        content: String,
        requirement: String,
    ): MemorySummaryRequirementChangePublishResult {
        val normalizedContent = content.trim()
        val normalizedRequirement = requirement.trim()
        if (normalizedContent.isEmpty()) {
            return MemorySummaryRequirementChangePublishResult(
                operation = MemorySummaryVersionOperationResult.EMPTY_CONTENT,
            )
        }
        val currentState = summaryDao.getState(assistantId)
        if (
            !matchesMemorySummaryActiveVersion(
                state = currentState,
                expectedActiveVersionId = expectedActiveVersionId,
                expectedRevision = expectedRevision,
            )
        ) {
            return MemorySummaryRequirementChangePublishResult(
                operation = MemorySummaryVersionOperationResult.STALE_ACTIVE_VERSION,
            )
        }
        val activeVersion = summaryDao.getVersion(assistantId, expectedActiveVersionId)
            ?: return MemorySummaryRequirementChangePublishResult(
                operation = MemorySummaryVersionOperationResult.VERSION_NOT_FOUND,
            )
        check(normalizedRequirement.isNotEmpty()) { "Memory summary requirement cannot be blank" }
        summaryDao.insertRequirement(
            MemorySummaryRequirementEntity(
                assistantId = assistantId,
                requirement = normalizedRequirement,
                createdAt = System.currentTimeMillis(),
            ),
        )
        summaryDao.deleteRequirementsExceptLatest(assistantId, RECENT_REQUIREMENT_LIMIT)
        if (normalizedContent == activeVersion.content.trim()) {
            return MemorySummaryRequirementChangePublishResult(
                operation = MemorySummaryVersionOperationResult.UNCHANGED_CONTENT,
            )
        }
        val versionId = summaryDao.insertVersion(
            MemorySummaryVersionEntity(
                assistantId = assistantId,
                content = normalizedContent,
                generatedAt = System.currentTimeMillis(),
                updateMode = MemorySummaryUpdateMode.REQUIREMENT_CHANGE,
                sourceChangeCount = 0,
            ),
        )
        summaryDao.upsertState(
            MemorySummaryStateEntity(
                assistantId = assistantId,
                activeVersionId = versionId,
                requiresFullUpdate = currentState?.requiresFullUpdate ?: false,
                revision = (currentState?.revision ?: 0) + 1,
            ),
        )
        val staleIds = memorySummaryVersionIdsToPrune(
            versionsNewestFirst = summaryDao.getVersions(assistantId),
            activeVersionId = versionId,
        )
        if (staleIds.isNotEmpty()) summaryDao.deleteVersions(staleIds)
        return MemorySummaryRequirementChangePublishResult(
            operation = MemorySummaryVersionOperationResult.SUCCESS,
            versionId = versionId,
        )
    }

    suspend fun deleteVersion(
        assistantId: String,
        versionId: Long,
    ): MemorySummaryVersionOperationResult = deleteVersion(
        target = MemorySummaryTarget.Global(assistantId),
        versionId = versionId,
    )

    suspend fun deleteVersion(
        target: MemorySummaryTarget,
        versionId: Long,
    ): MemorySummaryVersionOperationResult {
        val storageKey = target.storageKey
        val result = database.withTransaction {
            val version = summaryDao.getVersion(storageKey, versionId)
                ?: return@withTransaction MemorySummaryVersionOperationResult.VERSION_NOT_FOUND
            val currentState = summaryDao.getState(storageKey)
            val isActive = currentState?.activeVersionId == version.id
            if (isActive) {
                val allVersions = summaryDao.getVersions(storageKey)
                val remaining = allVersions.filterNot { it.id == version.id }
                if (remaining.isNotEmpty()) {
                    val nextActive = remaining.first()
                    summaryDao.upsertState(
                        MemorySummaryStateEntity(
                            assistantId = storageKey,
                            activeVersionId = nextActive.id,
                            requiresFullUpdate = true,
                            revision = (currentState?.revision ?: 0) + 1,
                        )
                    )
                } else {
                    summaryDao.deleteStateOfAssistant(storageKey)
                }
            } else {
                currentState?.let { state ->
                    val activeVer = summaryDao.getActiveVersion(storageKey)
                    if (activeVer != null && version.generatedAt > activeVer.generatedAt) {
                        summaryDao.upsertState(
                            state.copy(
                                requiresFullUpdate = true,
                                revision = state.revision + 1,
                            )
                        )
                    }
                }
            }
            if (summaryDao.deleteVersion(storageKey, version.id) == 0) {
                MemorySummaryVersionOperationResult.VERSION_NOT_FOUND
            } else {
                resyncPendingChanges(target)
                MemorySummaryVersionOperationResult.SUCCESS
            }
        }
        if (result == MemorySummaryVersionOperationResult.SUCCESS) {
            scheduler.enqueueAutomatic(target)
        }
        return result
    }

    suspend fun deleteHistoryVersion(
        assistantId: String,
        versionId: Long,
    ): MemorySummaryVersionOperationResult = deleteVersion(assistantId, versionId)

    suspend fun deleteHistoryVersion(
        target: MemorySummaryTarget,
        versionId: Long,
    ): MemorySummaryVersionOperationResult = deleteVersion(target, versionId)

    suspend fun resyncPendingChanges(assistantId: String) =
        resyncPendingChanges(MemorySummaryTarget.Global(assistantId))

    suspend fun resyncPendingChanges(target: MemorySummaryTarget) {
        val storageKey = target.storageKey
        database.withTransaction {
            val activeVersion = summaryDao.getActiveVersion(storageKey)
            val cutoff = activeVersion?.generatedAt ?: 0L

            val existingChanges = summaryDao.getChanges(storageKey)
            val existingMap = existingChanges.associateBy { it.memoryType to it.memoryId }

            val memories = when (target) {
                is MemorySummaryTarget.Global -> memoryDao.getExposedMemorySyncMetadataOfAssistant(target.assistantId)
                is MemorySummaryTarget.Project -> memoryDao.getProjectMemorySyncMetadata(target.assistantId, target.projectId)
            }
            for (memory in memories) {
                val timestamp = memory.updatedAt ?: memory.createdAt
                if (timestamp > cutoff) {
                    val existing = existingMap[MemoryType.CORE to memory.id]
                    if (existing == null) {
                        val changeType = if (memory.createdAt > cutoff) {
                            MemorySummaryChangeType.ADDED
                        } else {
                            MemorySummaryChangeType.UPDATED
                        }
                        summaryDao.upsertChange(
                            MemorySummaryChangeEntity(
                                assistantId = storageKey,
                                memoryType = MemoryType.CORE,
                                memoryId = memory.id,
                                changeType = changeType,
                                changedAt = timestamp,
                                changeToken = UUID.randomUUID().toString(),
                            ),
                        )
                    }
                }
            }

            val episodes = when (target) {
                is MemorySummaryTarget.Global -> episodeDao.getExposedEpisodeSyncMetadataOfAssistant(target.assistantId)
                is MemorySummaryTarget.Project -> episodeDao.getProjectEpisodeSyncMetadata(target.assistantId, target.projectId)
            }
            for (episode in episodes) {
                val timestamp = episode.updatedAt ?: episode.endTime
                if (timestamp > cutoff) {
                    val existing = existingMap[MemoryType.EPISODIC to episode.id]
                    if (existing == null) {
                        val changeType = if (episode.endTime > cutoff) {
                            MemorySummaryChangeType.ADDED
                        } else {
                            MemorySummaryChangeType.UPDATED
                        }
                        summaryDao.upsertChange(
                            MemorySummaryChangeEntity(
                                assistantId = storageKey,
                                memoryType = MemoryType.EPISODIC,
                                memoryId = episode.id,
                                changeType = changeType,
                                changedAt = timestamp,
                                changeToken = UUID.randomUUID().toString(),
                            ),
                        )
                    }
                }
            }

            // Pending memory changes must NOT be deleted based on summary version timestamps.
            // They are preserved until a summary generation task confirms consumption via change tokens in publishVersion.
        }
    }

    suspend fun clearAllForAssistant(assistantId: String) {
        database.withTransaction {
            val projectPrefix = "project:$assistantId:%"
            // State must go first because it references summary versions.
            summaryDao.deleteStateOfAssistantAndProjects(assistantId, projectPrefix)
            summaryDao.deleteVersionsOfAssistantAndProjects(assistantId, projectPrefix)
            summaryDao.deleteChangesOfAssistantAndProjects(assistantId, projectPrefix)
            summaryDao.deleteRequirementsOfAssistantAndProjects(assistantId, projectPrefix)
        }
    }

    suspend fun clearAllForTarget(target: MemorySummaryTarget) {
        scheduler.cancelAllForTarget(target)
        clearAllForAssistant(target.storageKey)
    }

    fun requestManualUpdate(assistantId: String, options: MemorySummaryUpdateOptions): UUID =
        scheduler.enqueueManual(assistantId, options)

    suspend fun cancelManualUpdate(assistantId: String) {
        scheduler.cancelManual(assistantId)
    }

    suspend fun cancelManualUpdate(target: MemorySummaryTarget) {
        scheduler.cancelManual(target)
    }

    fun observeManualRunning(assistantId: String): Flow<Boolean> =
        scheduler.observeManualRunning(assistantId)

    fun observeManualRunning(target: MemorySummaryTarget): Flow<Boolean> =
        scheduler.observeManualRunning(target)

    fun observeWorkInfo(id: UUID): Flow<WorkInfo?> =
        scheduler.observeWorkInfo(id)

    suspend fun getUnfinishedManualWork(assistantId: String): WorkInfo? =
        scheduler.getUnfinishedManualWork(assistantId)

    suspend fun getUnfinishedManualWork(target: MemorySummaryTarget): WorkInfo? =
        scheduler.getUnfinishedManualWork(target)

    fun scheduleAutomaticCheck(assistantId: String) {
        scheduler.enqueueAutomatic(assistantId)
    }

    fun scheduleAutomaticCheck(target: MemorySummaryTarget) {
        scheduler.enqueueAutomatic(target)
    }

    fun shouldUseFullUpdate(
        activeVersion: MemorySummaryVersionEntity?,
        changes: List<MemorySummaryChangeEntity>,
        forceFull: Boolean,
        requiresFullUpdate: Boolean = false,
    ): Boolean = shouldUseFullMemorySummaryUpdate(
        activeVersion = activeVersion,
        changes = changes,
        forceFull = forceFull,
        requiresFullUpdate = requiresFullUpdate,
    )

    fun hasEnoughChanges(
        activeVersion: MemorySummaryVersionEntity?,
        pendingChanges: Int,
        currentMemoryCount: Int,
        threshold: Int,
        requiresFullUpdate: Boolean = false,
    ): Boolean {
        return hasEnoughMemorySummaryChanges(activeVersion, pendingChanges, currentMemoryCount, threshold, requiresFullUpdate)
    }

    fun requiredDelayMillis(lastSuccessAt: Long, intervalDays: Int, now: Long = System.currentTimeMillis()): Long =
        remainingMemorySummaryDelayMillis(lastSuccessAt, intervalDays, now)

    companion object {
        const val DAY_MILLIS = 24L * 60L * 60L * 1000L
        const val RECENT_REQUIREMENT_LIMIT = 10
    }
}
