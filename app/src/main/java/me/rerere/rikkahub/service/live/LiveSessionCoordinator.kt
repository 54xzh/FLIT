package me.rerere.rikkahub.service.live

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.isGeminiLiveModel
import me.rerere.ai.provider.providers.google.live.GeminiLiveClient
import me.rerere.ai.provider.providers.google.live.GeminiLiveConfig
import me.rerere.ai.provider.providers.google.live.GeminiLiveConnectionState
import me.rerere.ai.provider.providers.google.live.GeminiLiveErrorCode
import me.rerere.ai.provider.providers.google.live.GeminiLiveEvent
import me.rerere.ai.provider.providers.google.live.GeminiLiveException
import me.rerere.ai.provider.providers.google.live.GeminiLiveProtocolCodec
import me.rerere.ai.provider.providers.google.live.GeminiLiveSession
import me.rerere.ai.provider.providers.google.live.GeminiLiveToolCall
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.transformers.PlaceholderTransformer
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.ai.transformers.TransformerContext
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.datastore.getEffectiveLiveModel
import me.rerere.rikkahub.data.datastore.getEffectiveLiveVoiceName
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.toMessageNode
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemorySummaryRepository
import me.rerere.rikkahub.data.repository.MemorySummaryTarget
import me.rerere.rikkahub.data.repository.ProjectRepository
import me.rerere.rikkahub.service.ChatService
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.uuid.Uuid

private const val TAG = "LiveSessionCoordinator"

/**
 * Thin persistence seam allowing [LiveSessionCoordinator] to read/save conversations
 * via [ChatService] in production and fakes in pure JVM unit tests.
 */
interface LiveConversationStore {
    suspend fun loadConversation(conversationId: Uuid): Conversation?

    suspend fun saveConversation(conversationId: Uuid, conversation: Conversation)

    fun acquireReference(conversationId: Uuid) {}

    fun releaseReference(conversationId: Uuid) {}

    suspend fun isTextGenerationActive(conversationId: Uuid): Boolean = false

    fun isTemporaryConversation(conversationId: Uuid): Boolean = false

    suspend fun recordDailyActivity() {}
}

/**
 * Default [LiveConversationStore] backed by [ChatService] and [ConversationRepository].
 *
 * Persists exclusively via [ChatService.saveConversation] so in-memory `ChatPage` flows,
 * temporary-chat rules, deletion guards, sharded write mutexes, and unloaded prefix nodes
 * remain completely consistent.
 */
class ChatServiceLiveConversationStore(
    private val chatService: ChatService,
    private val conversationRepo: ConversationRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LiveConversationStore {

    override suspend fun loadConversation(conversationId: Uuid): Conversation? {
        return chatService.ensureConversationLoaded(conversationId)
            ?: chatService.getConversationFlow(conversationId).value
    }

    override suspend fun saveConversation(conversationId: Uuid, conversation: Conversation) {
        chatService.saveConversation(conversationId, conversation)
    }

    override fun acquireReference(conversationId: Uuid) {
        chatService.addConversationReference(conversationId)
    }

    override fun releaseReference(conversationId: Uuid) {
        chatService.removeConversationReference(conversationId)
    }

    override suspend fun isTextGenerationActive(conversationId: Uuid): Boolean {
        return chatService.getGenerationJobStateFlow(conversationId).first()?.isActive == true
    }

    override fun isTemporaryConversation(conversationId: Uuid): Boolean {
        return chatService.isTemporaryConversation(conversationId)
    }

    override suspend fun recordDailyActivity() {
        withContext(ioDispatcher) {
            runCatching { conversationRepo.recordDailyActivity() }
                .onFailure { Log.w(TAG, "recordDailyActivity failed: ${it.message}") }
        }
    }
}

/**
 * Platform seam wrapping Android's microphone permission check and [LiveCallForegroundService]
 * so [LiveSessionCoordinator] stays 100% unit-testable on the JVM.
 */
interface LiveCallPlatformController {
    val actions: SharedFlow<LiveCallServiceAction>
    val networkAvailable: Flow<Unit> get() = emptyFlow()
    val audioRecoveryError: String get() = "Repeated live audio device failure"
    val interactionsProviderError: String get() = "Select a Gemini Developer API provider"
    val reconnectError: String get() = "Could not reconnect"

    fun hasRecordAudioPermission(): Boolean

    fun startForeground(
        conversationId: Uuid,
        status: LiveCallStatus,
        isMuted: Boolean,
    ): Boolean

    fun updateForeground(
        conversationId: Uuid,
        status: LiveCallStatus,
        isMuted: Boolean,
    )

    fun stopForeground()
}

/**
 * Android implementation backed by [LiveCallForegroundService] and localized string resources.
 */
class AndroidLiveCallPlatformController(
    context: Context,
) : LiveCallPlatformController {
    private val appContext = context.applicationContext

    override val audioRecoveryError: String get() = appContext.getString(R.string.live_call_audio_recovery_error)
    override val interactionsProviderError: String
        get() = appContext.getString(R.string.live_call_interactions_provider_required)
    override val reconnectError: String get() = appContext.getString(R.string.live_call_reconnect_error)

    override val networkAvailable: Flow<Unit> = callbackFlow {
        val manager = appContext.getSystemService(ConnectivityManager::class.java) ?: run {
            close()
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            Log.w("LiveNetwork", "Cannot monitor default network", e)
            close()
            return@callbackFlow
        }
        awaitClose { runCatching { manager.unregisterNetworkCallback(callback) } }
    }

    override val actions: SharedFlow<LiveCallServiceAction>
        get() = LiveCallForegroundService.actions

    override fun hasRecordAudioPermission(): Boolean {
        return LiveCallForegroundService.hasRecordAudioPermission(appContext)
    }

    override fun startForeground(
        conversationId: Uuid,
        status: LiveCallStatus,
        isMuted: Boolean,
    ): Boolean {
        return LiveCallForegroundService.start(
            context = appContext,
            title = appContext.getString(R.string.notification_live_call_title),
            content = resolveNotificationContent(status = status, isMuted = isMuted),
            isMuted = isMuted,
            muteActionLabel = appContext.getString(R.string.notification_live_call_mute),
            unmuteActionLabel = appContext.getString(R.string.notification_live_call_unmute),
            hangUpActionLabel = appContext.getString(R.string.notification_live_call_hang_up),
            channelName = appContext.getString(R.string.notification_channel_live_call),
            conversationId = conversationId.toString(),
        )
    }

    override fun updateForeground(
        conversationId: Uuid,
        status: LiveCallStatus,
        isMuted: Boolean,
    ) {
        LiveCallForegroundService.update(
            context = appContext,
            title = appContext.getString(R.string.notification_live_call_title),
            content = resolveNotificationContent(status = status, isMuted = isMuted),
            isMuted = isMuted,
            muteActionLabel = appContext.getString(R.string.notification_live_call_mute),
            unmuteActionLabel = appContext.getString(R.string.notification_live_call_unmute),
            hangUpActionLabel = appContext.getString(R.string.notification_live_call_hang_up),
            channelName = appContext.getString(R.string.notification_channel_live_call),
            conversationId = conversationId.toString(),
        )
    }

    override fun stopForeground() {
        LiveCallForegroundService.stop(appContext)
    }

    private fun resolveNotificationContent(status: LiveCallStatus, isMuted: Boolean): String {
        return when (status) {
            LiveCallStatus.Connecting -> appContext.getString(R.string.notification_live_call_connecting)
            LiveCallStatus.Reconnecting -> appContext.getString(R.string.notification_live_call_reconnecting)
            LiveCallStatus.Active -> if (isMuted) {
                appContext.getString(R.string.notification_live_call_muted)
            } else {
                appContext.getString(R.string.notification_live_call_connected)
            }
            else -> appContext.getString(R.string.notification_live_call_connected)
        }
    }
}

/**
 * Seam for loading auxiliary prompt context (project instructions, long-term memory summaries,
 * and placeholder/template rendering) on `Dispatchers.IO`, keeping [LiveSessionCoordinator]
 * 100% pure-JVM unit-testable.
 */
interface LivePromptContextProvider {
    suspend fun loadPromptContext(
        assistant: Assistant,
        model: Model,
        conversation: Conversation?,
        isTemporaryConversation: Boolean,
    ): LivePromptContext = LivePromptContext(isTemporaryConversation = isTemporaryConversation)

    companion object {
        val NoOp: LivePromptContextProvider = object : LivePromptContextProvider {}
    }
}

/**
 * Production [LivePromptContextProvider] backed by [ProjectRepository], [MemorySummaryRepository],
 * [PlaceholderTransformer], and [TemplateTransformer]. All repository lookups and template/placeholder
 * evaluations run explicitly on [ioDispatcher] (`Dispatchers.IO`), gracefully falling back to raw text
 * if rendering fails.
 */
class DefaultLivePromptContextProvider(
    context: Context,
    private val projectRepository: ProjectRepository,
    private val memorySummaryRepository: MemorySummaryRepository,
    private val templateTransformer: TemplateTransformer,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LivePromptContextProvider {
    private val appContext = context.applicationContext

    override suspend fun loadPromptContext(
        assistant: Assistant,
        model: Model,
        conversation: Conversation?,
        isTemporaryConversation: Boolean,
    ): LivePromptContext = withContext(ioDispatcher) {
        val project = conversation?.projectId?.let { projectId ->
            try {
                projectRepository.getProjectById(projectId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to load project $projectId for Live prompt: ${t.message}")
                null
            }
        }

        val canUseMemorySummary = !isTemporaryConversation && assistant.enableMemory
        val projectMemorySummary = if (
            canUseMemorySummary &&
            project != null &&
            project.enableMemorySummary
        ) {
            try {
                memorySummaryRepository.getActiveVersion(
                    MemorySummaryTarget.Project(
                        assistantId = assistant.id.toString(),
                        projectId = project.id.toString(),
                    )
                )?.content?.trim()?.takeIf { it.isNotEmpty() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to load project memory summary for Live prompt: ${t.message}")
                null
            }
        } else {
            null
        }

        val globalMemorySummary = if (
            canUseMemorySummary &&
            assistant.enableMemorySummary &&
            (project == null || project.readExternalMemory)
        ) {
            try {
                memorySummaryRepository.getActiveVersion(
                    MemorySummaryTarget.Global(assistant.id.toString())
                )?.content?.trim()?.takeIf { it.isNotEmpty() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to load global memory summary for Live prompt: ${t.message}")
                null
            }
        } else {
            null
        }

        val renderedAssistantSystemPrompt = renderPromptText(
            rawPrompt = assistant.systemPrompt,
            assistant = assistant,
            model = model,
            applyMessageTemplate = true,
        )
        val renderedProjectSystemPrompt = project?.systemPrompt?.let { rawProjectPrompt ->
            renderPromptText(
                rawPrompt = rawProjectPrompt,
                assistant = assistant,
                model = model,
                applyMessageTemplate = false,
            )
        }

        LivePromptContext(
            project = project,
            renderedAssistantSystemPrompt = renderedAssistantSystemPrompt,
            renderedProjectSystemPrompt = renderedProjectSystemPrompt,
            globalMemorySummary = globalMemorySummary,
            projectMemorySummary = projectMemorySummary,
            isTemporaryConversation = isTemporaryConversation,
        )
    }

    private suspend fun renderPromptText(
        rawPrompt: String,
        assistant: Assistant,
        model: Model,
        applyMessageTemplate: Boolean,
    ): String {
        if (rawPrompt.isBlank()) return rawPrompt

        val transformerCtx = TransformerContext(
            context = appContext,
            model = model,
            assistant = assistant,
        )

        var rendered = rawPrompt
        if (rendered.contains('{')) {
            rendered = try {
                val transformed = PlaceholderTransformer.transform(
                    ctx = transformerCtx,
                    messages = listOf(UIMessage.system(rendered)),
                )
                transformed.firstOrNull()?.parts
                    ?.filterIsInstance<UIMessagePart.Text>()
                    ?.firstOrNull()
                    ?.text
                    ?: rendered
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Placeholder rendering failed for Live prompt, using raw prompt: ${t.message}")
                rendered
            }
        }

        if (applyMessageTemplate && hasCustomMessageTemplate(assistant.messageTemplate)) {
            rendered = try {
                val transformed = templateTransformer.transform(
                    ctx = transformerCtx,
                    messages = listOf(UIMessage.system(rendered)),
                )
                transformed.firstOrNull()?.parts
                    ?.filterIsInstance<UIMessagePart.Text>()
                    ?.firstOrNull()
                    ?.text
                    ?: rendered
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Template rendering failed for Live prompt, using fallback prompt: ${t.message}")
                rendered
            }
        }

        return rendered
    }

    private fun hasCustomMessageTemplate(template: String): Boolean {
        val trimmed = template.trim()
        return trimmed.isNotEmpty() &&
            trimmed != "{{ message }}" &&
            trimmed != "{{message}}"
    }
}

/**
 * Orchestrates the end-to-end lifecycle of a Gemini Live real-time voice session:
 * - Resolves effective Google Live model, assistant system prompt, project prompt, memory summaries,
 *   session memories, context summary, and recent chat history.
 * - Coordinates [GeminiLiveClient] / [GeminiLiveSession], [LiveAudioEngine],
 *   [LiveCallForegroundService], and [ChatService] conversation persistence.
 * - Handles instant barge-in playback flush, live subtitles, immediate user-turn + finalized
 *   assistant-turn persistence, and optional Phase-2 [LiveVideoFrameSource] / [LiveToolBridge] hooks.
 */
class LiveSessionCoordinator(
    private val coordinatorScope: CoroutineScope,
    private val liveClient: GeminiLiveClient,
    private val audioEngine: LiveAudioEngine,
    private val conversationStore: LiveConversationStore,
    private val platformController: LiveCallPlatformController,
    private val settingsProvider: () -> Settings,
    private val promptContextProvider: LivePromptContextProvider = LivePromptContextProvider.NoOp,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
) {
    /**
     * Production Koin constructor wiring Android foreground service, [SettingsStore], [ChatService],
     * [ProjectRepository], [MemorySummaryRepository], and [TemplateTransformer].
     */
    constructor(
        context: Context,
        appScope: AppScope,
        liveClient: GeminiLiveClient,
        audioEngine: LiveAudioEngine,
        settingsStore: SettingsStore,
        chatService: ChatService,
        conversationRepo: ConversationRepository,
        projectRepository: ProjectRepository,
        memorySummaryRepository: MemorySummaryRepository,
        templateTransformer: TemplateTransformer,
    ) : this(
        coordinatorScope = appScope,
        liveClient = liveClient,
        audioEngine = audioEngine,
        conversationStore = ChatServiceLiveConversationStore(
            chatService = chatService,
            conversationRepo = conversationRepo,
        ),
        platformController = AndroidLiveCallPlatformController(context),
        settingsProvider = { settingsStore.settingsFlow.value },
        promptContextProvider = DefaultLivePromptContextProvider(
            context = context,
            projectRepository = projectRepository,
            memorySummaryRepository = memorySummaryRepository,
            templateTransformer = templateTransformer,
            ioDispatcher = Dispatchers.IO,
        ),
        ioDispatcher = Dispatchers.IO,
    )

    private data class PlaybackEnvelope(
        val generation: Long,
        val pcm24k: ByteArray,
    )

    private class ActiveLiveSession(
        val generation: Long,
        val conversationId: Uuid,
        val assistantId: Uuid,
        val modelId: Uuid,
        val liveSession: GeminiLiveSession,
        val videoFrameSource: LiveVideoFrameSource?,
        val toolBridge: LiveToolBridge?,
        val initialHistoryTurns: List<UIMessage>,
        cleanChineseSpaces: Boolean,
        val sessionScope: CoroutineScope,
    ) {
        val transcriptAggregator = LiveTranscriptAggregator(cleanChineseSpaces)
        val playbackChannel = Channel<PlaybackEnvelope>(
            capacity = LiveAudioConfig.DEFAULT_PLAYBACK_QUEUE_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        var history = initialHistoryTurns

        init {
            liveSession.updateRecoveryHistory(history)
        }

        val playbackGeneration = AtomicLong(0L)
        val hasCompletedInitialSetup = AtomicBoolean(false)
        val audioReadyDeferred = CompletableDeferred<Unit>()
        val persistenceChannel = Channel<List<FinalizedLiveTurn>>(capacity = Channel.UNLIMITED)
        @Volatile
        var persistenceWorkerJob: Job? = null
        val toolJobsLock = Any()
        val activeToolJobs = mutableMapOf<String, Job>()

        fun drainPlaybackChannel() {
            while (true) {
                if (playbackChannel.tryReceive().isFailure) break
            }
        }

        fun cancelAllToolJobs() {
            val jobsToCancel = synchronized(toolJobsLock) {
                val list = activeToolJobs.values.toList()
                activeToolJobs.clear()
                list
            }
            jobsToCancel.forEach { it.cancel() }
        }
    }

    private sealed interface ModelResolutionResult {
        data class Resolved(
            val model: Model,
            val provider: ProviderSetting.Google,
        ) : ModelResolutionResult

        data class Failed(val reason: String) : ModelResolutionResult
    }

    private val lifecycleMutex = Mutex()
    private val persistenceMutex = Mutex()
    private val generationCounter = AtomicLong(0L)

    @Volatile
    private var activeSession: ActiveLiveSession? = null

    private val _state = MutableStateFlow(LiveSessionState())
    val state: StateFlow<LiveSessionState> = _state.asStateFlow()

    /**
     * Starts a Gemini Live session bound to [conversationId].
     *
     * Validates microphone permission, active text-generation state, and Google Live model
     * configuration, then connects to Gemini Live, injects recent text history upon
     * `SetupComplete`, and starts full-duplex audio capture/playback.
     *
     * @return `true` if initial handshake succeeded and the call became active, `false` otherwise.
     */
    suspend fun startSession(
        conversationId: Uuid,
        assistantId: Uuid? = null,
        modelIdOverride: Uuid? = null,
        videoFrameSource: LiveVideoFrameSource? = null,
        toolBridge: LiveToolBridge? = null,
    ): Boolean {
        val active: ActiveLiveSession = lifecycleMutex.withLock {
            if (activeSession != null) {
                teardownSessionLocked(
                    targetStatus = LiveCallStatus.Idle,
                    errorMessage = null,
                    reason = "Replaced by new Live session",
                )
            }

            if (!platformController.hasRecordAudioPermission()) {
                _state.value = LiveSessionState(
                    status = LiveCallStatus.Error,
                    conversationId = conversationId,
                    assistantId = assistantId,
                    modelId = modelIdOverride,
                    errorMessage = "Microphone permission (RECORD_AUDIO) is required to start a Live voice call.",
                )
                return false
            }

            val textGenActive = runCatching {
                conversationStore.isTextGenerationActive(conversationId)
            }.getOrDefault(false)
            if (textGenActive) {
                _state.value = LiveSessionState(
                    status = LiveCallStatus.Error,
                    conversationId = conversationId,
                    assistantId = assistantId,
                    modelId = modelIdOverride,
                    errorMessage = "Please wait for the active text reply to finish before starting a Live call.",
                )
                return false
            }

            val settings = settingsProvider()
            conversationStore.acquireReference(conversationId)

            val conversation = try {
                withContext(ioDispatcher) {
                    conversationStore.loadConversation(conversationId)
                }
            } catch (ce: CancellationException) {
                conversationStore.releaseReference(conversationId)
                throw ce
            } catch (t: Throwable) {
                conversationStore.releaseReference(conversationId)
                _state.value = LiveSessionState(
                    status = LiveCallStatus.Error,
                    conversationId = conversationId,
                    assistantId = assistantId,
                    modelId = modelIdOverride,
                    errorMessage = "Failed to load conversation: ${t.message}",
                )
                return false
            }

            val assistant = assistantId?.let { settings.getAssistantById(it) }
                ?: conversation?.assistantId?.let { settings.getAssistantById(it) }
                ?: settings.getCurrentAssistant()

            val resolved = resolveLiveModelAndProvider(
                settings = settings,
                assistant = assistant,
                modelIdOverride = modelIdOverride,
            )
            if (resolved is ModelResolutionResult.Failed) {
                conversationStore.releaseReference(conversationId)
                _state.value = LiveSessionState(
                    status = LiveCallStatus.Error,
                    conversationId = conversationId,
                    assistantId = assistant.id,
                    modelId = modelIdOverride,
                    errorMessage = resolved.reason,
                )
                return false
            }
            val (model, googleProvider) = resolved as ModelResolutionResult.Resolved

            val customHeaders = (model.customHeaders + assistant.customHeaders)
                .distinctBy { it.name }
            val isTemporaryConversation = conversationStore.isTemporaryConversation(conversationId)
            val promptContext = try {
                withContext(ioDispatcher) {
                    promptContextProvider.loadPromptContext(
                        assistant = assistant,
                        model = model,
                        conversation = conversation,
                        isTemporaryConversation = isTemporaryConversation,
                    )
                }
            } catch (ce: CancellationException) {
                conversationStore.releaseReference(conversationId)
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to load Live prompt context, falling back to basic prompt: ${t.message}")
                LivePromptContext(isTemporaryConversation = isTemporaryConversation)
            }
            val config = GeminiLiveConfig(
                modelId = model.modelId,
                systemInstruction = LiveContextBridge.buildSystemInstruction(
                    assistant = assistant,
                    conversation = conversation,
                    promptContext = promptContext,
                    extraVoicePrompt = settings.liveVoicePrompt,
                ),
                responseModalities = listOf("AUDIO"),
                voiceName = settings.getEffectiveLiveVoiceName(assistant),
                enableInputTranscription = true,
                enableOutputTranscription = true,
                enableContextWindowCompression = true,
                enableSessionResumption = true,
                tools = toolBridge?.tools.orEmpty(),
                builtInTools = toolBridge?.builtInTools.orEmpty(),
                customHeaders = customHeaders,
                temperature = assistant.temperature,
            )

            val initialHistoryTurns = conversation?.let {
                LiveContextBridge.buildRecentHistoryTurns(it)
            }.orEmpty()

            val liveSession = liveClient.createSession(
                providerSetting = googleProvider,
                config = config,
            )
            val sessionScope = CoroutineScope(
                SupervisorJob(coordinatorScope.coroutineContext[Job]) + ioDispatcher
            )
            val created = ActiveLiveSession(
                generation = generationCounter.incrementAndGet(),
                conversationId = conversationId,
                assistantId = assistant.id,
                modelId = model.id,
                liveSession = liveSession,
                videoFrameSource = videoFrameSource,
                toolBridge = toolBridge,
                initialHistoryTurns = initialHistoryTurns,
                cleanChineseSpaces = liveSession.isDuplex && settings.duplexCleanChineseSpaces,
                sessionScope = sessionScope,
            )
            activeSession = created

            val audioSnapshot = audioEngine.state.value
            _state.value = LiveSessionState(
                status = LiveCallStatus.Connecting,
                conversationId = conversationId,
                assistantId = assistant.id,
                modelId = model.id,
                isMuted = audioSnapshot.isMuted,
                isSpeakerphoneOn = audioSnapshot.isSpeakerphoneOn,
                audioRoute = audioSnapshot.audioRoute,
                inputLevel = audioSnapshot.inputLevel,
                outputLevel = audioSnapshot.outputLevel,
            )

            runCatching {
                platformController.startForeground(
                    conversationId = conversationId,
                    status = LiveCallStatus.Connecting,
                    isMuted = audioSnapshot.isMuted,
                )
            }.onFailure {
                Log.w(TAG, "Failed to start LiveCallForegroundService: ${it.message}")
            }

            startSessionCollectors(created)
            created
        }

        return try {
            active.liveSession.connect()
            isCurrentSession(active)
        } catch (ce: CancellationException) {
            if (isCurrentSession(active)) {
                withContext(NonCancellable) {
                    teardownIfCurrent(
                        target = active,
                        targetStatus = LiveCallStatus.Idle,
                        errorMessage = null,
                        reason = "Start session cancelled",
                    )
                }
            }
            throw ce
        } catch (t: Throwable) {
            if (isCurrentSession(active)) {
                teardownIfCurrent(
                    target = active,
                    targetStatus = LiveCallStatus.Error,
                    errorMessage = connectionError(t),
                    reason = "Initial connection failed",
                )
            }
            false
        }
    }

    /**
     * Sends an ad-hoc user text message into the active Live session and records it in the conversation.
     */
    fun sendText(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        val active = activeSession ?: return false
        val sent = active.liveSession.sendText(trimmed)
        if (sent) {
            enqueueTurnPersistence(
                active = active,
                turns = listOf(
                    FinalizedLiveTurn(
                        role = MessageRole.USER,
                        text = trimmed,
                        interrupted = false,
                    )
                ),
            )
        }
        return sent
    }

    /**
     * Streams a single JPEG video frame into the active Live session.
     */
    fun sendVideoFrame(
        jpegBytes: ByteArray,
        mimeType: String = GeminiLiveProtocolCodec.DEFAULT_VIDEO_MIME_TYPE,
    ): Boolean {
        if (jpegBytes.isEmpty()) return false
        val active = activeSession ?: return false
        return active.liveSession.sendVideoFrame(jpegBytes, mimeType)
    }

    /**
     * Mutes or unmutes microphone capture. When transitioning to muted during an active call,
     * ends the input stream on turn-based models. Duplex keeps receiving silence.
     */
    fun setMuted(muted: Boolean) {
        val previousMuted = audioEngine.state.value.isMuted
        audioEngine.setMuted(muted)

        val active = activeSession
        val currentState = _state.value
        _state.update { it.copy(isMuted = muted) }

        if (active != null && isCurrentSession(active)) {
            if (!previousMuted && muted && currentState.status == LiveCallStatus.Active) {
                active.liveSession.sendAudioStreamEnd()
            }
            runCatching {
                platformController.updateForeground(
                    conversationId = active.conversationId,
                    status = _state.value.status,
                    isMuted = muted,
                )
            }
        }
    }

    fun toggleMute() {
        setMuted(!_state.value.isMuted)
    }

    fun setSpeakerphone(enabled: Boolean) {
        audioEngine.setSpeakerphone(enabled)
        _state.update { it.copy(isSpeakerphoneOn = enabled) }
    }

    fun toggleSpeakerphone() {
        setSpeakerphone(!_state.value.isSpeakerphoneOn)
    }

    /**
     * Gracefully terminates any active Live session, flushing pending transcriptions to
     * [ChatService], stopping audio capture/playback, and tearing down the foreground service.
     */
    suspend fun stopSession() {
        lifecycleMutex.withLock {
            teardownSessionLocked(
                targetStatus = LiveCallStatus.Idle,
                errorMessage = null,
                reason = "Client stopped Live session",
            )
        }
    }

    private fun startSessionCollectors(active: ActiveLiveSession) {
        // 0. Single-worker FIFO persistence pipeline (runs on coordinatorScope so sessionScope cancel never drops saves)
        active.persistenceWorkerJob = coordinatorScope.launch(ioDispatcher) {
            for (turns in active.persistenceChannel) {
                withContext(NonCancellable) {
                    runCatching {
                        persistTurns(
                            conversationId = active.conversationId,
                            modelId = active.modelId,
                            turns = turns,
                        )
                    }.onFailure {
                        Log.w(TAG, "Failed to persist Live turns: ${it.message}", it)
                    }
                }
            }
        }

        // 1. Sequential playback worker: waits until audio engine starts, then drains generation-tagged PCM chunks
        active.sessionScope.launch(ioDispatcher) {
            runCatching { active.audioReadyDeferred.await() }
                .onFailure { return@launch }
            val duplexBuffer = if (active.liveSession.isDuplex) DuplexPlaybackBuffer() else null
            for (envelope in active.playbackChannel) {
                if (!isCurrentSession(active)) break
                if (envelope.generation != active.playbackGeneration.get()) continue
                if (duplexBuffer?.shouldPlay(envelope.pcm24k, envelope.generation, System.nanoTime()) == false) continue
                runCatching {
                    audioEngine.enqueuePlaybackPcm(envelope.pcm24k)
                }.onFailure {
                    Log.w(TAG, "enqueuePlaybackPcm failed: ${it.message}")
                }
            }
        }

        // 2. Mirror audio engine telemetry & route into LiveSessionState
        active.sessionScope.launch(ioDispatcher, start = CoroutineStart.UNDISPATCHED) {
            audioEngine.state.collect { audioState ->
                if (!isCurrentSession(active)) return@collect
                val previousMuted = _state.value.isMuted
                _state.update { current ->
                    if (!isCurrentSession(active)) {
                        current
                    } else {
                        current.copy(
                            isMuted = audioState.isMuted,
                            isSpeakerphoneOn = audioState.isSpeakerphoneOn,
                            audioRoute = audioState.audioRoute,
                            inputLevel = audioState.inputLevel,
                            outputLevel = audioState.outputLevel,
                        )
                    }
                }
                if (previousMuted != audioState.isMuted) {
                    runCatching {
                        platformController.updateForeground(
                            conversationId = active.conversationId,
                            status = _state.value.status,
                            isMuted = audioState.isMuted,
                        )
                    }
                }
            }
        }

        active.sessionScope.launch(ioDispatcher) {
            platformController.networkAvailable.collect {
                if (isCurrentSession(active)) active.liveSession.onNetworkAvailable()
            }
        }

        // 3. Notification actions (Mute toggle & Hang up)
        active.sessionScope.launch(ioDispatcher, start = CoroutineStart.UNDISPATCHED) {
            platformController.actions.collect { action ->
                if (!isCurrentSession(active)) return@collect
                when (action) {
                    LiveCallServiceAction.TOGGLE_MUTE -> toggleMute()
                    LiveCallServiceAction.HANG_UP -> {
                        coordinatorScope.launch(ioDispatcher) {
                            stopSession()
                        }
                    }
                }
            }
        }

        // 4. Connection state machine (subscribed UNDISPATCHED before connect())
        active.sessionScope.launch(ioDispatcher, start = CoroutineStart.UNDISPATCHED) {
            active.liveSession.state.collect { connState ->
                if (!isCurrentSession(active)) return@collect
                handleConnectionState(active, connState)
            }
        }

        // 5. Server event stream (subscribed UNDISPATCHED before connect())
        active.sessionScope.launch(ioDispatcher, start = CoroutineStart.UNDISPATCHED) {
            active.liveSession.events.collect { event ->
                if (!isCurrentSession(active)) return@collect
                handleLiveEvent(active, event)
            }
        }
    }

    private fun connectionError(error: Throwable): String = when ((error as? GeminiLiveException)?.code) {
        GeminiLiveErrorCode.RECONNECT_EXHAUSTED -> platformController.reconnectError
        GeminiLiveErrorCode.LIVE_INTERACTIONS_PROVIDER_REQUIRED -> platformController.interactionsProviderError
        else -> error.message ?: "Gemini Live connection error"
    }

    private fun handleConnectionState(
        active: ActiveLiveSession,
        connState: GeminiLiveConnectionState,
    ) {
        when (connState) {
            is GeminiLiveConnectionState.Idle -> Unit

            is GeminiLiveConnectionState.Connecting,
            is GeminiLiveConnectionState.SetupPending -> {
                val current = _state.value
                if (current.status != LiveCallStatus.Reconnecting && current.status != LiveCallStatus.Ending) {
                    _state.update {
                        if (isCurrentSession(active)) it.copy(status = LiveCallStatus.Connecting) else it
                    }
                }
            }

            is GeminiLiveConnectionState.Ready -> {
                val now = clockMillis()
                _state.update { current ->
                    if (!isCurrentSession(active)) {
                        current
                    } else {
                        current.copy(
                            status = LiveCallStatus.Active,
                            errorMessage = null,
                            connectedAtMillis = current.connectedAtMillis ?: now,
                        )
                    }
                }
                runCatching {
                    platformController.updateForeground(
                        conversationId = active.conversationId,
                        status = LiveCallStatus.Active,
                        isMuted = _state.value.isMuted,
                    )
                }
            }

            is GeminiLiveConnectionState.Reconnecting -> {
                Log.i(TAG, "Live reconnect attempt=${connState.attempt}, reason=${connState.reason}, " +
                    "resumable=${active.liveSession.currentResumptionHandle != null}")
                _state.update { current ->
                    if (!isCurrentSession(active)) {
                        current
                    } else {
                        current.copy(status = LiveCallStatus.Reconnecting)
                    }
                }
                runCatching {
                    platformController.updateForeground(
                        conversationId = active.conversationId,
                        status = LiveCallStatus.Reconnecting,
                        isMuted = _state.value.isMuted,
                    )
                }
            }

            is GeminiLiveConnectionState.Error -> {
                coordinatorScope.launch(ioDispatcher) {
                    teardownIfCurrent(
                        target = active,
                        targetStatus = LiveCallStatus.Error,
                        errorMessage = connectionError(connState.error),
                        reason = "Connection error",
                    )
                }
            }

            is GeminiLiveConnectionState.Closed -> {
                coordinatorScope.launch(ioDispatcher) {
                    teardownIfCurrent(
                        target = active,
                        targetStatus = LiveCallStatus.Idle,
                        errorMessage = null,
                        reason = connState.reason ?: "Session closed",
                    )
                }
            }
        }
    }

    private fun handleLiveEvent(
        active: ActiveLiveSession,
        event: GeminiLiveEvent,
    ) {
        when (event) {
            is GeminiLiveEvent.SetupComplete -> {
                handleSetupComplete(active)
            }

            is GeminiLiveEvent.AudioChunk -> {
                if (!active.liveSession.usesLiveInteractions) commitPendingUserTurnIfNeeded(active)
                val gen = active.playbackGeneration.get()
                active.playbackChannel.trySend(
                    PlaybackEnvelope(generation = gen, pcm24k = event.pcmData)
                )
            }

            GeminiLiveEvent.SessionReplaced,
            GeminiLiveEvent.Interrupted -> {
                if (event == GeminiLiveEvent.SessionReplaced) {
                    active.cancelAllToolJobs()
                    val canResume = active.liveSession.currentResumptionHandle != null
                    _state.update { if (isCurrentSession(active)) it.copy(canResume = canResume) else it }
                    Log.i(TAG, "Live connected with recent history after session replacement")
                }
                // Immediate barge-in: advance generation, drop queued audio, flush AudioTrack
                active.playbackGeneration.incrementAndGet()
                active.drainPlaybackChannel()
                audioEngine.flushPlayback()

                val finalizedTurns = if (event == GeminiLiveEvent.Interrupted && active.liveSession.usesLiveInteractions) {
                    active.transcriptAggregator.interruptModelTranscripts()
                } else {
                    active.transcriptAggregator.onInterrupted()
                }
                updateLiveSubtitles(active)
                enqueueTurnPersistence(active, finalizedTurns)
            }

            is GeminiLiveEvent.Transcript -> {
                val turns = active.transcriptAggregator.onTranscript(event)
                updateLiveSubtitles(active)
                enqueueTurnPersistence(active, turns)
            }

            is GeminiLiveEvent.InputTranscription -> {
                active.transcriptAggregator.onInputTranscription(event.text, event.finished)
                updateLiveSubtitles(active)
            }

            is GeminiLiveEvent.OutputTranscription -> {
                commitPendingUserTurnIfNeeded(active, refreshSubtitles = false)
                active.transcriptAggregator.onOutputTranscription(event.text, event.finished)
                updateLiveSubtitles(active)
            }

            is GeminiLiveEvent.TextDelta -> {
                if (!event.isThought) {
                    if (event.text.isNotBlank()) {
                        commitPendingUserTurnIfNeeded(active, refreshSubtitles = false)
                    }
                    active.transcriptAggregator.onTextDeltaFallback(event.text)
                    updateLiveSubtitles(active)
                }
            }

            is GeminiLiveEvent.TurnComplete -> {
                // Interactions transcripts finish independently, even across an idle status update.
                if (active.liveSession.usesLiveInteractions) return
                val finalizedTurns = active.transcriptAggregator.onTurnComplete()
                updateLiveSubtitles(active)
                enqueueTurnPersistence(active, finalizedTurns)
            }

            is GeminiLiveEvent.SessionResumptionUpdate -> {
                val canResume = event.resumable && !event.newHandle.isNullOrBlank()
                _state.update { current ->
                    if (isCurrentSession(active)) current.copy(canResume = canResume) else current
                }
            }

            is GeminiLiveEvent.ToolCallRequested -> {
                handleToolCalls(active, event.calls)
            }

            is GeminiLiveEvent.ToolCallCancelled -> {
                cancelToolCalls(active, event.ids)
            }

            GeminiLiveEvent.Completed,
            is GeminiLiveEvent.GenerationComplete,
            is GeminiLiveEvent.GoAway,
            is GeminiLiveEvent.UsageMetadata -> Unit

            is GeminiLiveEvent.Error -> {
                Log.w(TAG, "GeminiLiveEvent.Error: ${event.error.message}", event.error)
            }
        }
    }

    private fun handleSetupComplete(active: ActiveLiveSession) {
        val isInitialSetup = active.hasCompletedInitialSetup.compareAndSet(false, true)
        if (isInitialSetup && !active.liveSession.usesLiveInteractions && active.initialHistoryTurns.isNotEmpty()) {
            val injected = active.liveSession.sendHistoryTurns(
                messages = active.initialHistoryTurns,
                turnComplete = false,
            )
            if (!injected) {
                Log.w(TAG, "Failed to inject ${active.initialHistoryTurns.size} initial history turns")
            }
        }

        // One owner for hardware recovery, independent of socket reconnects.
        if (isInitialSetup) {
            active.sessionScope.launch(ioDispatcher) {
                try {
                    var failures = 0
                    while (isCurrentSession(active)) {
                        val startedAt = System.nanoTime()
                        try {
                            lifecycleMutex.withLock {
                                if (!isCurrentSession(active)) return@launch
                                audioEngine.start { pcm16k ->
                                    if (isCurrentSession(active)) active.liveSession.sendAudio(pcm16k)
                                }
                            }
                            active.audioReadyDeferred.complete(Unit)
                            audioEngine.state.first { !it.isRunning }
                            if (!isCurrentSession(active)) return@launch
                            if (System.nanoTime() - startedAt >= 30_000_000_000L) failures = 0
                        } catch (e: LiveAudioInitializationException) {
                            if (failures == 0) throw e
                            Log.w(TAG, "Live audio device still unavailable", e)
                        }
                        if (++failures > 3) {
                            throw LiveAudioInitializationException(platformController.audioRecoveryError)
                        }
                        Log.w(TAG, "Live audio stopped unexpectedly, restarting (attempt=$failures)")
                        active.playbackGeneration.incrementAndGet()
                        active.drainPlaybackChannel()
                        delay(200L * failures)
                    }
                } catch (ce: CancellationException) {
                    active.audioReadyDeferred.cancel(ce)
                    throw ce
                } catch (t: Throwable) {
                    active.audioReadyDeferred.completeExceptionally(t)
                    Log.e(TAG, "Failed to start LiveAudioEngine: ${t.message}", t)
                    if (isCurrentSession(active)) {
                        coordinatorScope.launch(ioDispatcher) {
                            teardownIfCurrent(
                                target = active,
                                targetStatus = LiveCallStatus.Error,
                                errorMessage = t.message ?: "Failed to start audio engine",
                                reason = "Audio engine startup failed",
                            )
                        }
                    }
                }
            }
        }

        // Start optional Phase-2 video frame source on initial setup
        val videoSource = active.videoFrameSource
        if (isInitialSetup && videoSource != null) {
            active.sessionScope.launch(ioDispatcher) {
                try {
                    videoSource.start()
                    videoSource.frames.collect { frame ->
                        if (!isCurrentSession(active)) return@collect
                        if (frame.jpegBytes.isNotEmpty()) {
                            active.liveSession.sendVideoFrame(frame.jpegBytes, frame.mimeType)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "LiveVideoFrameSource stopped with error: ${t.message}", t)
                }
            }
        }
    }

    private fun handleToolCalls(
        active: ActiveLiveSession,
        calls: List<GeminiLiveToolCall>,
    ) {
        val bridge = active.toolBridge
        if (bridge == null) {
            Log.i(TAG, "Ignoring ${calls.size} Live tool call(s); no LiveToolBridge attached")
            return
        }

        val callIds = calls.map { it.id }.filter { it.isNotBlank() }
        val job = active.sessionScope.launch(ioDispatcher) {
            try {
                val responses = bridge.executeToolCalls(calls)
                if (isCurrentSession(active) && responses.isNotEmpty()) {
                    active.liveSession.sendToolResponses(responses)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "LiveToolBridge execution failed: ${t.message}", t)
            } finally {
                synchronized(active.toolJobsLock) {
                    callIds.forEach { active.activeToolJobs.remove(it) }
                }
            }
        }

        if (callIds.isNotEmpty()) {
            synchronized(active.toolJobsLock) {
                callIds.forEach { active.activeToolJobs[it] = job }
            }
        }
    }

    private fun cancelToolCalls(
        active: ActiveLiveSession,
        ids: List<String>,
    ) {
        val jobsToCancel = synchronized(active.toolJobsLock) {
            ids.mapNotNull { id -> active.activeToolJobs.remove(id) }
        }
        jobsToCancel.forEach { it.cancel() }
        runCatching { active.toolBridge?.onToolCallsCancelled(ids) }
    }

    private fun commitPendingUserTurnIfNeeded(
        active: ActiveLiveSession,
        refreshSubtitles: Boolean = true,
    ) {
        val pendingUserTurn = active.transcriptAggregator.finalizePendingUserTurn() ?: return
        if (refreshSubtitles) {
            updateLiveSubtitles(active)
        }
        enqueueTurnPersistence(active, listOf(pendingUserTurn))
    }

    private fun updateLiveSubtitles(active: ActiveLiveSession) {
        val snap = active.transcriptAggregator.snapshot()
        _state.update { current ->
            if (!isCurrentSession(active)) {
                current
            } else {
                current.copy(
                    liveUserTranscript = snap.liveUserTranscript,
                    liveAssistantTranscript = snap.liveAssistantTranscript,
                )
            }
        }
    }

    private fun enqueueTurnPersistence(
        active: ActiveLiveSession,
        turns: List<FinalizedLiveTurn>,
    ) {
        if (turns.isEmpty()) return
        val messages = turns.map { turn ->
            UIMessage(role = turn.role, parts = listOf(UIMessagePart.Text(turn.text)))
        }
        active.history = LiveContextBridge.limitHistory(active.history + messages)
        active.liveSession.updateRecoveryHistory(active.history)
        val result = active.persistenceChannel.trySend(turns)
        if (result.isFailure) {
            Log.w(TAG, "Persistence channel already closed; dropping ${turns.size} late turn(s)")
        }
    }

    private suspend fun persistTurns(
        conversationId: Uuid,
        modelId: Uuid,
        turns: List<FinalizedLiveTurn>,
    ) {
        if (turns.isEmpty()) return
        persistenceMutex.withLock {
            withContext(ioDispatcher) {
                val current = conversationStore.loadConversation(conversationId)
                    ?: return@withContext

                val appendedNodes = ArrayList<MessageNode>(turns.size)
                var firstUserText: String? = null
                var hasUserTurn = false

                for (turn in turns) {
                    val cleaned = turn.text.trim()
                    if (cleaned.isEmpty()) continue
                    val message = when (turn.role) {
                        MessageRole.USER -> {
                            hasUserTurn = true
                            if (firstUserText == null) {
                                firstUserText = cleaned
                            }
                            UIMessage(
                                role = MessageRole.USER,
                                parts = listOf(UIMessagePart.Text(cleaned)),
                            )
                        }

                        MessageRole.ASSISTANT -> {
                            UIMessage(
                                role = MessageRole.ASSISTANT,
                                parts = listOf(UIMessagePart.Text(cleaned)),
                                modelId = modelId,
                            )
                        }

                        else -> continue
                    }
                    appendedNodes.add(message.toMessageNode())
                }

                if (appendedNodes.isEmpty()) return@withContext

                val updatedTitle = if (current.title.isBlank() && firstUserText != null) {
                    LiveContextBridge.buildFallbackTitle(firstUserText)
                } else {
                    current.title
                }
                val updated = current.copy(
                    title = updatedTitle,
                    messageNodes = current.messageNodes + appendedNodes,
                    updateAt = Instant.now(),
                )
                conversationStore.saveConversation(conversationId, updated)
                if (hasUserTurn) {
                    runCatching { conversationStore.recordDailyActivity() }
                }
            }
        }
    }

    private suspend fun teardownIfCurrent(
        target: ActiveLiveSession,
        targetStatus: LiveCallStatus,
        errorMessage: String?,
        reason: String,
    ) {
        lifecycleMutex.withLock {
            if (activeSession !== target) return
            teardownSessionLocked(
                targetStatus = targetStatus,
                errorMessage = errorMessage,
                reason = reason,
            )
        }
    }

    private suspend fun teardownSessionLocked(
        targetStatus: LiveCallStatus,
        errorMessage: String?,
        reason: String,
    ) {
        val active = activeSession
        if (active == null) {
            if (targetStatus == LiveCallStatus.Idle) {
                _state.value = LiveSessionState(status = LiveCallStatus.Idle)
            }
            return
        }

        // Detach immediately so stale callbacks see isCurrentSession(active) == false
        activeSession = null

        _state.update { it.copy(status = LiveCallStatus.Ending) }

        active.playbackGeneration.incrementAndGet()
        active.drainPlaybackChannel()
        active.playbackChannel.close()

        runCatching { audioEngine.flushPlayback() }
        runCatching { audioEngine.stop() }
        runCatching {
            withContext(NonCancellable) {
                active.videoFrameSource?.stop()
            }
        }
        active.cancelAllToolJobs()
        runCatching { active.liveSession.close(reason = reason) }
        active.sessionScope.cancel()

        // Enqueue any trailing utterance into the FIFO persistence channel, close it, and wait for drain
        withContext(NonCancellable) {
            val trailingTurns = active.transcriptAggregator.flushAll()
            if (trailingTurns.isNotEmpty()) {
                active.persistenceChannel.trySend(trailingTurns)
            }
            active.persistenceChannel.close()
            runCatching { active.persistenceWorkerJob?.join() }
        }

        runCatching { platformController.stopForeground() }
        runCatching { conversationStore.releaseReference(active.conversationId) }

        _state.value = if (targetStatus == LiveCallStatus.Error) {
            LiveSessionState(
                status = LiveCallStatus.Error,
                conversationId = active.conversationId,
                assistantId = active.assistantId,
                modelId = active.modelId,
                errorMessage = errorMessage ?: "Live voice session failed",
            )
        } else {
            LiveSessionState(status = LiveCallStatus.Idle)
        }
    }

    private fun resolveLiveModelAndProvider(
        settings: Settings,
        assistant: Assistant,
        modelIdOverride: Uuid?,
    ): ModelResolutionResult {
        if (modelIdOverride != null) {
            val overrideModel = settings.findModelById(modelIdOverride)
                ?: return ModelResolutionResult.Failed("Selected Live model was not found in settings.")
            val provider = overrideModel.findProvider(settings.providers, checkOverwrite = true)
            return if (provider is ProviderSetting.Google) {
                ModelResolutionResult.Resolved(overrideModel, provider)
            } else {
                ModelResolutionResult.Failed("Gemini Live requires a model under a Google provider.")
            }
        }

        val configuredModel = settings.getEffectiveLiveModel(assistant)
        if (configuredModel != null) {
            val provider = configuredModel.findProvider(settings.providers, checkOverwrite = true)
            return if (provider is ProviderSetting.Google) {
                ModelResolutionResult.Resolved(configuredModel, provider)
            } else {
                ModelResolutionResult.Failed("Configured Live model must belong to a Google provider.")
            }
        }

        // Fallback to first enabled Google Live model
        for (provider in settings.providers) {
            if (!provider.enabled || provider !is ProviderSetting.Google) continue
            val liveModel = provider.models.firstOrNull {
                it.type == ModelType.LIVE || it.isGeminiLiveModel()
            } ?: continue
            val effectiveProvider = liveModel.findProvider(settings.providers, checkOverwrite = true)
            if (effectiveProvider is ProviderSetting.Google) {
                return ModelResolutionResult.Resolved(liveModel, effectiveProvider)
            }
        }

        return ModelResolutionResult.Failed(
            "No Gemini Live model is configured. Please add or select a Google Live model first."
        )
    }

    private fun isCurrentSession(candidate: ActiveLiveSession): Boolean {
        return activeSession === candidate
    }
}
