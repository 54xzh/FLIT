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
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessage

/**
 * Bidirectional Gemini Live API session managing the WebSocket lifecycle,
 * setup handshake (`setupComplete`), streaming media/text/history frames,
 * and automatic session resumption on `GoAway` or unexpected disconnects.
 */
class GeminiLiveSession internal constructor(
    private val config: GeminiLiveConfig,
    private val endpointProvider: suspend () -> GeminiLiveEndpoint,
    private val transport: LiveWebSocketTransport,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val handshakeTimeoutMillis: Long = DEFAULT_HANDSHAKE_TIMEOUT_MILLIS,
    private val maxReconnectAttempts: Int = DEFAULT_MAX_RECONNECT_ATTEMPTS,
    private val reconnectDelayMillis: (Int) -> Long = DEFAULT_RECONNECT_DELAY_MILLIS,
) {
    private val sessionScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val stateLock = Any()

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
    private var pendingConnectDeferred: CompletableDeferred<Unit>? = null

    val currentResumptionHandle: String?
        get() = synchronized(stateLock) { latestResumptionHandle }

    /**
     * Connects to Gemini Live API and suspends until the server acknowledges `setupComplete`.
     * Throws [GeminiLiveException] (or the underlying failure) if handshake fails.
     */
    suspend fun connect() {
        val deferred = synchronized(stateLock) {
            if (closedByClient) {
                throw GeminiLiveException(
                    code = GeminiLiveErrorCode.SESSION_CLOSED,
                    message = "Cannot connect a closed GeminiLiveSession",
                )
            }
            if (_state.value is GeminiLiveConnectionState.Ready) {
                return
            }
            pendingConnectDeferred?.let { return@synchronized it }
            CompletableDeferred<Unit>().also { newDeferred ->
                pendingConnectDeferred = newDeferred
                _state.value = GeminiLiveConnectionState.Connecting
            }
        }

        val isInitiator = synchronized(stateLock) {
            pendingConnectDeferred === deferred && activeGeneration == 0L
        }
        if (isInitiator) {
            val generation = synchronized(stateLock) {
                activeGeneration += 1
                activeGeneration
            }
            openConnection(generation = generation, isReconnect = false)
        }

        deferred.await()
    }

    fun sendAudio(pcm16k: ByteArray): Boolean {
        if (pcm16k.isEmpty()) return false
        return sendWhenReady {
            GeminiLiveProtocolCodec.encodeRealtimeAudio(pcm16k)
        }
    }

    fun sendAudioStreamEnd(): Boolean {
        return sendWhenReady {
            GeminiLiveProtocolCodec.encodeRealtimeAudioStreamEnd()
        }
    }

    fun sendVideoFrame(
        jpegBytes: ByteArray,
        mimeType: String = GeminiLiveProtocolCodec.DEFAULT_VIDEO_MIME_TYPE,
    ): Boolean {
        if (jpegBytes.isEmpty()) return false
        return sendWhenReady {
            GeminiLiveProtocolCodec.encodeRealtimeVideo(jpegBytes, mimeType)
        }
    }

    fun sendText(text: String): Boolean {
        if (text.isBlank()) return false
        return sendWhenReady {
            GeminiLiveProtocolCodec.encodeRealtimeText(text)
        }
    }

    fun sendHistoryTurns(
        messages: List<UIMessage>,
        turnComplete: Boolean = false,
    ): Boolean {
        val encoded = GeminiLiveProtocolCodec.encodeClientContent(messages, turnComplete) ?: return false
        return sendWhenReady { encoded }
    }

    fun sendToolResponses(responses: List<GeminiLiveToolResponse>): Boolean {
        if (responses.isEmpty()) return false
        return sendWhenReady {
            GeminiLiveProtocolCodec.encodeToolResponse(responses)
        }
    }

    fun close(code: Int = NORMAL_CLOSURE_CODE, reason: String = "Client closed") {
        val connectionToClose: LiveWebSocketConnection?
        val deferredToCancel: CompletableDeferred<Unit>?
        synchronized(stateLock) {
            if (closedByClient) return
            closedByClient = true
            activeGeneration += 1
            handshakeTimeoutJob?.cancel()
            handshakeTimeoutJob = null
            reconnectJob?.cancel()
            reconnectJob = null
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
        return runCatching { connection.send(payload) }.getOrDefault(false)
    }

    private suspend fun openConnection(generation: Long, isReconnect: Boolean) {
        val endpoint = try {
            withContext(ioDispatcher) {
                endpointProvider()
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

        val stillActive = synchronized(stateLock) {
            !closedByClient && activeGeneration == generation
        }
        if (!stillActive) return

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
        override fun onOpen(connection: LiveWebSocketConnection) {
            val resumptionHandle: String?
            synchronized(stateLock) {
                if (closedByClient || activeGeneration != generation) {
                    runCatching { connection.cancel() }
                    return
                }
                activeConnection = connection
                _state.value = GeminiLiveConnectionState.SetupPending
                resumptionHandle = latestResumptionHandle
                startHandshakeTimeoutLocked(generation, connection)
            }

            val setupPayload = GeminiLiveProtocolCodec.encodeSetup(
                config = config,
                modelResourceName = modelResourceName,
                resumptionHandle = resumptionHandle,
            )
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

            val decodedEvents = GeminiLiveProtocolCodec.decodeServerMessage(text)
            if (decodedEvents.isEmpty()) return

            var shouldReconnectForGoAway: String? = null
            decodedEvents.forEach { event ->
                when (event) {
                    is GeminiLiveEvent.SetupComplete -> {
                        val deferredToComplete = synchronized(stateLock) {
                            if (closedByClient || activeGeneration != generation) {
                                null
                            } else {
                                handshakeTimeoutJob?.cancel()
                                handshakeTimeoutJob = null
                                hasConnectedOnce = true
                                reconnectAttempts = 0
                                _state.value = GeminiLiveConnectionState.Ready
                                pendingConnectDeferred.also { pendingConnectDeferred = null }
                            }
                        }
                        deferredToComplete?.complete(Unit)
                        _events.tryEmit(event)
                    }

                    is GeminiLiveEvent.SessionResumptionUpdate -> {
                        synchronized(stateLock) {
                            if (!event.newHandle.isNullOrBlank()) {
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
                shouldReconnect = canAttemptReconnectLocked()
                if (!shouldReconnect) {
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
                    } else {
                        _state.value = GeminiLiveConnectionState.Closed(code = code, reason = reason)
                    }
                }
            }

            if (shouldReconnect) {
                scheduleReconnect(
                    fromGeneration = generation,
                    reason = "Socket closed ($code${if (reason.isNotBlank()) ": $reason" else ""})",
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
                allowReconnect = true,
            )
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
                        message = "Timed out waiting for Gemini Live setupComplete after ${handshakeTimeoutMillis}ms",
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
            activeConnection = null

            if (allowReconnect && canAttemptReconnectLocked()) {
                shouldReconnect = true
            } else {
                val resolvedError = if (
                    allowReconnect &&
                    hasConnectedOnce &&
                    config.enableSessionResumption &&
                    !latestResumptionHandle.isNullOrBlank() &&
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
                terminalError = resolvedError
                deferredToFail = pendingConnectDeferred
                pendingConnectDeferred = null
                _state.value = GeminiLiveConnectionState.Error(resolvedError)
            }
        }

        if (shouldReconnect) {
            scheduleReconnect(
                fromGeneration = generation,
                reason = throwable.message ?: "Connection failure",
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

    private fun canAttemptReconnectLocked(): Boolean {
        return hasConnectedOnce &&
            config.enableSessionResumption &&
            !latestResumptionHandle.isNullOrBlank() &&
            reconnectAttempts < maxReconnectAttempts
    }

    private fun scheduleReconnect(
        fromGeneration: Long,
        reason: String,
        closeOldGracefully: Boolean,
        immediate: Boolean,
    ) {
        val nextGeneration: Long
        val attempt: Int
        val oldConnection: LiveWebSocketConnection?

        synchronized(stateLock) {
            if (closedByClient || activeGeneration != fromGeneration) return
            if (!canAttemptReconnectLocked()) {
                val exhausted = GeminiLiveException(
                    code = GeminiLiveErrorCode.RECONNECT_EXHAUSTED,
                    message = "Gemini Live reconnect exhausted ($reason)",
                )
                _state.value = GeminiLiveConnectionState.Error(exhausted)
                _events.tryEmit(GeminiLiveEvent.Error(exhausted))
                return
            }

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
                    delay(delayMs)
                }
                val stillScheduled = synchronized(stateLock) {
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
        const val DEFAULT_MAX_RECONNECT_ATTEMPTS = 3
        private const val EVENT_BUFFER_CAPACITY = 256
        val DEFAULT_RECONNECT_DELAY_MILLIS: (Int) -> Long = { attempt ->
            when (attempt) {
                1 -> 500L
                2 -> 1_000L
                else -> 2_000L
            }
        }
    }
}
