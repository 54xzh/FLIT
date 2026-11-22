package me.rerere.rikkahub.ui.pages.mediacreation

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaGenerationModel
import me.rerere.mediagen.provider.MediaGenerationCapabilities
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.mediagen.provider.capabilities
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.files.MediaCreationFiles
import me.rerere.rikkahub.data.model.MediaCreationAsset
import me.rerere.rikkahub.data.model.MediaCreationAssetType
import me.rerere.rikkahub.data.model.MediaCreationDraft
import me.rerere.rikkahub.data.model.MediaCreationNode
import me.rerere.rikkahub.data.model.MediaCreationOutput
import me.rerere.rikkahub.data.model.MediaCreationParams
import me.rerere.rikkahub.data.model.MediaCreationRecord
import me.rerere.rikkahub.data.model.MediaCreationSession
import me.rerere.rikkahub.data.model.MediaCreationStatus
import me.rerere.rikkahub.data.model.canSubmit
import me.rerere.rikkahub.data.model.supportedBy
import me.rerere.rikkahub.data.model.withRequired
import me.rerere.rikkahub.data.repository.MediaCreationRepository
import me.rerere.rikkahub.service.MediaCreationService
import me.rerere.rikkahub.service.MediaCreationSubmission
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

private const val TAG = "MediaCreationVM"

/** 草稿选中的模型，以及它所属的提供商和适配器能力。 */
data class MediaCreationModelSelection(
    val provider: MediaGenerationProviderSetting,
    val model: MediaGenerationModel,
    val capabilities: MediaGenerationCapabilities,
)

/** 可以再次放进输入区的一项历史产出。 */
data class MediaCreationRecentOutput(
    val recordId: Uuid,
    val output: MediaCreationOutput,
)

/** 一次成功的提交：新记录落在时间线的第 [position] 项上。 */
data class MediaCreationSubmitted(
    val nodeId: Uuid,
    val position: Int,
)

sealed interface MediaCreationEvent {
    data class Error(val message: String) : MediaCreationEvent
    data object SessionGone : MediaCreationEvent
}

/** 一个媒体创作会话：它的时间线和输入区的草稿。 */
@OptIn(FlowPreview::class)
class MediaCreationVM(
    id: String,
    private val context: Application,
    private val settingsStore: SettingsStore,
    private val repository: MediaCreationRepository,
    private val service: MediaCreationService,
    private val appScope: AppScope,
) : ViewModel() {
    val sessionId: Uuid = Uuid.parse(id)

    private val draftState = MutableStateFlow<MediaCreationDraft?>(null)
    private var savedDraft: MediaCreationDraft? = null

    val promptState = TextFieldState()

    val settings = settingsStore.settingsFlow

    val draft: StateFlow<MediaCreationDraft> = draftState
        .map { it ?: MediaCreationDraft() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, MediaCreationDraft())

    val session: StateFlow<MediaCreationSession?> = repository.observeSession(sessionId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val nodes: Flow<PagingData<MediaCreationNode>> = repository.observeNodes(sessionId).cachedIn(viewModelScope)

    val selection: StateFlow<MediaCreationModelSelection?> =
        combine(settingsStore.settingsFlow, draft) { settings, draft ->
            settings.mediaGenerationProviders.findSelection(draft.modelId)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val recentOutputs: StateFlow<List<MediaCreationRecentOutput>> =
        repository.observeRecentSucceededRecords(RECENT_RECORD_LIMIT)
            .map { records ->
                records.flatMap { record -> record.outputs.map { MediaCreationRecentOutput(record.id, it) } }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _events = Channel<MediaCreationEvent>(Channel.BUFFERED)
    val events: Flow<MediaCreationEvent> = _events.receiveAsFlow()

    private val _submitted = MutableSharedFlow<MediaCreationSubmitted>(extraBufferCapacity = 1)
    val submitted: Flow<MediaCreationSubmitted> = _submitted.asSharedFlow()

    private val _selectedNodes = MutableStateFlow<Set<Uuid>?>(null)
    val selectedNodes: StateFlow<Set<Uuid>?> = _selectedNodes.asStateFlow()

    private var generateJob: Job? = null
    private val draftCopyMutex = Mutex()

    init {
        viewModelScope.launch { load() }
        viewModelScope.launch {
            repository.observeSession(sessionId).first { it == null }
            _events.send(MediaCreationEvent.SessionGone)
        }
        viewModelScope.launch {
            snapshotFlow { promptState.text.toString() }.collect { syncPrompt() }
        }
        viewModelScope.launch {
            draftState.filterNotNull().debounce(DRAFT_SAVE_DELAY).collect { save(it) }
        }
    }

    override fun onCleared() {
        syncPrompt()
        val draft = draftState.value
        if (draft != null && draft != savedDraft) {
            appScope.launch(Dispatchers.IO) { repository.saveDraft(sessionId, draft) }
        }
    }

    fun resolve(path: String): File = repository.resolve(path)

    fun rename(title: String) {
        viewModelScope.launch { repository.renameSession(sessionId, title.trim()) }
    }

    private suspend fun load() {
        val session = repository.getSession(sessionId) ?: return
        val providers = settingsStore.settingsFlow.first { !it.init }.mediaGenerationProviders
        val assets = withContext(Dispatchers.IO) {
            val existing = session.draft.assets.filter { repository.resolve(it.path).isFile }
            val referenced = existing.map { repository.resolve(it.path) }.toSet()
            repository.draftDir(session.id).listFiles()?.filterNot { it in referenced }?.forEach { it.delete() }
            existing
        }
        val modelId = session.draft.modelId?.takeIf { providers.findSelection(it) != null }
            ?: providers.firstNotNullOfOrNull { provider ->
                provider.models.firstOrNull { provider.capabilities(it.kind) != null }
            }?.id
        val editingNodeId = session.draft.editingNodeId?.takeIf { repository.hasNode(it) }
        savedDraft = session.draft
        draftState.value = session.draft.copy(modelId = modelId, assets = assets, editingNodeId = editingNodeId)
        promptState.setTextAndPlaceCursorAtEnd(session.draft.prompt)
    }

    private suspend fun save(draft: MediaCreationDraft) {
        if (draft == savedDraft) return
        repository.saveDraft(sessionId, draft)
        savedDraft = draft
    }

    // ---- 草稿 ----

    private fun syncPrompt() = updateDraft { it.copy(prompt = promptState.text.toString()) }

    fun updateParams(params: MediaCreationParams) = updateDraft { it.copy(params = params) }

    fun clearDraft() {
        promptState.clearText()
        updateDraft { it.copy(prompt = "", assets = emptyList(), editingNodeId = null) }
    }

    fun stopEditing() = updateDraft { it.copy(editingNodeId = null) }

    fun selectModel(provider: MediaGenerationProviderSetting, model: MediaGenerationModel) = updateDraft { draft ->
        val capabilities = provider.capabilities(model.kind) ?: return@updateDraft draft
        val previous = currentSelection(draft)
        val sameShape = previous != null &&
            previous.provider::class == provider::class &&
            previous.model.kind == model.kind
        draft.copy(
            modelId = model.id,
            params = if (sameShape) draft.params else MediaCreationParams(),
            assets = draft.assets.supportedBy(capabilities),
        )
    }

    fun importImages(uris: List<Uri>) {
        if (draftState.value == null || uris.isEmpty()) return
        viewModelScope.launch {
            val dir = repository.draftDir(sessionId)
            val files = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching {
                        MediaCreationFiles.importImage(context, uri, dir)
                    }.onFailure {
                        Log.e(TAG, "Failed to import $uri", it)
                    }.getOrNull()
                }
            }
            if (files.size < uris.size) {
                _events.send(
                    MediaCreationEvent.Error(
                        context.getString(R.string.media_creation_page_files_unreadable, uris.size - files.size)
                    )
                )
            }
            files.forEach {
                addAsset(MediaCreationAsset(repository.relativePath(it), MediaCreationAssetType.IMAGE, ImageRole.REFERENCE))
            }
        }
    }

    fun removeAsset(asset: MediaCreationAsset) = updateDraft { it.copy(assets = it.assets - asset) }

    fun useImage(output: MediaCreationOutput) {
        viewModelScope.launch {
            val copy = copyToDraft(output.path)
            if (copy == null) {
                _events.send(MediaCreationEvent.Error(context.getString(R.string.media_creation_page_asset_add_failed)))
                return@launch
            }
            addAsset(MediaCreationAsset(copy, MediaCreationAssetType.IMAGE, ImageRole.REFERENCE))
        }
    }

    private suspend fun copyToDraft(path: String): String? = draftCopyMutex.withLock {
        withContext(Dispatchers.IO) {
            val source = repository.resolve(path)
            val target = File(repository.draftDir(sessionId), "${source.parentFile?.name}_${source.name}")
            runCatching {
                target.parentFile?.mkdirs()
                if (!target.isFile) source.copyTo(target)
                repository.relativePath(target)
            }.onFailure {
                Log.e(TAG, "Failed to copy $path into the draft", it)
                target.delete()
            }.getOrNull()
        }
    }

    private fun addAsset(asset: MediaCreationAsset) = updateDraft { it.withAssets(it.assets + asset) }

    private fun MediaCreationDraft.withAssets(assets: List<MediaCreationAsset>): MediaCreationDraft {
        val capabilities = currentSelection(this)?.capabilities
        val supported = if (capabilities != null) assets.distinct().supportedBy(capabilities) else assets.distinct()
        return copy(assets = supported.takeLast(MAX_ASSETS))
    }

    private fun updateDraft(transform: (MediaCreationDraft) -> MediaCreationDraft) {
        val draft = draftState.value ?: return
        draftState.value = transform(draft)
    }

    private fun currentSelection(draft: MediaCreationDraft? = draftState.value): MediaCreationModelSelection? =
        settingsStore.settingsFlow.value.mediaGenerationProviders.findSelection(draft?.modelId)

    // ---- 生成 ----

    fun generate() {
        if (generateJob?.isActive == true) return
        syncPrompt()
        val submitted = draftState.value ?: return
        val selection = currentSelection(submitted)
        if (selection == null) {
            _events.trySend(
                MediaCreationEvent.Error(context.getString(R.string.media_creation_page_select_model_first))
            )
            return
        }
        if (!submitted.canSubmit(selection.capabilities)) return
        generateJob = submit(
            MediaCreationSubmission(
                sessionId = sessionId,
                nodeId = submitted.editingNodeId,
                provider = selection.provider,
                model = selection.model,
                prompt = submitted.prompt,
                params = submitted.params,
                assets = submitted.assets,
            ),
            selection.capabilities,
        ) {
            val untouched = promptState.text.toString() == submitted.prompt &&
                draftState.value?.assets == submitted.assets
            if (untouched) {
                clearDraft()
            } else {
                updateDraft {
                    if (it.editingNodeId == submitted.editingNodeId) it.copy(editingNodeId = null) else it
                }
            }
        }
    }

    fun rerun(record: MediaCreationRecord) {
        val provider = settingsStore.settingsFlow.value.mediaGenerationProviders.find { it.id == record.providerId }
        val capabilities = provider?.capabilities(record.kind)
        if (provider == null || capabilities == null) {
            _events.trySend(
                MediaCreationEvent.Error(
                    context.getString(R.string.media_creation_error_provider_deleted, record.providerName)
                )
            )
            return
        }
        submit(
            MediaCreationSubmission(
                sessionId = record.sessionId,
                nodeId = record.nodeId,
                provider = provider,
                model = MediaGenerationModel(modelId = record.modelId, kind = record.kind),
                prompt = record.prompt,
                params = record.params,
                assets = record.inputs,
            ),
            capabilities,
        )
    }

    private fun submit(
        submission: MediaCreationSubmission,
        capabilities: MediaGenerationCapabilities,
        onSubmitted: () -> Unit = {},
    ): Job {
        val defaults = submission.provider.presets().defaults
        val completed = submission.copy(params = submission.params.withRequired(capabilities, defaults))
        return viewModelScope.launch {
            try {
                val record = service.submit(completed)
                _submitted.tryEmit(MediaCreationSubmitted(record.nodeId, repository.getNodePosition(record.nodeId)))
                onSubmitted()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to submit", e)
                _events.send(
                    MediaCreationEvent.Error(e.message ?: context.getString(R.string.media_creation_page_submit_failed))
                )
            }
        }
    }

    fun editFrom(record: MediaCreationRecord) {
        updateDraft { draft ->
            val providers = settingsStore.settingsFlow.value.mediaGenerationProviders
            val model = providers.find { it.id == record.providerId }
                ?.models?.find { it.modelId == record.modelId && it.kind == record.kind }
            draft.copy(
                modelId = model?.id ?: draft.modelId,
                prompt = record.prompt,
                params = if (model != null) record.params else draft.params,
                editingNodeId = record.nodeId,
            ).withAssets(record.inputs)
        }
        promptState.setTextAndPlaceCursorAtEnd(record.prompt)
    }

    fun retry(record: MediaCreationRecord) {
        viewModelScope.launch { service.retry(record.id) }
    }

    fun cancel(record: MediaCreationRecord) {
        viewModelScope.launch { service.cancel(record.id) }
    }

    fun switchVersion(node: MediaCreationNode, offset: Int) {
        viewModelScope.launch { repository.switchVersion(node.id, offset) }
    }

    fun delete(record: MediaCreationRecord) {
        viewModelScope.launch {
            service.deleteRecord(record.id)
            val nodeRemoved = !repository.hasNode(record.nodeId)
            val recordDir = repository.relativePath(repository.recordDir(record.sessionId, record.id)) + File.separator
            updateDraft { draft ->
                draft.copy(
                    assets = draft.assets.filterNot { it.path.startsWith(recordDir) },
                    editingNodeId = draft.editingNodeId.takeUnless { nodeRemoved && it == record.nodeId },
                )
            }
        }
    }

    // ---- 多选 ----

    fun startSelection(nodeId: Uuid? = null) {
        _selectedNodes.update { selected -> (selected ?: emptySet()) + listOfNotNull(nodeId) }
    }

    fun endSelection() {
        _selectedNodes.value = null
    }

    fun toggleSelection(nodeId: Uuid) {
        _selectedNodes.update { selected ->
            selected?.let { if (nodeId in it) it - nodeId else it + nodeId }
        }
    }

    fun selectAll() {
        viewModelScope.launch {
            val all = repository.getSelectedRecordsOfSession(sessionId).map { it.nodeId }.toSet()
            _selectedNodes.update { selected -> selected?.let { all } }
        }
    }

    fun clearSelection() {
        _selectedNodes.update { selected -> selected?.let { emptySet() } }
    }

    suspend fun getSelectedOutputs(): List<MediaCreationOutput> {
        val selected = _selectedNodes.value.orEmpty()
        return repository.getSelectedRecordsOfSession(sessionId)
            .filter { it.nodeId in selected && it.status == MediaCreationStatus.SUCCEEDED }
            .flatMap { it.outputs }
    }

    fun deleteSelected() {
        val nodeIds = _selectedNodes.value?.takeIf { it.isNotEmpty() } ?: return
        _selectedNodes.value = null
        viewModelScope.launch {
            val records = service.deleteNodes(sessionId, nodeIds)
            val recordDirs = records.map { repository.relativePath(repository.recordDir(sessionId, it)) + File.separator }
            updateDraft { draft ->
                draft.copy(
                    assets = draft.assets.filterNot { asset -> recordDirs.any { asset.path.startsWith(it) } },
                    editingNodeId = draft.editingNodeId.takeUnless { it in nodeIds },
                )
            }
        }
    }

    companion object {
        private const val MAX_ASSETS = 16
        private const val RECENT_RECORD_LIMIT = 60
        private val DRAFT_SAVE_DELAY = 500.milliseconds
    }
}

private fun List<MediaGenerationProviderSetting>.findSelection(modelId: Uuid?): MediaCreationModelSelection? {
    if (modelId == null) return null
    forEach { provider ->
        val model = provider.models.find { it.id == modelId } ?: return@forEach
        val capabilities = provider.capabilities(model.kind) ?: return@forEach
        return MediaCreationModelSelection(provider, model, capabilities)
    }
    return null
}
