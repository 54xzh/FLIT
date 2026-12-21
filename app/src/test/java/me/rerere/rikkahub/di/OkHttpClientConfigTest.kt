package me.rerere.rikkahub.di

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class OkHttpClientConfigTest {
    @Test
    fun applyAppNetworkDefaults_configuresPingIntervalAndDispatcherLimits() {
        val client = OkHttpClient.Builder()
            .applyAppNetworkDefaults()
            .build()

        assertEquals(TimeUnit.SECONDS.toMillis(20), client.connectTimeoutMillis.toLong())
        assertEquals(TimeUnit.MINUTES.toMillis(10), client.readTimeoutMillis.toLong())
        assertEquals(TimeUnit.SECONDS.toMillis(120), client.writeTimeoutMillis.toLong())
        assertEquals(
            TimeUnit.SECONDS.toMillis(DEFAULT_OKHTTP_PING_INTERVAL_SECONDS),
            client.pingIntervalMillis.toLong(),
        )
        assertEquals(30L, DEFAULT_OKHTTP_PING_INTERVAL_SECONDS)
        assertEquals(45L, DEFAULT_OKHTTP_CONNECTION_POOL_KEEP_ALIVE_SECONDS)
        assertEquals(DEFAULT_OKHTTP_MAX_REQUESTS, client.dispatcher.maxRequests)
        assertEquals(DEFAULT_OKHTTP_MAX_REQUESTS_PER_HOST, client.dispatcher.maxRequestsPerHost)
        assertTrue(client.retryOnConnectionFailure)
    }
}
