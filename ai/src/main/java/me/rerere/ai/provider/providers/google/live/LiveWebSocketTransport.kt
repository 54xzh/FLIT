package me.rerere.ai.provider.providers.google.live

import me.rerere.ai.util.stringSafe
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.atomic.AtomicReference

/**
 * Abstraction over a live WebSocket connection so [GeminiLiveSession] can be unit-tested
 * deterministically without real network I/O.
 */
interface LiveWebSocketConnection {
    fun send(text: String): Boolean
    fun close(code: Int = 1000, reason: String? = null): Boolean
    fun cancel()
}

interface LiveWebSocketListener {
    fun onOpen(connection: LiveWebSocketConnection)
    fun onTextMessage(connection: LiveWebSocketConnection, text: String)
    fun onClosing(connection: LiveWebSocketConnection, code: Int, reason: String)
    fun onClosed(connection: LiveWebSocketConnection, code: Int, reason: String)
    fun onFailure(
        connection: LiveWebSocketConnection,
        throwable: Throwable,
        responseCode: Int? = null,
        responseBody: String? = null,
    )
}

interface LiveWebSocketTransport {
    fun connect(
        url: String,
        headers: Map<String, String>,
        listener: LiveWebSocketListener,
    ): LiveWebSocketConnection
}

class OkHttpLiveWebSocketTransport(
    private val client: OkHttpClient,
) : LiveWebSocketTransport {
    override fun connect(
        url: String,
        headers: Map<String, String>,
        listener: LiveWebSocketListener,
    ): LiveWebSocketConnection {
        val requestBuilder = Request.Builder().url(url)
        headers.forEach { (name, value) ->
            if (name.isNotBlank()) {
                requestBuilder.addHeader(name, value)
            }
        }

        val connectionRef = AtomicReference<OkHttpLiveWebSocketConnection?>(null)
        fun connectionFor(webSocket: WebSocket): OkHttpLiveWebSocketConnection {
            connectionRef.get()?.let { return it }
            val created = OkHttpLiveWebSocketConnection(webSocket)
            return if (connectionRef.compareAndSet(null, created)) {
                created
            } else {
                connectionRef.get() ?: created
            }
        }

        val webSocket = client.newWebSocket(
            requestBuilder.build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    listener.onOpen(connectionFor(webSocket))
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    listener.onTextMessage(connectionFor(webSocket), text)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    // Gemini Live API frequently delivers JSON frames as UTF-8 binary messages.
                    listener.onTextMessage(connectionFor(webSocket), bytes.utf8())
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    listener.onClosing(connectionFor(webSocket), code, reason)
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    listener.onClosed(connectionFor(webSocket), code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val body = runCatching { response?.body?.stringSafe() }.getOrNull()
                    listener.onFailure(
                        connection = connectionFor(webSocket),
                        throwable = t,
                        responseCode = response?.code,
                        responseBody = body,
                    )
                }
            },
        )
        return connectionFor(webSocket)
    }

    private class OkHttpLiveWebSocketConnection(
        private val delegate: WebSocket,
    ) : LiveWebSocketConnection {
        override fun send(text: String): Boolean = delegate.send(text)

        override fun close(code: Int, reason: String?): Boolean = delegate.close(code, reason)

        override fun cancel() {
            delegate.cancel()
        }
    }
}
