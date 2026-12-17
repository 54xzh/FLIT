package me.rerere.ai.provider.providers.google.live

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.ProviderProxy
import me.rerere.ai.ui.UIMessage
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class GeminiLiveSessionTest {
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
        fun simulateFailure(t: Throwable) = listener.onFailure(this, t)
        fun simulateClosed(code: Int = 1006, reason: String = "abnormal") = listener.onClosed(this, code, reason)
    }

    private class FakeTransport(
        private val autoOpen: Boolean = true,
    ) : LiveWebSocketTransport {
        val connections = CopyOnWriteArrayList<FakeWebSocketConnection>()

        override fun connect(
            url: String,
            headers: Map<String, String>,
            listener: LiveWebSocketListener,
        ): LiveWebSocketConnection {
            val connection = FakeWebSocketConnection(url, headers, listener)
            connections += connection
            if (autoOpen) {
                connection.simulateOpen()
            }
            return connection
        }
    }

    private fun testEndpoint() = GeminiLiveEndpoint(
        url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=test",
        headers = emptyMap(),
        modelResourceName = "models/gemini-4-live",
    )

    @Test
    fun `Live 1 uses only Interactions even on resume and replacement`() = runBlocking {
        val transport = FakeTransport()
        val session = GeminiLiveClient(
            baseHttpClient = OkHttpClient(),
            transportFactory = { transport },
            ioDispatcher = Dispatchers.Unconfined,
            reconnectDelayMillis = { 0L },
        ).createSession(ProviderSetting.Google(apiKey = "k1", useInteractionsApi = false),
            GeminiLiveConfig(modelId = "gemini-live-1"))
        val start = async(Dispatchers.Unconfined) { session.connect() }
        val first = transport.connections.single()
        assertTrue(first.url.endsWith("/v1beta/interactions/live"))
        assertTrue(first.sentFrames.single().contains("interaction.create"))
        first.simulateMessage("""{"event_type":"interaction.created","interaction_id":"i1"}""")
        start.await()
        assertEquals("i1", session.currentResumptionHandle)
        assertTrue(session.sendAudio(byteArrayOf(1, 2)))
        assertTrue(session.sendAudioStreamEnd())
        assertTrue(session.sendText("hi"))
        assertTrue(session.sendVideoFrame(byteArrayOf(3)))
        assertEquals(listOf("input.audio.append", "input.audio.stop", "input", "input.video.append"),
            first.sentFrames.drop(1).map { ((jsonParser.parseToJsonElement(it) as JsonObject)["event_type"] as JsonPrimitive).content })
        session.updateRecoveryHistory(listOf(UIMessage.user("recent")))
        first.simulateMessage("""{"event_type":"interaction.requires_reconnection"}""")
        assertTrue(first.sentFrames.last().contains("interaction.disconnect"))
        val second = transport.connections[1]
        assertEquals(jsonParser.parseToJsonElement("""{"event_type":"interaction.connect","id":"i1"}"""),
            jsonParser.parseToJsonElement(second.sentFrames.single()))
        second.simulateMessage("""{"event_type":"interaction.connected"}""")
        assertEquals(GeminiLiveConnectionState.Ready, session.state.value)
        second.simulateClosed()
        transport.connections[2].simulateMessage("""{"event_type":"error","error":{"code":"not_found"}}""")
        val replacement = transport.connections[3]
        assertTrue(replacement.sentFrames.single().contains("recent"))
        replacement.simulateMessage("""{"event_type":"interaction.created","interaction_id":"i2"}""")
        assertEquals("i2", session.currentResumptionHandle)
        assertEquals(1, replacement.sentFrames.size)
        session.close()
        assertTrue(replacement.sentFrames.last().contains("interaction.complete"))
    }

    @Test
    fun `Interactions handshake errors fail immediately with the server message`() = runBlocking {
        val transport = FakeTransport()
        val session = GeminiLiveSession(
            config = GeminiLiveConfig("gemini-live-duplex-1"),
            endpointProvider = { testEndpoint() },
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val result = async(Dispatchers.Unconfined) { runCatching { session.connect() } }
        transport.connections.single().simulateMessage(
            """{"event_type":"error","error":{"code":"invalid_argument","message":"Unknown voice"}}"""
        )
        val error = withTimeout(1000) { result.await() }.exceptionOrNull() as GeminiLiveException
        assertEquals(GeminiLiveErrorCode.PROTOCOL_ERROR, error.code)
        assertTrue(error.message.contains("Unknown voice"))
        session.close()
    }

    @Test
    fun `rejected handle falls back to history before microphone and ignores old callbacks`() = runBlocking {
        val transport = FakeTransport()
        val session = GeminiLiveSession(
            config = GeminiLiveConfig(modelId = "gemini-4-live"),
            endpointProvider = { testEndpoint() },
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            reconnectDelayMillis = { 0L },
        )
        val start = async(Dispatchers.Unconfined) { session.connect() }
        val first = transport.connections.single()
        first.simulateMessage("""{"setupComplete":{}}""")
        start.await()
        session.updateRecoveryHistory(listOf(UIMessage.user("recent turn")))
        first.simulateMessage("""{"sessionResumptionUpdate":{"resumable":true,"newHandle":"expired"}}""")
        first.simulateClosed()
        val resume = transport.connections[1]
        assertTrue(resume.sentFrames.first().contains("expired"))
        resume.simulateClosed(1008, "invalid handle")
        val replacement = transport.connections[2]
        assertFalse(replacement.sentFrames.first().contains("expired"))
        resume.simulateMessage("""{"setupComplete":{}}""")
        assertFalse(session.sendAudio(byteArrayOf(1, 2)))
        replacement.simulateMessage("""{"setupComplete":{}}""")
        assertTrue(session.sendAudio(byteArrayOf(1, 2)))
        assertTrue(replacement.sentFrames[1].contains("recent turn"))
        assertTrue(replacement.sentFrames[2].contains("realtimeInput"))
        session.close()
    }

    @Test
    fun `send failures without handle recover on network availability and hangup cancels retry`() = runBlocking {
        val transport = FakeTransport()
        val session = GeminiLiveSession(
            config = GeminiLiveConfig(modelId = "gemini-4-live"),
            endpointProvider = { testEndpoint() },
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            reconnectDelayMillis = { 30_000L },
        )
        val start = async(Dispatchers.Unconfined) { session.connect() }
        val first = transport.connections.single()
        first.simulateMessage("""{"setupComplete":{}}""")
        start.await()
        first.closed = true
        repeat(2) { assertFalse(session.sendAudio(byteArrayOf(1, 2))) }
        assertEquals(GeminiLiveConnectionState.Ready, session.state.value)
        assertFalse(session.sendAudio(byteArrayOf(1, 2)))
        assertTrue(session.state.value is GeminiLiveConnectionState.Reconnecting)
        session.onNetworkAvailable()
        val second = transport.connections[1]
        second.simulateMessage("""{"setupComplete":{}}""")
        assertEquals(GeminiLiveConnectionState.Ready, session.state.value)
        second.simulateClosed()
        session.close()
        session.onNetworkAvailable()
        assertEquals(2, transport.connections.size)
    }

    @Test
    fun `recovery deadline cancels stalled socket and prevents late setup`() = runBlocking {
        val transport = FakeTransport()
        val session = GeminiLiveSession(
            config = GeminiLiveConfig(modelId = "gemini-4-live"),
            endpointProvider = { testEndpoint() },
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            recoveryTimeoutMillis = 150L,
            reconnectDelayMillis = { 0L },
        )
        val start = async(Dispatchers.Unconfined) { session.connect() }
        transport.connections.single().simulateMessage("""{"setupComplete":{}}""")
        start.await()
        transport.connections.single().simulateClosed()
        val socket = transport.connections[1]
        withTimeout(2_000L) { session.state.first { it is GeminiLiveConnectionState.Error } }
        socket.simulateMessage("""{"setupComplete":{}}""")
        assertTrue(socket.cancelled)
        assertTrue(session.state.value is GeminiLiveConnectionState.Error)
        session.close()
    }

    @Test
    fun `handshake sends setup waits for setupComplete and streams audio and interruption`() = runBlocking {
        val transport = FakeTransport(autoOpen = true)
        val session = GeminiLiveSession(
            config = GeminiLiveConfig(modelId = "gemini-4-live", voiceName = "Puck"),
            endpointProvider = { testEndpoint() },
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            handshakeTimeoutMillis = 5_000L,
            reconnectDelayMillis = { 0L },
        )

        // Sending before Ready must be rejected cleanly
        assertFalse(session.sendAudio(byteArrayOf(1, 2, 3, 4)))

        val receivedEvents = CopyOnWriteArrayList<GeminiLiveEvent>()
        val collector = launch(Dispatchers.Unconfined) {
            session.events.collect { receivedEvents += it }
        }

        val connectJob = async(Dispatchers.Unconfined) { session.connect() }

        assertEquals(1, transport.connections.size)
        val conn = transport.connections[0]
        assertEquals(GeminiLiveConnectionState.SetupPending, session.state.value)
        assertEquals(1, conn.sentFrames.size)
        val setupObj = (jsonParser.parseToJsonElement(conn.sentFrames[0]) as JsonObject)["setup"] as JsonObject
        assertEquals("models/gemini-4-live", (setupObj["model"] as JsonPrimitive).contentOrNull)

        // Complete handshake
        conn.simulateMessage("""{"setupComplete": {}}""")
        connectJob.await()
        assertEquals(GeminiLiveConnectionState.Ready, session.state.value)

        // Send audio, history, text, audioStreamEnd
        assertTrue(session.sendAudio(byteArrayOf(5, 6, 7, 8)))
        assertTrue(session.sendHistoryTurns(listOf(UIMessage.user("Context turn"))))
        assertTrue(session.sendText("Follow up"))
        assertTrue(session.sendAudioStreamEnd())
        assertEquals(5, conn.sentFrames.size)

        // Receive audio chunk + interrupted
        val outPcm = byteArrayOf(11, 22, 33, 44)
        val outB64 = Base64.getEncoder().encodeToString(outPcm)
        conn.simulateMessage(
            """{"serverContent": {"modelTurn": {"parts": [{"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "$outB64"}}]}, "interrupted": true}}"""
        )

        val audioEvent = receivedEvents.filterIsInstance<GeminiLiveEvent.AudioChunk>().single()
        assertArrayEquals(outPcm, audioEvent.pcmData)
        assertTrue(receivedEvents.any { it is GeminiLiveEvent.Interrupted })

        session.close()
        assertTrue(conn.closed)
        assertTrue(session.state.value is GeminiLiveConnectionState.Closed)
        collector.cancel()
    }

    @Test
    fun `GoAway automatically reconnects using latest sessionResumption handle`() = runBlocking {
        val transport = FakeTransport(autoOpen = true)
        val session = GeminiLiveSession(
            config = GeminiLiveConfig(
                modelId = "gemini-4-live",
                enableSessionResumption = true,
            ),
            endpointProvider = { testEndpoint() },
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            handshakeTimeoutMillis = 5_000L,
            reconnectDelayMillis = { 0L },
        )

        val connectJob = async(Dispatchers.Unconfined) { session.connect() }
        val conn1 = transport.connections[0]
        conn1.simulateMessage("""{"setupComplete": {}}""")
        connectJob.await()
        assertEquals(GeminiLiveConnectionState.Ready, session.state.value)

        // Server issues resumption handle
        conn1.simulateMessage("""{"sessionResumptionUpdate": {"newHandle": "handle-v2", "resumable": true}}""")
        assertEquals("handle-v2", session.currentResumptionHandle)

        // Server sends GoAway -> session must close conn1 and open conn2 with handle-v2
        conn1.simulateMessage("""{"goAway": {"timeLeft": "15s"}}""")

        withTimeout(2_000L) {
            while (transport.connections.size < 2) {
                kotlinx.coroutines.yield()
            }
        }
        assertTrue(conn1.closed)
        val conn2 = transport.connections[1]
        assertEquals(1, conn2.sentFrames.size)
        val setup2 = (jsonParser.parseToJsonElement(conn2.sentFrames[0]) as JsonObject)["setup"] as JsonObject
        val resumption = setup2["sessionResumption"] as JsonObject
        assertEquals("handle-v2", (resumption["handle"] as JsonPrimitive).contentOrNull)

        // Stale close callback from conn1 must not disrupt conn2
        conn1.simulateClosed(1000, "old socket")
        conn2.simulateMessage("""{"setupComplete": {}}""")
        assertEquals(GeminiLiveConnectionState.Ready, session.state.value)

        session.close()
    }

    @Test
    fun `unexpected failure retries up to maxReconnectAttempts then transitions to Error`() = runBlocking {
        val transport = FakeTransport(autoOpen = true)
        val session = GeminiLiveSession(
            config = GeminiLiveConfig(
                modelId = "gemini-4-live",
                enableSessionResumption = true,
                resumptionHandle = "initial-handle",
            ),
            endpointProvider = { testEndpoint() },
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            handshakeTimeoutMillis = 5_000L,
            maxReconnectAttempts = 2,
            reconnectDelayMillis = { 0L },
        )

        val connectJob = async(Dispatchers.Unconfined) { session.connect() }
        transport.connections[0].simulateMessage("""{"setupComplete": {}}""")
        connectJob.await()
        assertEquals(GeminiLiveConnectionState.Ready, session.state.value)

        // Drop active connection -> triggers attempt 1
        transport.connections[0].simulateFailure(IOException("network reset 1"))
        withTimeout(2_000L) {
            while (transport.connections.size < 2) kotlinx.coroutines.yield()
        }
        // Attempt 1 fails -> triggers attempt 2
        transport.connections[1].simulateFailure(IOException("network reset 2"))
        withTimeout(2_000L) {
            while (transport.connections.size < 3) kotlinx.coroutines.yield()
        }
        // Attempt 2 fails -> exhausted
        transport.connections[2].simulateFailure(IOException("network reset 3"))

        val finalState = withTimeout(2_000L) {
            session.state.first { it is GeminiLiveConnectionState.Error }
        } as GeminiLiveConnectionState.Error
        assertEquals(GeminiLiveErrorCode.RECONNECT_EXHAUSTED, finalState.code)

        session.close()
    }

    @Test
    fun `GeminiLiveClient configures WebSocket timeouts and pingInterval`() {
        val baseClient = OkHttpClient.Builder()
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
        val liveClient = GeminiLiveClient(
            baseHttpClient = baseClient,
            pingIntervalMillis = 15_000L,
        )

        val wsClient = liveClient.buildWebSocketClient(ProviderProxy.None)
        assertEquals(0, wsClient.readTimeoutMillis)
        assertEquals(0, wsClient.callTimeoutMillis)
        assertEquals(15_000, wsClient.pingIntervalMillis)

        // Default token provider is cached per proxy configuration
        val tp1 = liveClient.resolveTokenProvider(ProviderProxy.None)
        val tp2 = liveClient.resolveTokenProvider(ProviderProxy.None)
        assertTrue(tp1 === tp2)
    }

    @Test
    fun `connect can be retried after an initial failure without hanging`() = runBlocking {
        val transport = FakeTransport(autoOpen = true)
        val session = GeminiLiveSession(
            config = GeminiLiveConfig(modelId = "gemini-4-live"),
            endpointProvider = { testEndpoint() },
            transport = transport,
            ioDispatcher = Dispatchers.Unconfined,
            handshakeTimeoutMillis = 5_000L,
            reconnectDelayMillis = { 0L },
        )

        // First connect fails before setupComplete
        val firstAttempt = async(Dispatchers.Unconfined) {
            runCatching { session.connect() }
        }
        assertEquals(1, transport.connections.size)
        transport.connections[0].simulateFailure(IOException("transient handshake error"))
        val firstResult = withTimeout(2_000L) { firstAttempt.await() }
        assertTrue(firstResult.isFailure)
        assertTrue(session.state.value is GeminiLiveConnectionState.Error)

        // Retry connect opens a second socket and completes cleanly on setupComplete
        val secondAttempt = async(Dispatchers.Unconfined) { session.connect() }
        assertEquals(2, transport.connections.size)
        transport.connections[1].simulateMessage("""{"setupComplete": {}}""")
        withTimeout(2_000L) { secondAttempt.await() }
        assertEquals(GeminiLiveConnectionState.Ready, session.state.value)

        session.close()
    }
}
