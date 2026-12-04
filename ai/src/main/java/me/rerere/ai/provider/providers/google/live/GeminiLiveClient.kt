package me.rerere.ai.provider.providers.google.live

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import me.rerere.ai.provider.ProviderProxy
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.vertex.ServiceAccountTokenProvider
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.configureClientWithProxy
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Factory and client entry point for Gemini Live API (`BidiGenerateContent`) sessions.
 *
 * Configures proxy support via [configureClientWithProxy], disables read/call timeouts
 * for long-lived WebSocket streams, and enables periodic ping keepalives.
 */
class GeminiLiveClient(
    private val baseHttpClient: OkHttpClient,
    private val keyRoulette: KeyRoulette = KeyRoulette.default(),
    private val serviceAccountTokenProvider: ServiceAccountTokenProvider? = null,
    private val transportFactory: ((OkHttpClient) -> LiveWebSocketTransport)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pingIntervalMillis: Long = DEFAULT_PING_INTERVAL_MILLIS,
    private val handshakeTimeoutMillis: Long = GeminiLiveSession.DEFAULT_HANDSHAKE_TIMEOUT_MILLIS,
    private val maxReconnectAttempts: Int = GeminiLiveSession.DEFAULT_MAX_RECONNECT_ATTEMPTS,
    private val reconnectDelayMillis: (Int) -> Long = GeminiLiveSession.DEFAULT_RECONNECT_DELAY_MILLIS,
) {
    private val defaultTokenProviders = ConcurrentHashMap<ProviderProxy, ServiceAccountTokenProvider>()

    internal fun buildWebSocketClient(proxy: ProviderProxy): OkHttpClient {
        return baseHttpClient
            .configureClientWithProxy(proxy)
            .newBuilder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(pingIntervalMillis, TimeUnit.MILLISECONDS)
            .build()
    }

    internal fun resolveTokenProvider(proxy: ProviderProxy): ServiceAccountTokenProvider {
        serviceAccountTokenProvider?.let { return it }
        return defaultTokenProviders.computeIfAbsent(proxy) { targetProxy ->
            ServiceAccountTokenProvider(baseHttpClient.configureClientWithProxy(targetProxy))
        }
    }

    /**
     * Creates a new [GeminiLiveSession] in [GeminiLiveConnectionState.Idle] state so callers
     * can start collecting [GeminiLiveSession.events] and [GeminiLiveSession.state] before
     * calling [GeminiLiveSession.connect].
     */
    fun createSession(
        providerSetting: ProviderSetting.Google,
        config: GeminiLiveConfig,
    ): GeminiLiveSession {
        val wsHttpClient = buildWebSocketClient(providerSetting.proxy)
        val transport = transportFactory?.invoke(wsHttpClient)
            ?: OkHttpLiveWebSocketTransport(wsHttpClient)
        val tokenProvider = resolveTokenProvider(providerSetting.proxy)

        return GeminiLiveSession(
            config = config,
            endpointProvider = {
                GeminiLiveEndpointResolver.resolve(
                    providerSetting = providerSetting,
                    modelId = config.modelId,
                    customHeaders = config.customHeaders,
                    keyRoulette = keyRoulette,
                    fetchAccessToken = { email, privateKeyPem ->
                        tokenProvider.fetchAccessToken(
                            serviceAccountEmail = email,
                            privateKeyPem = privateKeyPem,
                        )
                    },
                )
            },
            transport = transport,
            ioDispatcher = ioDispatcher,
            handshakeTimeoutMillis = handshakeTimeoutMillis,
            maxReconnectAttempts = maxReconnectAttempts,
            reconnectDelayMillis = reconnectDelayMillis,
        )
    }

    /**
     * Convenience helper that creates a session and suspends until the server responds
     * with `setupComplete`.
     */
    suspend fun connect(
        providerSetting: ProviderSetting.Google,
        config: GeminiLiveConfig,
    ): GeminiLiveSession {
        val session = createSession(providerSetting = providerSetting, config = config)
        try {
            session.connect()
            return session
        } catch (e: Throwable) {
            session.close(reason = "Initial connect failed")
            throw e
        }
    }

    companion object {
        const val DEFAULT_PING_INTERVAL_MILLIS = 20_000L
    }
}
