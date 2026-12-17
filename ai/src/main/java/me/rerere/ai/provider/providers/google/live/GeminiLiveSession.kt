package me.rerere.ai.provider.providers.google.live

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessage

/**
 * Bidirectional Gemini Live API session managing the WebSocket lifecycle,
 * setup handshake, streaming media/text/history frames,
 * and automatic session resumption on `GoAway` or unexpected disconnects.
 */
class GeminiLiveSession internal constructor(
    private val config: GeminiLiveConfig,
    private val endpointProvider: suspend () -> GeminiLiveEndpoint,
    private val transport: LiveWebSocketTransport,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val handshakeTimeoutMillis: Long = DEFAULT_HANDSHAKE_TIMEOUT_MILLIS,
    private val maxReconnectAttempts: Int = DEFAULT_MAX_RECONNECT_ATTEMPTS,
    private val recoveryTimeoutMillis: Long = 60_000L,
    private val reconnectDelayMillis: (Int) -> Long = DEFAULT_RECONNECT_DELAY_MILLIS,
) {
    private val sessionScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateLock = Any()
    private val interactionModel = LiveInteractionModel.resolve(config.modelId)
    val usesLiveInteractions: Boolean get() = interactionModel != null
    val isDuplex = interactionModel == LiveInteractionModel.DUPLEX_1
    private var interactionEndpoint: GeminiLiveEndpoint? = null
    @Volatile private var lastAudioNanos = System.nanoTime()
    private var silenceJob: Job? = null

    private val _state = MutableStateFlow<GeminiLiveConnectionState>(GeminiLiveConnectionState.Idle)
    val state: StateFlow<GeminiLiveConnectionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<GeminiLiveEvent>(
        replay = 0,
        extraBufferCapacity = EVENT_BUFFER_CAPACITY,
    )
    val events: SharedFlow<GeminiLiveEvent> = _events.asSharedFlow()

    private var activeConnection: LiveWebSocketConnection? = null
    private var activeGeneration: Long = 0L
    private var closedByClient: Boolean = false
    private var hasConnectedOnce: Boolean = false
    private var reconnectAttempts: Int = 0
    private var latestResumptionHandle: String? =
        config.resumptionHandle?.trim()?.takeIf { it.isNotBlank() }
    private var handshakeTimeoutJob: Job? = null
    private var reconnectJob: Job? = null
    private var recoveryDeadline: Job? = null
    private var retryWakeup: CompletableDeferred<Unit>? = null
    private var sendFailures = 0
    private var recoveryHistory: List<UIMessage> = emptyList()

    fun updateRecoveryHistory(messages: List<UIMessage>) {
        synchronized(stateLock) { recoveryHistory = messages.toList() }
    }

    fun onNetworkAvailable() {
        val wakeup = synchronized(stateLock) { retryWakeup }
        wakeup?.complete(Unit)
    }

    private var pendingConnectDeferred: CompletableDeferred<Unit>? = null

    val currentResumptionHandle: String?
        get() = synchronized(stateLock) { latestResumptionHandle }

    /**
     * Connects to Gemini Live API and suspends until the server acknowledges setup.
     * Throws [GeminiLiveException] (or the underlying failure) if handshake fails.
     */
    suspend fun connect() {
        val (deferred, generationToOpen) = synchronized(stateLock) {
            if (closedByClient) {
                throw GeminiLiveException(
                    code = GeminiLiveErrorCode.SESSION_CLOSED,
                    message = "Cannot connect a closed GeminiLiveSession",
                )
            }
            if (_state.value is GeminiLiveConnectionState.Ready) {
                return
            }
            pendingConnectDeferred?.let { existing ->
                return@synchronized existing to null
            }
            val newDeferred = CompletableDeferred<Unit>()
            pendingConnectDeferred = newDeferred
            activeGeneration += 1
            _state.value = GeminiLiveConnectionState.Connecting
            newDeferred to activeGeneration
        }

        if (generationToOpen != null) {
            openConnection(generation = generationToOpen, isReconnect = false)
        }

        deferred.await()
    }

    fun sendAudio(pcm16k: ByteArray): Boolean {
        if (pcm16k.isEmpty()) return false
        if (isDuplex) lastAudioNanos = System.nanoTime()
        return sendWhenReady {
            if (usesLiveInteractions) LiveInteractionsCodec.audio(pcm16k)
            else GeminiLiveProtocolCodec.encodeRealtimeAudio(pcm16k)
        }
    }

    fun sendAudioStreamEnd(): Boolean {
        if (isDuplex) return false
        return sendWhenReady {
            if (usesLiveInteractions) LiveInteractionsCodec.stopAudio
            else GeminiLiveProtocolCodec.encodeRealtimeAudioStreamEnd()
        }
    }

    fun sendVideoFrame(
        jpegBytes: ByteArray,
        mimeType: String = GeminiLiveProtocolCodec.DEFAULT_VIDEO_MIME_TYPE,
    ): Boolean {
        if (jpegBytes.isEmpty()) return false
        if (usesLiveInteractions && mimeType != GeminiLiveProtocolCodec.DEFAULT_VIDEO_MIME_TYPE) return false
        return sendWhenReady {
            if (usesLiveInteractions) LiveInteractionsCodec.video(jpegBytes)
            else GeminiLiveProtocolCodec.encodeRealtimeVideo(jpegBytes, mimeType)
        }
    }

    fun sendText(text: String): Boolean {
        if (isDuplex || text.isBlank()) return false
        return sendWhenReady {
            if (usesLiveInteractions) LiveInteractionsCodec.text(text)
            else GeminiLiveProtocolCodec.encodeRealtimeText(text)
        }
    }

    fun sendHistoryTurns(
        messages: List<UIMessage>,
        turnComplete: Boolean = false,
    ): Boolean {
        if (usesLiveInteractions) return false // History is part of interaction.create.
        val encoded = GeminiLiveProtocolCodec.encodeClientContent(messages, turnComplete) ?: return false
        return sendWhenReady { encoded }
    }

    fun sendToolResponses(responses: List<GeminiLiveToolResponse>): Boolean {
        if (responses.isEmpty()) return false
        if (usesLiveInteractions) {
            return responses.all { response -> sendWhenReady { LiveInteractionsCodec.toolResult(response) } }
        }
        return sendWhenReady {
            GeminiLiveProtocolCodec.encodeToolResponse(responses)
        }
    }

    fun close(code: Int = NORMAL_CLOSURE_CODE, reason: String = "Client closed") {
        finishSession(code, reason, serverGeneration = null)
    }

    private fun finishSession(code: Int, reason: String, serverGeneration: Long?) {
        val connectionToClose: LiveWebSocketConnection?
        val deferredToCancel: CompletableDeferred<Unit>?
        synchronized(stateLock) {
            if (closedByClient || (serverGeneration != null && serverGeneration != activeGeneration)) return
            if (serverGeneration == null && usesLiveInteractions && _state.value is GeminiLiveConnectionState.Ready) {
                runCatching { activeConnection?.send(LiveInteractionsCodec.complete) }
            }
            closedByClient = true
            activeGeneration += 1
            handshakeTimeoutJob?.cancel()
            handshakeTimeoutJob = null
            reconnectJob?.cancel()
            reconnectJob = null
            retryWakeup = null
            recoveryDeadline = null
            connectionToClose = activeConnection
            activeConnection = null
            deferredToCancel = pendingConnectDeferred
            pendingConnectDeferred = null
            _state.value = GeminiLiveConnectionState.Closed(code = code, reason = reason)
        }

        deferredToCancel?.completeExceptionally(
            GeminiLiveException(
                code = GeminiLiveErrorCode.SESSION_CLOSED,
                message = "Gemini Live session closed before setup completed",
            )
        )
        runCatching { connectionToClose?.close(code, reason) }
        sessionScope.cancel()
    }

    private inline fun sendWhenReady(encodePayload: () -> String): Boolean {
        val connection = synchronized(stateLock) {
            if (closedByClient || _state.value !is GeminiLiveConnectionState.Ready) {
                null
            } else {
                activeConnection
            }
        } ?: return false

        val payload = encodePayload()
        val sent: Boolean
        val failedGeneration = synchronized(stateLock) {
            if (connection !== activeConnection) return false
            sent = runCatching { connection.send(payload) }.getOrDefault(false)
            sendFailures = if (sent) 0 else sendFailures + 1
            if (sendFailures >= 3) activeGeneration else null
        }
        if (failedGeneration != null) {
            scheduleReconnect(failedGeneration, "Repeated send failure", false, false)
        }
        return sent
    }

    private suspend fun openConnection(generation: Long, isReconnect: Boolean) {
        val endpoint = try {
            withContext(ioDispatcher) {
                // An interaction ID belongs to the API project that created it. Keep its key on resume.
                synchronized(stateLock) { interactionEndpoint.takeIf { latestResumptionHandle != null } }
                    ?: endpointProvider()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            handleConnectionFailure(
                generation = generation,
                throwable = e,
                allowReconnect = isReconnect,
            )
            return
        }

        synchronized(stateLock) {
            if (closedByClient || activeGeneration != generation) return
            if (usesLiveInteractions) interactionEndpoint = endpoint
        }

        val listener = SessionSocketListener(
            generation = generation,
            modelResourceName = endpoint.modelResourceName,
        )

        val connection = try {
            withContext(ioDispatcher) {
                transport.connect(
                    url = endpoint.url,
                    headers = endpoint.headers,
                    listener = listener,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            handleConnectionFailure(
                generation = generation,
                throwable = GeminiLiveException(
                    code = GeminiLiveErrorCode.CONNECTION_FAILED,
                    message = "Failed to open Gemini Live WebSocket: ${e.message}",
                    cause = e,
                ),
                allowReconnect = isReconnect,
            )
            return
        }

        val shouldCancel = synchronized(stateLock) {
            if (closedByClient || activeGeneration != generation) {
                true
            } else {
                if (activeConnection == null) {
                    activeConnection = connection
                }
                false
            }
        }
        if (shouldCancel) {
            runCatching { connection.cancel() }
        }
    }

    private inner class SessionSocketListener(
        private val generation: Long,
        private val modelResourceName: String,
    ) : LiveWebSocketListener {
        private var restoring = false

        override fun onOpen(connection: LiveWebSocketConnection) {
            val resumptionHandle: String?
            synchronized(stateLock) {
                if (closedByClient || activeGeneration != generation) {
                    runCatching { connection.cancel() }
                    return
                }
                activeConnection = connection
                _state.value = GeminiLiveConnectionState.SetupPending
                resumptionHandle = latestResumptionHandle.takeIf { config.enableSessionResumption }
                restoring = resumptionHandle != null
                startHandshakeTimeoutLocked(generation, connection)
            }

            val setupPayload = when {
                interactionModel == null -> GeminiLiveProtocolCodec.encodeSetup(config, modelResourceName, resumptionHandle)
                resumptionHandle != null -> LiveInteractionsCodec.connect(resumptionHandle)
                else -> LiveInteractionsCodec.create(config, interactionModel, synchronized(stateLock) { recoveryHistory })
            }
            val sent = runCatching { connection.send(setupPayload) }.getOrDefault(false)
            if (!sent) {
                handleConnectionFailure(
                    generation = generation,
                    throwable = GeminiLiveException(
                        code = GeminiLiveErrorCode.CONNECTION_FAILED,
                        message = "Failed to send Gemini Live setup frame",
                    ),
                    allowReconnect = true,
                )
            }
        }

        override fun onTextMessage(connection: LiveWebSocketConnection, text: String) {
            val isActive = synchronized(stateLock) {
                !closedByClient && activeGeneration == generation
            }
            if (!isActive) return

            val decodedEvents = if (usesLiveInteractions) {
                LiveInteractionsCodec.decode(text)
            } else {
                GeminiLiveProtocolCodec.decodeServerMessage(text)
            }
            if (decodedEvents.isEmpty()) return

            var shouldReconnectForGoAway: String? = null
            decodedEvents.forEach { event ->
                when (event) {
                    is GeminiLiveEvent.Error -> {
                        val retry = synchronized(stateLock) {
                            if (closedByClient || generation != activeGeneration) return
                            val rejected = restoring && _state.value is GeminiLiveConnectionState.SetupPending
                            if (rejected) latestResumptionHandle = null
                            rejected
                        }
                        handleConnectionFailure(generation, event.error, allowReconnect = retry)
                        return
                    }
                    GeminiLiveEvent.Completed -> {
                        finishSession(NORMAL_CLOSURE_CODE, "Interaction ended", generation)
                        return
                    }
                    is GeminiLiveEvent.SetupComplete -> {
                        // Queue context before allowing microphone frames on a replacement session.
                        val replacementHistory = synchronized(stateLock) {
                            if (closedByClient || generation != activeGeneration ||
                                _state.value !is GeminiLiveConnectionState.SetupPending
                            ) return
                            if (hasConnectedOnce && !restoring) recoveryHistory else null
                        }
                        if (!usesLiveInteractions && !replacementHistory.isNullOrEmpty()) {
                            val frame = GeminiLiveProtocolCodec.encodeClientContent(replacementHistory, false)
                            if (frame == null || !runCatching { connection.send(frame) }.getOrDefault(false)) {
                                scheduleReconnect(generation, "History send failed", false, false)
                                return
                            }
                        }
                        val deferredToComplete = synchronized(stateLock) {
                            if (closedByClient || activeGeneration != generation) {
                                return
                            } else {
                                recoveryDeadline?.cancel()
                                recoveryDeadline = null
                                sendFailures = 0
                                handshakeTimeoutJob?.cancel()
                                handshakeTimeoutJob = null
                                hasConnectedOnce = true
                                reconnectAttempts = 0
                                if (replacementHistory != null) {
                                    _events.tryEmit(GeminiLiveEvent.SessionReplaced)
                                }
                                _state.value = GeminiLiveConnectionState.Ready
                                if (isDuplex && silenceJob == null) startDuplexSilenceLocked()
                                pendingConnectDeferred.also { pendingConnectDeferred = null }
                            }
                        }
                        deferredToComplete?.complete(Unit)
                        _events.tryEmit(event)
                    }

                    is GeminiLiveEvent.SessionResumptionUpdate -> {
                        synchronized(stateLock) {
                            if (closedByClient || generation != activeGeneration) return
                            if (event.resumable && !event.newHandle.isNullOrBlank()) {
                                latestResumptionHandle = event.newHandle
                            }
                        }
                        _events.tryEmit(event)
                    }

                    is GeminiLiveEvent.GoAway -> {
                        _events.tryEmit(event)
                        val canResume = synchronized(stateLock) {
                            !closedByClient &&
                                activeGeneration == generation &&
                                config.enableSessionResumption &&
                                !latestResumptionHandle.isNullOrBlank()
                        }
                        if (canResume) {
                            shouldReconnectForGoAway = "GoAway(timeLeft=${event.timeLeft ?: "unknown"})"
                        }
                    }

                    else -> {
                        _events.tryEmit(event)
                    }
                }
            }

            shouldReconnectForGoAway?.let { reason ->
                scheduleReconnect(
                    fromGeneration = generation,
                    reason = reason,
                    closeOldGracefully = true,
                    immediate = true,
                )
            }
        }

        override fun onClosing(connection: LiveWebSocketConnection, code: Int, reason: String) {
            // Wait for onClosed to trigger reconnect/state transition so closure happens once.
        }

        override fun onClosed(connection: LiveWebSocketConnection, code: Int, reason: String) {
            val shouldReconnect: Boolean
            synchronized(stateLock) {
                if (closedByClient || activeGeneration != generation) return
                handshakeTimeoutJob?.cancel()
                handshakeTimeoutJob = null
                activeConnection = null
                if (restoring && _state.value is GeminiLiveConnectionState.SetupPending) {
                    latestResumptionHandle = null
                }
                shouldReconnect = canAttemptReconnectLocked()
                if (!shouldReconnect) {
                    silenceJob?.cancel()
                    silenceJob = null
                    val deferred = pendingConnectDeferred
                    pendingConnectDeferred = null
                    if (deferred != null) {
                        val err = GeminiLiveException(
                            code = GeminiLiveErrorCode.CONNECTION_FAILED,
                            message = "Gemini Live WebSocket closed during handshake ($code: $reason)",
                        )
                        _state.value = GeminiLiveConnectionState.Error(err)
                        deferred.completeExceptionally(err)
                        _events.tryEmit(GeminiLiveEvent.Error(err))
                    } else if (hasConnectedOnce && config.enableSessionResumption && maxReconnectAttempts > 0) {
                        finishRecoveryLocked("Socket closed ($code)")
                    } else {
                        _state.value = GeminiLiveConnectionState.Closed(code = code, reason = reason)
                    }
                }
            }

            if (shouldReconnect) {
                scheduleReconnect(
                    fromGeneration = generation,
                    reason = "Socket closed ($code)",
                    closeOldGracefully = false,
                    immediate = false,
                )
            }
        }

        override fun onFailure(
            connection: LiveWebSocketConnection,
            throwable: Throwable,
            responseCode: Int?,
            responseBody: String?,
        ) {
            val message = buildString {
                append("Gemini Live WebSocket failure")
                if (responseCode != null) append(" (HTTP $responseCode)")
                val detail = responseBody?.takeIf { it.isNotBlank() } ?: throwable.message
                if (!detail.isNullOrBlank()) append(": $detail")
            }
            val wrapped = throwable as? GeminiLiveException ?: GeminiLiveException(
                code = GeminiLiveErrorCode.CONNECTION_FAILED,
                message = message,
                cause = throwable,
            )
            handleConnectionFailure(
                generation = generation,
                throwable = wrapped,
                allowReconnect = responseCode != 401 && responseCode != 403,
            )
        }
    }

    // Duplex advances on incoming PCM even when muted or while the audio device restarts.
    private fun startDuplexSilenceLocked() {
        val silence = LiveInteractionsCodec.audio(ByteArray(3_200)) // 100 ms at 16 kHz, mono PCM16
        silenceJob = sessionScope.launch {
            while (true) {
                delay(100)
                if (System.nanoTime() - lastAudioNanos >= 100_000_000L) {
                    sendWhenReady { silence }
                }
            }
        }
    }

    private fun startHandshakeTimeoutLocked(
        generation: Long,
        connection: LiveWebSocketConnection,
    ) {
        handshakeTimeoutJob?.cancel()
        if (handshakeTimeoutMillis <= 0L) return
        handshakeTimeoutJob = sessionScope.launch {
            delay(handshakeTimeoutMillis)
            val timedOut = synchronized(stateLock) {
                !closedByClient &&
                    activeGeneration == generation &&
                    _state.value is GeminiLiveConnectionState.SetupPending
            }
            if (timedOut) {
                runCatching { connection.cancel() }
                handleConnectionFailure(
                    generation = generation,
                    throwable = GeminiLiveException(
                        code = GeminiLiveErrorCode.HANDSHAKE_TIMEOUT,
                        message = "Timed out waiting for Gemini Live setup after ${handshakeTimeoutMillis}ms",
                    ),
                    allowReconnect = true,
                )
            }
        }
    }

    private fun handleConnectionFailure(
        generation: Long,
        throwable: Throwable,
        allowReconnect: Boolean,
    ) {
        var shouldReconnect = false
        var terminalError: Throwable? = null
        var deferredToFail: CompletableDeferred<Unit>? = null

        synchronized(stateLock) {
            if (closedByClient || activeGeneration != generation) return
            handshakeTimeoutJob?.cancel()
            handshakeTimeoutJob = null
            if (_state.value is GeminiLiveConnectionState.SetupPending && reconnectAttempts >= 2) {
                latestResumptionHandle = null
            }

            if (allowReconnect && canAttemptReconnectLocked()) {
                shouldReconnect = true
            } else {
                val resolvedError = if (
                    allowReconnect &&
                    hasConnectedOnce &&
                    config.enableSessionResumption &&
                    reconnectAttempts >= maxReconnectAttempts
                ) {
                    GeminiLiveException(
                        code = GeminiLiveErrorCode.RECONNECT_EXHAUSTED,
                        message = "Gemini Live reconnect failed after $maxReconnectAttempts attempts: ${throwable.message}",
                        cause = throwable,
                    )
                } else {
                    throwable
                }
                recoveryDeadline?.cancel()
                recoveryDeadline = null
                activeGeneration++
                activeConnection?.cancel()
                activeConnection = null
                silenceJob?.cancel()
                silenceJob = null
                terminalError = resolvedError
                deferredToFail = pendingConnectDeferred
                pendingConnectDeferred = null
                _state.value = GeminiLiveConnectionState.Error(resolvedError)
            }
        }

        if (shouldReconnect) {
            scheduleReconnect(
                fromGeneration = generation,
                reason = (throwable.cause ?: throwable).javaClass.simpleName,
                closeOldGracefully = false,
                immediate = false,
            )
            return
        }

        terminalError?.let { error ->
            deferredToFail?.completeExceptionally(error)
            _events.tryEmit(GeminiLiveEvent.Error(error))
        }
    }

    private fun finishRecoveryLocked(reason: String) {
        silenceJob?.cancel()
        silenceJob = null
        activeGeneration++
        recoveryDeadline?.cancel()
        recoveryDeadline = null
        handshakeTimeoutJob?.cancel()
        reconnectJob?.cancel()
        val connection = activeConnection
        activeConnection = null
        val error = GeminiLiveException(
            code = GeminiLiveErrorCode.RECONNECT_EXHAUSTED,
            message = "Gemini Live reconnect failed after $reconnectAttempts attempts: $reason",
        )
        _state.value = GeminiLiveConnectionState.Error(error)
        _events.tryEmit(GeminiLiveEvent.Error(error))
        connection?.cancel()
    }

    private fun canAttemptReconnectLocked(): Boolean {
        return hasConnectedOnce &&
            config.enableSessionResumption &&
            reconnectAttempts < maxReconnectAttempts
    }

    private fun scheduleReconnect(
        fromGeneration: Long,
        reason: String,
        closeOldGracefully: Boolean,
        immediate: Boolean,
    ) {
        val wakeup = CompletableDeferred<Unit>()
        val nextGeneration: Long
        val attempt: Int
        val oldConnection: LiveWebSocketConnection?

        synchronized(stateLock) {
            if (closedByClient || activeGeneration != fromGeneration) return
            if (!canAttemptReconnectLocked()) {
                finishRecoveryLocked(reason)
                return
            }
            if (recoveryDeadline == null) {
                recoveryDeadline = sessionScope.launch {
                    delay(recoveryTimeoutMillis)
                    synchronized(stateLock) {
                        if (!closedByClient && recoveryDeadline === coroutineContext[Job]) {
                            finishRecoveryLocked("Recovery timed out")
                        }
                    }
                }
            }

            retryWakeup = wakeup
            reconnectAttempts += 1
            attempt = reconnectAttempts
            activeGeneration += 1
            nextGeneration = activeGeneration
            handshakeTimeoutJob?.cancel()
            handshakeTimeoutJob = null
            reconnectJob?.cancel()
            oldConnection = activeConnection
            activeConnection = null
            _state.value = GeminiLiveConnectionState.Reconnecting(
                attempt = attempt,
                reason = reason,
            )
        }

        if (oldConnection != null) {
            runCatching {
                if (closeOldGracefully) {
                    if (usesLiveInteractions) oldConnection.send(LiveInteractionsCodec.disconnect)
                    oldConnection.close(NORMAL_CLOSURE_CODE, "Session resumption reconnect")
                } else {
                    oldConnection.cancel()
                }
            }
        }

        val delayMs = if (immediate) 0L else reconnectDelayMillis(attempt).coerceAtLeast(0L)
        synchronized(stateLock) {
            if (closedByClient || activeGeneration != nextGeneration) return
            reconnectJob = sessionScope.launch {
                if (delayMs > 0L) {
                    withTimeoutOrNull(delayMs) { wakeup.await() }
                }
                val stillScheduled = synchronized(stateLock) {
                    if (retryWakeup === wakeup) retryWakeup = null
                    !closedByClient && activeGeneration == nextGeneration
                }
                if (stillScheduled) {
                    openConnection(generation = nextGeneration, isReconnect = true)
                }
            }
        }
    }

    companion object {
        const val NORMAL_CLOSURE_CODE = 1000
        const val DEFAULT_HANDSHAKE_TIMEOUT_MILLIS = 15_000L
        const val DEFAULT_MAX_RECONNECT_ATTEMPTS = 8
        private const val EVENT_BUFFER_CAPACITY = 256
        val DEFAULT_RECONNECT_DELAY_MILLIS: (Int) -> Long = { attempt ->
            when (attempt) {
                1 -> 500L
                2 -> 1_000L
                3 -> 2_000L
                4 -> 4_000L
                else -> 8_000L
            }
        }
    }
}
