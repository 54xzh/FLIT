package me.rerere.rikkahub.service.live

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.google.live.GeminiLiveClient
import me.rerere.ai.provider.providers.google.live.GeminiLiveToolCall
import me.rerere.ai.provider.providers.google.live.GeminiLiveToolResponse
import me.rerere.ai.provider.providers.google.live.LiveWebSocketConnection
import me.rerere.ai.provider.providers.google.live.LiveWebSocketListener
import me.rerere.ai.provider.providers.google.live.LiveWebSocketTransport
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.prompts.DEFAULT_LIVE_VOICE_PROMPT
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getEffectiveLiveModel
import me.rerere.rikkahub.data.datastore.sanitize
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.Project
import me.rerere.rikkahub.data.model.SessionMemory
import me.rerere.rikkahub.data.model.SessionMemoryPlacement
import me.rerere.rikkahub.data.model.toMessageNode
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid

class LiveSessionCoordinatorTest {

    private val jsonParser = Json { ignoreUnknownKeys = true }

    private class FakeWebSocketConnection(
        val url: String,
        val headers: Map<String, String>,
        val listener: LiveWebSocketListener,
    ) : LiveWebSocketConnection {
        val sentFrames = CopyOnWriteArrayList<String>()
        @Volatile var closed = false
        @Volatile var cancelled = false

        override fun send(text: String): Boolean {
            if (closed || cancelled) return false
            sentFrames += text
            return true
        }

        override fun close(code: Int, reason: String?): Boolean {
            closed = true
            return true
        }

        override fun cancel() {
            cancelled = true
        }

        fun simulateOpen() = listener.onOpen(this)
        fun simulateMessage(text: String) = listener.onTextMessage(this, text)
    }

    private class FakeTransport : LiveWebSocketTransport {
        val connections = CopyOnWriteArrayList<FakeWebSocketConnection>()

        override fun connect(
            url: String,
            headers: Map<String, String>,
            listener: LiveWebSocketListener,
        ): LiveWebSocketConnection {
            val connection = FakeWebSocketConnection(url, headers, listener)
            connections += connection
            connection.simulateOpen()
            return connection
        }
    }

    private class FakeAudioEngine : LiveAudioEngine {
        override val config: LiveAudioConfig = LiveAudioConfig.Default

        private val _state = MutableStateFlow(LiveAudioEngineState())
        override val state: StateFlow<LiveAudioEngineState> = _state.asStateFlow()

        @Volatile
        private var captureCallback: (suspend (ByteArray) -> Unit)? = null

        val startedDeferred = CompletableDeferred<Unit>()
        val startCount = AtomicInteger(0)
        val stopCount = AtomicInteger(0)
        val flushCount = AtomicInteger(0)
        val enqueuedPlayback = CopyOnWriteArrayList<ByteArray>()
        @Volatile
        var startFailure: Throwable? = null

        override suspend fun start(onAudioCaptured: suspend (ByteArray) -> Unit) {
            startCount.incrementAndGet()
            startFailure?.let {
                startFailure = null
                throw it
            }
            captureCallback = onAudioCaptured
            _state.update { it.copy(isRunning = true) }
            startedDeferred.complete(Unit)
        }

        fun simulateHardwareFailure() {
            _state.update { it.copy(isRunning = false) }
        }

        suspend fun emitCapturedAudio(pcm16k: ByteArray) {
            captureCallback?.invoke(pcm16k)
        }

        override suspend fun enqueuePlaybackPcm(pcm24k: ByteArray): Boolean {
            enqueuedPlayback += pcm24k.copyOf()
            return true
        }

        override fun tryEnqueuePlaybackPcm(pcm24k: ByteArray): Boolean {
            enqueuedPlayback += pcm24k.copyOf()
            return true
        }

        override fun flushPlayback() {
            flushCount.incrementAndGet()
        }

        override fun setMuted(muted: Boolean) {
            _state.update { it.copy(isMuted = muted) }
        }

        override fun setSpeakerphone(enabled: Boolean) {
            _state.update {
                it.copy(
                    isSpeakerphoneOn = enabled,
                    audioRoute = if (enabled) LiveAudioRoute.SPEAKER else LiveAudioRoute.EARPIECE,
                )
            }
        }

        override fun stop() {
            stopCount.incrementAndGet()
            captureCallback = null
            _state.update { it.copy(isRunning = false, inputLevel = 0f, outputLevel = 0f) }
        }

        override fun release() {
            stop()
        }
    }

    private class FakeConversationStore(
        initialConversation: Conversation? = null,
        var textGenerationActive: Boolean = false,
        var temporaryConversation: Boolean = false,
    ) : LiveConversationStore {
        private val storeLock = Any()
        private val conversations = LinkedHashMap<Uuid, Conversation>()
        val acquiredReferences = CopyOnWriteArrayList<Uuid>()
        val releasedReferences = CopyOnWriteArrayList<Uuid>()
        val saveCount = AtomicInteger(0)
        val dailyActivityCount = AtomicInteger(0)

        init {
            if (initialConversation != null) {
                conversations[initialConversation.id] = initialConversation
            }
        }

        override suspend fun loadConversation(conversationId: Uuid): Conversation? = synchronized(storeLock) {
            conversations[conversationId]
        }

        override suspend fun saveConversation(conversationId: Uuid, conversation: Conversation) {
            synchronized(storeLock) {
                conversations[conversationId] = conversation
            }
            saveCount.incrementAndGet()
        }

        override fun acquireReference(conversationId: Uuid) {
            acquiredReferences += conversationId
        }

        override fun releaseReference(conversationId: Uuid) {
            releasedReferences += conversationId
        }

        override suspend fun isTextGenerationActive(conversationId: Uuid): Boolean {
            return textGenerationActive
        }

        override fun isTemporaryConversation(conversationId: Uuid): Boolean {
            return temporaryConversation
        }

        override suspend fun recordDailyActivity() {
            dailyActivityCount.incrementAndGet()
        }

        fun current(conversationId: Uuid): Conversation? = synchronized(storeLock) {
            conversations[conversationId]
        }
    }

    private class FakePlatformController(
        var permissionGranted: Boolean = true,
    ) : LiveCallPlatformController {
        private val _actions = MutableSharedFlow<LiveCallServiceAction>(extraBufferCapacity = 8)
        override val actions: SharedFlow<LiveCallServiceAction> = _actions.asSharedFlow()

        val startedStatuses = CopyOnWriteArrayList<LiveCallStatus>()
        val updatedStates = CopyOnWriteArrayList<Pair<LiveCallStatus, Boolean>>()
        val stopCount = AtomicInteger(0)

        override fun hasRecordAudioPermission(): Boolean = permissionGranted

        override fun startForeground(
            conversationId: Uuid,
            status: LiveCallStatus,
            isMuted: Boolean,
        ): Boolean {
            startedStatuses += status
            return true
        }

        override fun updateForeground(
            conversationId: Uuid,
            status: LiveCallStatus,
            isMuted: Boolean,
        ) {
            updatedStates += status to isMuted
        }

        override fun stopForeground() {
            stopCount.incrementAndGet()
        }

        fun emitAction(action: LiveCallServiceAction) {
            _actions.tryEmit(action)
        }
    }

    private suspend fun awaitCondition(
        timeoutMs: Long = 3_000L,
        predicate: () -> Boolean,
    ) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10)
            }
        }
    }

    private fun createTestFixture(
        conversation: Conversation,
        assistant: Assistant,
        liveModel: Model,
        googleProvider: ProviderSetting.Google,
        extraProviders: List<ProviderSetting> = emptyList(),
        permissionGranted: Boolean = true,
        textGenerationActive: Boolean = false,
        temporaryConversation: Boolean = false,
        promptContextProvider: LivePromptContextProvider = LivePromptContextProvider.NoOp,
        liveVoicePromptOverride: String? = null,
        duplexCleanChineseSpaces: Boolean? = null,
    ): Fixture {
        val transport = FakeTransport()
        val liveClient = GeminiLiveClient(
            baseHttpClient = OkHttpClient(),
            transportFactory = { transport },
            ioDispatcher = Dispatchers.Unconfined,
            handshakeTimeoutMillis = 5_000L,
            reconnectDelayMillis = { 0L },
        )
        val audioEngine = FakeAudioEngine()
        val store = FakeConversationStore(
            initialConversation = conversation,
            textGenerationActive = textGenerationActive,
            temporaryConversation = temporaryConversation,
        )
        val platform = FakePlatformController(permissionGranted = permissionGranted)
        val baseSettings = Settings(
            assistantId = assistant.id,
            assistants = listOf(assistant),
            providers = listOf(googleProvider) + extraProviders,
            liveModelId = liveModel.id,
            liveVoiceName = "Aoede",
        )
        val settings = baseSettings.copy(
            liveVoicePrompt = liveVoicePromptOverride ?: baseSettings.liveVoicePrompt,
            duplexCleanChineseSpaces = duplexCleanChineseSpaces ?: baseSettings.duplexCleanChineseSpaces,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val coordinator = LiveSessionCoordinator(
            coordinatorScope = scope,
            liveClient = liveClient,
            audioEngine = audioEngine,
            conversationStore = store,
            platformController = platform,
            settingsProvider = { settings },
            promptContextProvider = promptContextProvider,
            ioDispatcher = Dispatchers.Default,
            clockMillis = { 1_700_000_000_000L },
        )
        return Fixture(
            coordinator = coordinator,
            scope = scope,
            transport = transport,
            audioEngine = audioEngine,
            store = store,
            platform = platform,
        )
    }

    private data class Fixture(
        val coordinator: LiveSessionCoordinator,
        val scope: CoroutineScope,
        val transport: FakeTransport,
        val audioEngine: FakeAudioEngine,
        val store: FakeConversationStore,
        val platform: FakePlatformController,
    )

    @Test
    fun `only Duplex cleans Chinese spacing by default and the switch restores original spacing`() = runBlocking {
        suspend fun checkSpacing(modelId: String, enabled: Boolean?, expected: String) {
            val model = Model(modelId = modelId, type = ModelType.LIVE)
            val provider = ProviderSetting.Google(apiKey = "k1", models = listOf(model))
            val assistant = Assistant(id = Uuid.random(), name = "Voice")
            val conversation = Conversation(assistantId = assistant.id, messageNodes = emptyList())
            val fixture = createTestFixture(
                conversation, assistant, model, provider, duplexCleanChineseSpaces = enabled,
            )
            try {
                val start = async { fixture.coordinator.startSession(conversation.id) }
                awaitCondition { fixture.transport.connections.firstOrNull()?.sentFrames?.isNotEmpty() == true }
                val conn = fixture.transport.connections.single()
                conn.simulateMessage("""{"event_type":"interaction.created","interaction_id":"test"}""")
                assertTrue(start.await())
                conn.simulateMessage("""{"event_type":"output.transcript.start","transcript_id":"u","source":"user"}""")
                conn.simulateMessage("""{"event_type":"output.transcript.delta","transcript_id":"u","text":"你 好 Live 1"}""")
                awaitCondition { fixture.coordinator.state.value.liveUserTranscript == expected }
                conn.simulateMessage("""{"event_type":"output.transcript.stop","transcript_id":"u"}""")
                awaitCondition { fixture.store.current(conversation.id)?.currentMessages?.size == 1 }
                val message = requireNotNull(fixture.store.current(conversation.id)).currentMessages.single()
                assertEquals(expected, (message.parts.single() as UIMessagePart.Text).text)
            } finally {
                fixture.coordinator.stopSession()
                fixture.scope.cancel()
            }
        }
        checkSpacing("gemini-live-duplex-1", null, "你好 Live 1")
        checkSpacing("gemini-live-duplex-1", false, "你 好 Live 1")
        checkSpacing("gemini-live-1", true, "你 好 Live 1")
    }

    @Test
    fun `Duplex seeds history once keeps muted audio silent and preserves overlapping turns`() = runBlocking {
        val model = Model(modelId = "gemini-live-duplex-1", type = ModelType.LIVE)
        val provider = ProviderSetting.Google(apiKey = "k1", models = listOf(model))
        val assistant = Assistant(id = Uuid.random(), name = "Voice")
        val conversation = Conversation(
            id = Uuid.random(),
            assistantId = assistant.id,
            messageNodes = listOf(UIMessage.user("Earlier").toMessageNode()),
        )
        val fixture = createTestFixture(conversation, assistant, model, provider)
        try {
            val start = async { fixture.coordinator.startSession(conversation.id) }
            awaitCondition { fixture.transport.connections.firstOrNull()?.sentFrames?.isNotEmpty() == true }
            val conn = fixture.transport.connections.single()
            val create = jsonParser.parseToJsonElement(conn.sentFrames.single()) as JsonObject
            assertEquals(JsonPrimitive("silent"), create["input_mode"])
            assertTrue(create["input"].toString().contains("Earlier"))
            conn.simulateMessage("""{"event_type":"interaction.created","interaction_id":"test"}""")
            assertTrue(start.await())
            withTimeout(3000) { fixture.audioEngine.startedDeferred.await() }
            fixture.coordinator.setMuted(true)
            assertFalse(fixture.coordinator.sendText("unsupported"))
            val count = conn.sentFrames.size
            awaitCondition { conn.sentFrames.size > count }
            val frame = jsonParser.parseToJsonElement(conn.sentFrames.last()) as JsonObject
            assertEquals(JsonPrimitive("input.audio.append"), frame["event_type"])
            assertEquals(JsonPrimitive(Base64.getEncoder().encodeToString(ByteArray(3200))), frame["data"])
            assertFalse(conn.sentFrames.any { it.contains("clientContent") || it.contains("input.audio.stop") })

            conn.simulateMessage("""{"event_type":"output.transcript.start","transcript_id":"a","source":"user"}""")
            conn.simulateMessage("""{"event_type":"output.transcript.delta","transcript_id":"a","text":"bad","transcription_type":"interim"}""")
            awaitCondition { fixture.coordinator.state.value.liveUserTranscript == "bad" }
            val userDraft = fixture.coordinator.state.value.transcriptDrafts.single()
            assertEquals(0, fixture.store.saveCount.get())
            conn.simulateMessage("""{"event_type":"output.transcript.delta","transcript_id":"a","text":"Hello"}""")
            conn.simulateMessage("""{"event_type":"output.audio.append","data":"AQI="}""")
            conn.simulateMessage("""{"event_type":"output.transcript.start","transcript_id":"b","source":"model"}""")
            conn.simulateMessage("""{"event_type":"output.transcript.delta","transcript_id":"b","text":"Hi"}""")
            awaitCondition {
                val state = fixture.coordinator.state.value
                state.liveUserTranscript == "Hello" && state.liveAssistantTranscript == "Hi"
            }
            val drafts = fixture.coordinator.state.value.transcriptDrafts
            assertEquals(userDraft.id, drafts.first().id)
            assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), drafts.map { it.role })
            conn.simulateMessage("""{"event_type":"output.transcript.stop","transcript_id":"b"}""")
            conn.simulateMessage("""{"event_type":"output.transcript.delta","transcript_id":"a","text":" there"}""")
            conn.simulateMessage("""{"event_type":"output.transcript.stop","transcript_id":"a"}""")
            awaitCondition { fixture.store.current(conversation.id)?.currentMessages?.size == 3 }
            fixture.coordinator.stopSession()
            val messages = requireNotNull(fixture.store.current(conversation.id)).currentMessages
            assertEquals(drafts.map { it.id }, messages.drop(1).map { it.id })
            assertEquals(listOf("Earlier", "Hello there", "Hi"), messages.map { (it.parts.single() as UIMessagePart.Text).text })
            assertEquals(MessageRole.ASSISTANT, messages.last().role)
            assertTrue(conn.sentFrames.last().contains("interaction.complete"))
        } finally {
            fixture.coordinator.stopSession()
            fixture.scope.cancel()
        }
    }

    @Test
    fun `full live lifecycle connects injects history streams audio handles barge-in and persists transcripts`() = runBlocking {
        val liveModel = Model(
            id = Uuid.random(),
            modelId = "gemini-4-live",
            displayName = "Gemini 4 Live",
            type = ModelType.LIVE,
            inputModalities = listOf(Modality.AUDIO),
            outputModalities = listOf(Modality.AUDIO),
        )
        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "test-api-key",
            models = listOf(liveModel),
        )
        val assistant = Assistant(
            id = Uuid.random(),
            name = "Voice Buddy",
            systemPrompt = "Be friendly and concise.",
            liveVoiceName = "Puck",
        )
        val conversationId = Uuid.random()
        val conversation = Conversation(
            id = conversationId,
            assistantId = assistant.id,
            title = "",
            messageNodes = listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Prior user context"))).toMessageNode(),
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("Prior assistant context"))).toMessageNode(),
            ),
        )

        val fixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
        )

        try {
            val startDeferred = async { fixture.coordinator.startSession(conversationId) }

            awaitCondition { fixture.transport.connections.isNotEmpty() }
            val conn = fixture.transport.connections.first()
            awaitCondition { conn.sentFrames.isNotEmpty() }

            // Verify setup frame has assistant system prompt and voiceName
            val setupRoot = jsonParser.parseToJsonElement(conn.sentFrames[0]) as JsonObject
            val setupObj = setupRoot["setup"] as JsonObject
            assertEquals("models/gemini-4-live", (setupObj["model"] as JsonPrimitive).contentOrNull)
            val voiceName = (((setupObj["generationConfig"] as JsonObject)["speechConfig"] as JsonObject)
                ["voiceConfig"] as JsonObject)["prebuiltVoiceConfig"]?.let {
                ((it as JsonObject)["voiceName"] as JsonPrimitive).contentOrNull
            }
            assertEquals("Puck", voiceName)

            // Complete handshake
            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())

            // Wait for audio engine startup and history injection
            withTimeout(3_000L) { fixture.audioEngine.startedDeferred.await() }
            awaitCondition {
                conn.sentFrames.any { it.contains("clientContent") }
            }
            assertEquals(LiveCallStatus.Active, fixture.coordinator.state.value.status)
            assertEquals(1_700_000_000_000L, fixture.coordinator.state.value.connectedAtMillis)

            val historyFrame = conn.sentFrames.first { it.contains("clientContent") }
            val historyObj = (jsonParser.parseToJsonElement(historyFrame) as JsonObject)["clientContent"] as JsonObject
            assertEquals(2, (historyObj["turns"] as JsonArray).size)
            assertEquals(false, (historyObj["turnComplete"] as JsonPrimitive).contentOrNull?.toBooleanStrictOrNull())

            // Outbound microphone audio is forwarded to Gemini Live
            val micChunk = byteArrayOf(10, 20, 30, 40)
            fixture.audioEngine.emitCapturedAudio(micChunk)
            awaitCondition { conn.sentFrames.any { it.contains("realtimeInput") && it.contains("audio") } }

            // Inbound audio chunk is forwarded to audioEngine playback
            val playbackChunk = byteArrayOf(1, 2, 3, 4, 5, 6)
            val base64Audio = Base64.getEncoder().encodeToString(playbackChunk)
            conn.simulateMessage(
                """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$base64Audio"}}]}}}"""
            )
            awaitCondition { fixture.audioEngine.enqueuedPlayback.isNotEmpty() }
            assertArrayEquals(playbackChunk, fixture.audioEngine.enqueuedPlayback.first())

            // Live transcriptions: user turn persists immediately when AI reply starts, then TurnComplete persists assistant turn only
            conn.simulateMessage("""{"serverContent":{"inputTranscription":{"text":"What's the weather?","finished":true}}}""")
            awaitCondition {
                fixture.coordinator.state.value.liveUserTranscript == "What's the weather?"
            }

            conn.simulateMessage("""{"serverContent":{"outputTranscription":{"text":"It is sunny today.","finished":false}}}""")
            awaitCondition {
                fixture.coordinator.state.value.liveUserTranscript == "" &&
                    fixture.coordinator.state.value.liveAssistantTranscript == "It is sunny today." &&
                    (fixture.store.current(conversationId)?.messageNodes?.size ?: 0) == 3
            }

            conn.simulateMessage("""{"serverContent":{"turnComplete":true}}""")
            awaitCondition {
                (fixture.store.current(conversationId)?.messageNodes?.size ?: 0) == 4
            }

            val afterTurn1 = fixture.store.current(conversationId)!!
            assertEquals("What's the weather?", afterTurn1.title)
            assertEquals(MessageRole.USER, afterTurn1.currentMessages[2].role)
            assertEquals("What's the weather?", (afterTurn1.currentMessages[2].parts[0] as UIMessagePart.Text).text)
            assertEquals(MessageRole.ASSISTANT, afterTurn1.currentMessages[3].role)
            assertEquals("It is sunny today.", (afterTurn1.currentMessages[3].parts[0] as UIMessagePart.Text).text)
            assertEquals(liveModel.id, afterTurn1.currentMessages[3].modelId)
            assertEquals(1, fixture.store.dailyActivityCount.get())

            // Barge-in / Interruption flushes playback immediately and persists partial spoken text
            val flushesBefore = fixture.audioEngine.flushCount.get()
            conn.simulateMessage("""{"serverContent":{"inputTranscription":{"text":"Explain quantum physics"}}}""")
            conn.simulateMessage("""{"serverContent":{"outputTranscription":{"text":"Quantum mechanics starts with"}}}""")
            conn.simulateMessage("""{"serverContent":{"interrupted":true}}""")

            awaitCondition { fixture.audioEngine.flushCount.get() > flushesBefore }
            awaitCondition {
                (fixture.store.current(conversationId)?.messageNodes?.size ?: 0) == 6
            }
            val afterBargeIn = fixture.store.current(conversationId)!!
            assertEquals(
                "Quantum mechanics starts with",
                (afterBargeIn.currentMessages[5].parts[0] as UIMessagePart.Text).text,
            )

            fixture.audioEngine.startFailure = LiveAudioInitializationException("Device still busy")
            fixture.audioEngine.simulateHardwareFailure()
            awaitCondition { fixture.audioEngine.startCount.get() == 3 && fixture.audioEngine.state.value.isRunning }
            assertEquals(1, fixture.transport.connections.size)
            conn.listener.onClosed(conn, 1006, "network lost")
            awaitCondition { fixture.transport.connections.size == 2 }
            val replacement = fixture.transport.connections.last()
            awaitCondition { replacement.sentFrames.isNotEmpty() }
            replacement.simulateMessage("""{"setupComplete":{}}""")
            awaitCondition { fixture.coordinator.state.value.status == LiveCallStatus.Active }
            assertTrue(replacement.sentFrames[1].contains("Quantum mechanics starts with"))
            assertTrue(replacement.sentFrames[1].contains("Prior user context"))
            assertEquals(3, fixture.audioEngine.startCount.get())

            // Trailing partial utterance is flushed on stopSession
            replacement.simulateMessage("""{"serverContent":{"inputTranscription":{"text":"Goodbye!"}}}""")
            awaitCondition { fixture.coordinator.state.value.liveUserTranscript == "Goodbye!" }

            fixture.coordinator.stopSession()

            assertEquals(LiveCallStatus.Idle, fixture.coordinator.state.value.status)
            assertTrue(fixture.audioEngine.stopCount.get() >= 1)
            assertTrue(fixture.platform.stopCount.get() >= 1)
            assertEquals(listOf(conversationId), fixture.store.acquiredReferences.toList())
            assertEquals(listOf(conversationId), fixture.store.releasedReferences.toList())

            val finalConversation = fixture.store.current(conversationId)!!
            assertEquals(7, finalConversation.messageNodes.size)
            assertEquals("Goodbye!", (finalConversation.currentMessages[6].parts[0] as UIMessagePart.Text).text)
        } finally {
            fixture.scope.cancel()
        }
    }

    @Test
    fun `startSession fails cleanly without RECORD_AUDIO permission or with non-Google model`() = runBlocking {
        val liveModel = Model(
            id = Uuid.random(),
            modelId = "gemini-4-live",
            displayName = "Gemini 4 Live",
            type = ModelType.LIVE,
        )
        val openAiModel = Model(
            id = Uuid.random(),
            modelId = "gpt-4o-realtime",
            displayName = "OpenAI Model",
            type = ModelType.LIVE,
        )
        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "key",
            models = listOf(liveModel),
        )
        val openAiProvider = ProviderSetting.OpenAI(
            id = Uuid.random(),
            name = "OpenAI",
            apiKey = "key",
            baseUrl = "https://api.openai.com/v1",
            models = listOf(openAiModel),
        )
        val assistant = Assistant(id = Uuid.random(), name = "Assistant")
        val conversationId = Uuid.random()
        val conversation = Conversation.ofId(id = conversationId, assistantId = assistant.id)

        // 1. Missing RECORD_AUDIO permission
        val noPermFixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
            permissionGranted = false,
        )
        try {
            val started = noPermFixture.coordinator.startSession(conversationId)
            assertFalse(started)
            assertEquals(LiveCallStatus.Error, noPermFixture.coordinator.state.value.status)
            assertNotNull(noPermFixture.coordinator.state.value.errorMessage)
            assertTrue(noPermFixture.transport.connections.isEmpty())
        } finally {
            noPermFixture.scope.cancel()
        }

        // 2. Non-Google provider override
        val nonGoogleFixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
            extraProviders = listOf(openAiProvider),
            permissionGranted = true,
        )
        try {
            val started = nonGoogleFixture.coordinator.startSession(
                conversationId = conversationId,
                modelIdOverride = openAiModel.id,
            )
            assertFalse(started)
            assertEquals(LiveCallStatus.Error, nonGoogleFixture.coordinator.state.value.status)
            assertTrue(nonGoogleFixture.transport.connections.isEmpty())
            assertEquals(
                nonGoogleFixture.store.acquiredReferences.toList(),
                nonGoogleFixture.store.releasedReferences.toList(),
            )
        } finally {
            nonGoogleFixture.scope.cancel()
        }

        // 3. Active text generation blocks starting Live session
        val busyFixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
            textGenerationActive = true,
        )
        try {
            val started = busyFixture.coordinator.startSession(conversationId)
            assertFalse(started)
            assertEquals(LiveCallStatus.Error, busyFixture.coordinator.state.value.status)
            assertTrue(busyFixture.transport.connections.isEmpty())
        } finally {
            busyFixture.scope.cancel()
        }
    }

    @Test
    fun `notification actions and phase-2 tool and video hooks integrate cleanly`() = runBlocking {
        val liveModel = Model(
            id = Uuid.random(),
            modelId = "gemini-4-live",
            displayName = "Gemini 4 Live",
            type = ModelType.LIVE,
        )
        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "test-key",
            models = listOf(liveModel),
        )
        val assistant = Assistant(id = Uuid.random(), name = "Assistant")
        val conversationId = Uuid.random()
        val conversation = Conversation.ofId(id = conversationId, assistantId = assistant.id)

        val videoFramesFlow = MutableSharedFlow<LiveVideoFrame>(extraBufferCapacity = 4)
        var videoStarted = false
        var videoStopped = false
        val fakeVideoSource = object : LiveVideoFrameSource {
            override val frames: Flow<LiveVideoFrame> = videoFramesFlow
            override suspend fun start() {
                videoStarted = true
            }
            override suspend fun stop() {
                videoStopped = true
            }
        }

        val executedToolCalls = CopyOnWriteArrayList<GeminiLiveToolCall>()
        val fakeToolBridge = object : LiveToolBridge {
            override suspend fun executeToolCalls(
                calls: List<GeminiLiveToolCall>,
            ): List<GeminiLiveToolResponse> {
                executedToolCalls += calls
                return calls.map { call ->
                    GeminiLiveToolResponse(
                        id = call.id,
                        name = call.name,
                        response = buildJsonObject { put("ok", true) },
                    )
                }
            }
        }

        val fixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
        )

        try {
            val startDeferred = async {
                fixture.coordinator.startSession(
                    conversationId = conversationId,
                    videoFrameSource = fakeVideoSource,
                    toolBridge = fakeToolBridge,
                )
            }
            awaitCondition { fixture.transport.connections.isNotEmpty() }
            val conn = fixture.transport.connections.first()
            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())

            awaitCondition { videoStarted }

            // Stream a video frame via Phase-2 hook
            videoFramesFlow.tryEmit(LiveVideoFrame(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01)))
            awaitCondition { conn.sentFrames.any { it.contains("video") && it.contains("image/jpeg") } }

            // Execute a tool call via Phase-2 hook
            conn.simulateMessage(
                """{"toolCall":{"functionCalls":[{"id":"call-1","name":"get_time","args":{"tz":"UTC"}}]}}"""
            )
            awaitCondition { conn.sentFrames.any { it.contains("toolResponse") && it.contains("call-1") } }
            assertEquals(1, executedToolCalls.size)
            assertEquals("get_time", executedToolCalls[0].name)

            // Toggle mute from foreground notification -> mutes audio + sends audioStreamEnd
            fixture.platform.emitAction(LiveCallServiceAction.TOGGLE_MUTE)
            awaitCondition { fixture.coordinator.state.value.isMuted }
            awaitCondition { conn.sentFrames.any { it.contains("audioStreamEnd") } }

            // Hang up from foreground notification -> stops session cleanly
            fixture.platform.emitAction(LiveCallServiceAction.HANG_UP)
            awaitCondition { fixture.coordinator.state.value.status == LiveCallStatus.Idle }
            assertTrue(videoStopped)
        } finally {
            fixture.scope.cancel()
        }
    }

    @Test
    fun `audioEngine start failure transitions cleanly to Error stops foreground and releases reference`() = runBlocking {
        val liveModel = Model(
            id = Uuid.random(),
            modelId = "gemini-4-live",
            displayName = "Gemini 4 Live",
            type = ModelType.LIVE,
        )
        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "test-key",
            models = listOf(liveModel),
        )
        val assistant = Assistant(id = Uuid.random(), name = "Assistant")
        val conversationId = Uuid.random()
        val conversation = Conversation.ofId(id = conversationId, assistantId = assistant.id)

        val fixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
        )
        fixture.audioEngine.startFailure = LiveAudioInitializationException("AudioRecord init failed")

        try {
            val startDeferred = async { fixture.coordinator.startSession(conversationId) }
            awaitCondition { fixture.transport.connections.isNotEmpty() }
            val conn = fixture.transport.connections.first()
            conn.simulateMessage("""{"setupComplete": {}}""")
            startDeferred.await()

            awaitCondition { fixture.coordinator.state.value.status == LiveCallStatus.Error }
            assertEquals("AudioRecord init failed", fixture.coordinator.state.value.errorMessage)
            assertTrue(fixture.platform.stopCount.get() >= 1)
            assertEquals(listOf(conversationId), fixture.store.acquiredReferences.toList())
            assertEquals(listOf(conversationId), fixture.store.releasedReferences.toList())
        } finally {
            fixture.scope.cancel()
        }
    }

    @Test
    fun `rapid consecutive turnComplete batches persist in strict FIFO order`() = runBlocking {
        val liveModel = Model(
            id = Uuid.random(),
            modelId = "gemini-4-live",
            displayName = "Gemini 4 Live",
            type = ModelType.LIVE,
        )
        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "test-key",
            models = listOf(liveModel),
        )
        val assistant = Assistant(id = Uuid.random(), name = "Assistant")
        val conversationId = Uuid.random()
        val conversation = Conversation.ofId(id = conversationId, assistantId = assistant.id)

        val fixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
        )

        try {
            val startDeferred = async { fixture.coordinator.startSession(conversationId) }
            awaitCondition { fixture.transport.connections.isNotEmpty() }
            val conn = fixture.transport.connections.first()
            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())
            withTimeout(3_000L) { fixture.audioEngine.startedDeferred.await() }

            val totalRounds = 12
            for (i in 1..totalRounds) {
                conn.simulateMessage("""{"serverContent":{"inputTranscription":{"text":"User-$i","finished":true}}}""")
                conn.simulateMessage("""{"serverContent":{"outputTranscription":{"text":"Assistant-$i","finished":true}}}""")
                conn.simulateMessage("""{"serverContent":{"turnComplete":true}}""")
            }

            awaitCondition { (fixture.store.current(conversationId)?.messageNodes?.size ?: 0) == totalRounds * 2 }
            fixture.coordinator.stopSession()

            val persisted = fixture.store.current(conversationId)!!
            val expectedTexts = (1..totalRounds).flatMap { i -> listOf("User-$i", "Assistant-$i") }
            val actualTexts = persisted.currentMessages.map {
                (it.parts.first() as UIMessagePart.Text).text
            }
            assertEquals(expectedTexts, actualTexts)
        } finally {
            fixture.scope.cancel()
        }
    }

    @Test
    fun `settings effective live model prefers assistant override and sanitize removes orphaned ids`() {
        val globalModel = Model(id = Uuid.random(), modelId = "gemini-4-live", displayName = "Global Live", type = ModelType.LIVE)
        val assistantModel = Model(id = Uuid.random(), modelId = "gemini-4-live-translate", displayName = "Assistant Live", type = ModelType.LIVE)
        val orphanedId = Uuid.random()

        val provider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "key",
            models = listOf(globalModel, assistantModel),
        )
        val assistantWithOverride = Assistant(id = Uuid.random(), name = "A1", liveModelId = assistantModel.id)
        val assistantWithoutOverride = Assistant(id = Uuid.random(), name = "A2", liveModelId = null)
        val assistantWithOrphan = Assistant(id = Uuid.random(), name = "A3", liveModelId = orphanedId)

        val settings = Settings(
            providers = listOf(provider),
            assistants = listOf(assistantWithOverride, assistantWithoutOverride, assistantWithOrphan),
            assistantId = assistantWithOverride.id,
            liveModelId = globalModel.id,
        )

        assertEquals(assistantModel.id, settings.getEffectiveLiveModel(assistantWithOverride)?.id)
        assertEquals(globalModel.id, settings.getEffectiveLiveModel(assistantWithoutOverride)?.id)
        // Orphaned assistant liveModelId falls back to global liveModelId
        assertEquals(globalModel.id, settings.getEffectiveLiveModel(assistantWithOrphan)?.id)

        val settingsWithGlobalOrphan = settings.copy(liveModelId = orphanedId)
        val (sanitized, cleanup) = settingsWithGlobalOrphan.sanitize()
        assertNull(sanitized.liveModelId)
        assertNull(sanitized.assistants.first { it.id == assistantWithOrphan.id }.liveModelId)
        assertEquals(assistantModel.id, sanitized.assistants.first { it.id == assistantWithOverride.id }.liveModelId)
        assertEquals(2, cleanup.orphanedModelReferences)
    }

    @Test
    fun `startSession injects project prompt memory summary session memories and context summary into setup systemInstruction`() = runBlocking {
        val liveModel = Model(
            id = Uuid.random(),
            modelId = "gemini-4-live",
            displayName = "Gemini 4 Live",
            type = ModelType.LIVE,
            inputModalities = listOf(Modality.AUDIO),
            outputModalities = listOf(Modality.AUDIO),
        )
        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "test-api-key",
            models = listOf(liveModel),
        )
        val assistant = Assistant(
            id = Uuid.random(),
            name = "FLIT Voice",
            systemPrompt = "Raw {{char}} prompt",
            enableMemory = true,
            enableMemorySummary = true,
            enableSessionMemory = true,
        )
        val project = Project(
            assistantId = assistant.id,
            name = "Project Dawn",
            systemPrompt = "Focus on Android architecture.",
            enableMemorySummary = true,
            readExternalMemory = true,
        )
        val conversationId = Uuid.random()
        val conversation = Conversation(
            id = conversationId,
            assistantId = assistant.id,
            projectId = project.id,
            messageNodes = listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Summarized turn"))).toMessageNode(),
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Fresh turn"))).toMessageNode(),
            ),
            contextSummary = "Earlier discussion about Gradle caching.",
            contextSummaryUpToIndex = 0,
            sessionMemories = listOf(
                SessionMemory(id = 1, content = "Always speak in Chinese", placement = SessionMemoryPlacement.SYSTEM_PROMPT_AFTER),
                SessionMemory(id = 2, content = "Current branch is feature", placement = SessionMemoryPlacement.BEFORE_LATEST_MESSAGE),
            ),
        )

        val promptProvider = object : LivePromptContextProvider {
            override suspend fun loadPromptContext(
                assistant: Assistant,
                model: Model,
                conversation: Conversation?,
                isTemporaryConversation: Boolean,
            ): LivePromptContext = LivePromptContext(
                project = project,
                renderedAssistantSystemPrompt = "Rendered FLIT Voice prompt",
                projectMemorySummary = "Project Dawn targets SDK 36.",
                globalMemorySummary = "User likes concise explanations.",
                isTemporaryConversation = isTemporaryConversation,
            )
        }

        val fixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
            promptContextProvider = promptProvider,
        )

        try {
            val startDeferred = async { fixture.coordinator.startSession(conversationId) }
            awaitCondition { fixture.transport.connections.isNotEmpty() }
            val conn = fixture.transport.connections.first()
            awaitCondition { conn.sentFrames.isNotEmpty() }

            val setupRoot = jsonParser.parseToJsonElement(conn.sentFrames[0]) as JsonObject
            val setupObj = setupRoot["setup"] as JsonObject
            val sysInstructionText = (((setupObj["systemInstruction"] as JsonObject)["parts"] as JsonArray)[0] as JsonObject)
                .let { (it["text"] as JsonPrimitive).contentOrNull }

            assertNotNull(sysInstructionText)
            val instruction = sysInstructionText!!
            assertTrue(instruction.contains("Rendered FLIT Voice prompt"))
            assertTrue(instruction.contains("## 当前项目上下文\n<project_context>\nFocus on Android architecture.\n</project_context>"))
            assertTrue(instruction.contains("## Stable Session Memories"))
            assertTrue(instruction.contains("Always speak in Chinese"))
            assertTrue(instruction.contains("## Memory Summary"))
            assertTrue(instruction.contains("[Project memory summary: Project Dawn]\nProject Dawn targets SDK 36."))
            assertTrue(instruction.contains("[Assistant global memory summary]\nUser likes concise explanations."))
            assertTrue(instruction.contains("## Earlier Conversation Summary"))
            assertTrue(instruction.contains("Earlier discussion about Gradle caching."))
            assertTrue(instruction.contains("## Session Memories"))
            assertTrue(instruction.contains("Current branch is feature"))

            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())

            // History injection skips turn 0 (covered by contextSummaryUpToIndex = 0) and sends only turn 1
            awaitCondition { conn.sentFrames.any { it.contains("clientContent") } }
            val historyFrame = conn.sentFrames.first { it.contains("clientContent") }
            val historyObj = (jsonParser.parseToJsonElement(historyFrame) as JsonObject)["clientContent"] as JsonObject
            val turns = historyObj["turns"] as JsonArray
            assertEquals(1, turns.size)
            assertTrue(historyFrame.contains("Fresh turn"))
            assertFalse(historyFrame.contains("Summarized turn"))

            fixture.coordinator.stopSession()
        } finally {
            fixture.scope.cancel()
        }

        // Verify graceful fallback when promptContextProvider throws, and temporary chat omits memory summary
        val failingProvider = object : LivePromptContextProvider {
            override suspend fun loadPromptContext(
                assistant: Assistant,
                model: Model,
                conversation: Conversation?,
                isTemporaryConversation: Boolean,
            ): LivePromptContext = error("simulated DB failure")
        }
        val fallbackFixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
            temporaryConversation = true,
            promptContextProvider = failingProvider,
        )
        try {
            val startDeferred = async { fallbackFixture.coordinator.startSession(conversationId) }
            awaitCondition { fallbackFixture.transport.connections.isNotEmpty() }
            val conn = fallbackFixture.transport.connections.first()
            awaitCondition { conn.sentFrames.isNotEmpty() }

            val setupRoot = jsonParser.parseToJsonElement(conn.sentFrames[0]) as JsonObject
            val setupObj = setupRoot["setup"] as JsonObject
            val sysInstructionText = (((setupObj["systemInstruction"] as JsonObject)["parts"] as JsonArray)[0] as JsonObject)
                .let { (it["text"] as JsonPrimitive).contentOrNull }

            assertNotNull(sysInstructionText)
            assertTrue(sysInstructionText!!.contains("Raw {{char}} prompt"))
            assertFalse(sysInstructionText.contains("## Memory Summary"))

            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())
            fallbackFixture.coordinator.stopSession()
        } finally {
            fallbackFixture.scope.cancel()
        }
    }

    @Test
    fun `first AudioChunk commits pending user turn immediately without duplicating on TurnComplete or Interrupted`() = runBlocking {
        val liveModel = Model(
            id = Uuid.random(),
            modelId = "gemini-4-live",
            displayName = "Gemini 4 Live",
            type = ModelType.LIVE,
            inputModalities = listOf(Modality.AUDIO),
            outputModalities = listOf(Modality.AUDIO),
        )
        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "test-api-key",
            models = listOf(liveModel),
        )
        val assistant = Assistant(id = Uuid.random(), name = "Voice Assistant")
        val conversationId = Uuid.random()
        val conversation = Conversation.ofId(id = conversationId, assistantId = assistant.id)

        val fixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
        )

        try {
            val startDeferred = async { fixture.coordinator.startSession(conversationId) }
            awaitCondition { fixture.transport.connections.isNotEmpty() }
            val conn = fixture.transport.connections.first()
            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())
            withTimeout(3_000L) { fixture.audioEngine.startedDeferred.await() }

            // User speaks
            conn.simulateMessage("""{"serverContent":{"inputTranscription":{"text":"Hi there","finished":true}}}""")
            awaitCondition { fixture.coordinator.state.value.liveUserTranscript == "Hi there" }
            assertEquals(0, fixture.store.current(conversationId)?.messageNodes?.size ?: 0)

            // First AudioChunk arrives BEFORE any OutputTranscription -> user turn immediately persisted
            val base64Audio = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
            conn.simulateMessage(
                """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$base64Audio"}}]}}}"""
            )
            awaitCondition { (fixture.store.current(conversationId)?.messageNodes?.size ?: 0) == 1 }
            assertEquals("", fixture.coordinator.state.value.liveUserTranscript)
            assertEquals(
                "Hi there",
                (fixture.store.current(conversationId)!!.currentMessages[0].parts[0] as UIMessagePart.Text).text,
            )

            // OutputTranscription + TurnComplete -> only assistant reply is appended (total 2, zero duplicate user turn)
            conn.simulateMessage("""{"serverContent":{"outputTranscription":{"text":"Hello! How can I help?","finished":true}}}""")
            conn.simulateMessage("""{"serverContent":{"turnComplete":true}}""")
            awaitCondition { (fixture.store.current(conversationId)?.messageNodes?.size ?: 0) == 2 }

            // Second turn interrupted mid-reply -> user turn committed on AudioChunk, partial assistant on Interrupted (total 4)
            conn.simulateMessage("""{"serverContent":{"inputTranscription":{"text":"Read a poem","finished":true}}}""")
            awaitCondition { fixture.coordinator.state.value.liveUserTranscript == "Read a poem" }
            conn.simulateMessage(
                """{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"$base64Audio"}}]}}}"""
            )
            awaitCondition { (fixture.store.current(conversationId)?.messageNodes?.size ?: 0) == 3 }
            conn.simulateMessage("""{"serverContent":{"outputTranscription":{"text":"Roses are red","finished":false}}}""")
            conn.simulateMessage("""{"serverContent":{"interrupted":true}}""")
            awaitCondition { (fixture.store.current(conversationId)?.messageNodes?.size ?: 0) == 4 }

            fixture.coordinator.stopSession()

            val messages = fixture.store.current(conversationId)!!.currentMessages
            assertEquals(4, messages.size)
            assertEquals(
                listOf(
                    MessageRole.USER to "Hi there",
                    MessageRole.ASSISTANT to "Hello! How can I help?",
                    MessageRole.USER to "Read a poem",
                    MessageRole.ASSISTANT to "Roses are red",
                ),
                messages.map { it.role to (it.parts.first() as UIMessagePart.Text).text },
            )
        } finally {
            fixture.scope.cancel()
        }
    }

    @Test
    fun `startSession injects default custom and blank liveVoicePrompt into setup systemInstruction`() = runBlocking {
        val liveModel = Model(
            id = Uuid.random(),
            modelId = "gemini-4-live",
            displayName = "Gemini 4 Live",
            type = ModelType.LIVE,
            inputModalities = listOf(Modality.AUDIO),
            outputModalities = listOf(Modality.AUDIO),
        )
        val googleProvider = ProviderSetting.Google(
            id = Uuid.random(),
            name = "Google",
            apiKey = "test-api-key",
            models = listOf(liveModel),
        )
        val assistant = Assistant(
            id = Uuid.random(),
            name = "Voice Assistant",
            systemPrompt = "You are FLIT.",
        )
        val conversationId = Uuid.random()
        val conversation = Conversation.ofId(id = conversationId, assistantId = assistant.id)

        fun extractSystemInstruction(frameJson: String): String? {
            val root = jsonParser.parseToJsonElement(frameJson) as? JsonObject ?: return null
            val setup = root["setup"] as? JsonObject ?: return null
            val systemInstruction = setup["systemInstruction"] as? JsonObject ?: return null
            val parts = systemInstruction["parts"] as? JsonArray ?: return null
            val firstPart = parts.firstOrNull() as? JsonObject ?: return null
            return (firstPart["text"] as? JsonPrimitive)?.contentOrNull
        }

        // 1. Default Settings injects DEFAULT_LIVE_VOICE_PROMPT automatically
        val defaultFixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
        )
        try {
            val startDeferred = async { defaultFixture.coordinator.startSession(conversationId) }
            awaitCondition { defaultFixture.transport.connections.isNotEmpty() }
            val conn = defaultFixture.transport.connections.first()
            awaitCondition { conn.sentFrames.isNotEmpty() }

            val instruction = extractSystemInstruction(conn.sentFrames[0])
            assertNotNull(instruction)
            val text = requireNotNull(instruction)
            assertTrue(text.contains("You are FLIT."))
            assertTrue(text.contains("## Live Voice Conversation Guidelines"))
            assertTrue(text.contains(DEFAULT_LIVE_VOICE_PROMPT))

            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())
            defaultFixture.coordinator.stopSession()
        } finally {
            defaultFixture.scope.cancel()
        }

        // 2. Custom liveVoicePrompt overrides DEFAULT_LIVE_VOICE_PROMPT
        val customPrompt = "Answer in one brief spoken sentence only."
        val customFixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
            liveVoicePromptOverride = customPrompt,
        )
        try {
            val startDeferred = async { customFixture.coordinator.startSession(conversationId) }
            awaitCondition { customFixture.transport.connections.isNotEmpty() }
            val conn = customFixture.transport.connections.first()
            awaitCondition { conn.sentFrames.isNotEmpty() }

            val instruction = extractSystemInstruction(conn.sentFrames[0])
            assertNotNull(instruction)
            val text = requireNotNull(instruction)
            assertTrue(text.contains("You are FLIT."))
            assertTrue(text.contains("## Live Voice Conversation Guidelines"))
            assertTrue(text.contains(customPrompt))
            assertFalse(text.contains(DEFAULT_LIVE_VOICE_PROMPT))

            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())
            customFixture.coordinator.stopSession()
        } finally {
            customFixture.scope.cancel()
        }

        // 3. Blank liveVoicePrompt is cleanly omitted without extra headers
        val blankFixture = createTestFixture(
            conversation = conversation,
            assistant = assistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
            liveVoicePromptOverride = "   \n  ",
        )
        try {
            val startDeferred = async { blankFixture.coordinator.startSession(conversationId) }
            awaitCondition { blankFixture.transport.connections.isNotEmpty() }
            val conn = blankFixture.transport.connections.first()
            awaitCondition { conn.sentFrames.isNotEmpty() }

            val instruction = extractSystemInstruction(conn.sentFrames[0])
            assertEquals("You are FLIT.", instruction)

            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())
            blankFixture.coordinator.stopSession()
        } finally {
            blankFixture.scope.cancel()
        }

        // 4. Empty liveVoicePrompt with empty assistant omits systemInstruction completely
        val emptyAssistant = assistant.copy(systemPrompt = "")
        val emptyAllFixture = createTestFixture(
            conversation = conversation,
            assistant = emptyAssistant,
            liveModel = liveModel,
            googleProvider = googleProvider,
            liveVoicePromptOverride = "",
        )
        try {
            val startDeferred = async { emptyAllFixture.coordinator.startSession(conversationId) }
            awaitCondition { emptyAllFixture.transport.connections.isNotEmpty() }
            val conn = emptyAllFixture.transport.connections.first()
            awaitCondition { conn.sentFrames.isNotEmpty() }

            assertNull(extractSystemInstruction(conn.sentFrames[0]))

            conn.simulateMessage("""{"setupComplete": {}}""")
            assertTrue(startDeferred.await())
            emptyAllFixture.coordinator.stopSession()
        } finally {
            emptyAllFixture.scope.cancel()
        }
    }
}
