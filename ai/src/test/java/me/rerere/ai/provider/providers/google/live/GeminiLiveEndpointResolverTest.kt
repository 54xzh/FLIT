package me.rerere.ai.provider.providers.google.live

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.AgentPlatformMode
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.GooglePlatform
import me.rerere.ai.provider.ProviderSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class GeminiLiveEndpointResolverTest {
    @Test
    fun `both Live 1 models use Interactions with header auth and preserve proxy prefix`() = runBlocking {
        listOf("v1", "v1beta/", "v1beta/interactions/live", GeminiLiveEndpointResolver.GEMINI_BIDI_PATH.drop(1))
            .forEach { path ->
                val setting = ProviderSetting.Google(apiKey = "k1", baseUrl = "https://proxy.test/google/$path")
                for (id in listOf("gemini-live-1", "gemini-live-duplex-1")) {
                    val endpoint = GeminiLiveEndpointResolver.resolve(setting, "models/$id",
                        listOf(CustomHeader("X-Proxy", "test"), CustomHeader("X-Goog-Api-Key", "stale")))
                    assertEquals("wss://proxy.test/google/v1beta/interactions/live", endpoint.url)
                    assertEquals(id, endpoint.modelResourceName)
                    assertEquals(mapOf("X-Proxy" to "test", "x-goog-api-key" to "k1"), endpoint.headers)
                }
            }
    }

    private val parser = Json { ignoreUnknownKeys = true }

    @Test
    fun `resolves Gemini Developer API default endpoint`() = runBlocking {
        val setting = ProviderSetting.Google(
            apiKey = "test-api-key",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            platform = GooglePlatform.GEMINI,
        )

        val endpoint = GeminiLiveEndpointResolver.resolve(
            providerSetting = setting,
            modelId = "gemini-4-live",
            customHeaders = listOf(CustomHeader("X-Custom", "1")),
        )

        assertEquals(
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=test-api-key",
            endpoint.url,
        )
        assertEquals("models/gemini-4-live", endpoint.modelResourceName)
        assertEquals(mapOf("X-Custom" to "1"), endpoint.headers)
    }

    @Test
    fun `resolves custom proxy baseUrl and ws scheme for http`() = runBlocking {
        val proxySetting = ProviderSetting.Google(
            apiKey = "k1",
            baseUrl = "https://gateway.example.com/gemini/v1beta/",
            platform = GooglePlatform.GEMINI,
        )
        val proxyEndpoint = GeminiLiveEndpointResolver.resolve(proxySetting, "gemini-4-live")
        assertEquals(
            "wss://gateway.example.com/gemini/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=k1",
            proxyEndpoint.url,
        )

        val localHttpSetting = ProviderSetting.Google(
            apiKey = "k2",
            baseUrl = "http://127.0.0.1:8080/v1beta",
            platform = GooglePlatform.GEMINI,
        )
        val localEndpoint = GeminiLiveEndpointResolver.resolve(localHttpSetting, "models/gemini-4-live")
        assertEquals(
            "ws://127.0.0.1:8080/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=k2",
            localEndpoint.url,
        )
        assertEquals("models/gemini-4-live", localEndpoint.modelResourceName)
    }

    @Test
    fun `fails fast when Gemini API key is missing`() = runBlocking {
        val setting = ProviderSetting.Google(apiKey = "   ", platform = GooglePlatform.GEMINI)
        try {
            GeminiLiveEndpointResolver.resolve(setting, "gemini-4-live")
            fail("Expected GeminiLiveException")
        } catch (e: GeminiLiveException) {
            assertEquals(GeminiLiveErrorCode.MISSING_API_KEY, e.code)
        }
    }

    @Test
    fun `resolves Agent Platform Standard endpoint using liveLocation override when location is global`() = runBlocking {
        val setting = ProviderSetting.Google(
            platform = GooglePlatform.AGENT_PLATFORM,
            agentPlatformMode = AgentPlatformMode.STANDARD,
            projectId = "demo-project",
            location = "global",
            liveLocation = "us-central1",
            serviceAccountEmail = "svc@demo-project.iam.gserviceaccount.com",
            privateKey = "-----BEGIN PRIVATE KEY-----\\nabc\\n-----END PRIVATE KEY-----",
        )

        var capturedEmail: String? = null
        var capturedPem: String? = null
        val endpoint = GeminiLiveEndpointResolver.resolve(
            providerSetting = setting,
            modelId = "gemini-4-live",
            fetchAccessToken = { email, pem ->
                capturedEmail = email
                capturedPem = pem
                "ya29.test-token"
            },
        )

        assertEquals("svc@demo-project.iam.gserviceaccount.com", capturedEmail)
        assertEquals("-----BEGIN PRIVATE KEY-----\nabc\n-----END PRIVATE KEY-----", capturedPem)
        assertEquals(
            "wss://us-central1-aiplatform.googleapis.com/ws/google.cloud.aiplatform.v1beta1.LlmBidiService/BidiGenerateContent",
            endpoint.url,
        )
        assertEquals(
            "projects/demo-project/locations/us-central1/publishers/google/models/gemini-4-live",
            endpoint.modelResourceName,
        )
        assertEquals("Bearer ya29.test-token", endpoint.headers["Authorization"])
    }

    @Test
    fun `rejects global or blank location on Agent Platform Standard`() = runBlocking {
        val globalSetting = ProviderSetting.Google(
            platform = GooglePlatform.AGENT_PLATFORM,
            agentPlatformMode = AgentPlatformMode.STANDARD,
            projectId = "demo-project",
            location = "global",
            liveLocation = "",
            serviceAccountEmail = "svc@demo-project.iam.gserviceaccount.com",
            privateKey = "pem",
        )

        try {
            GeminiLiveEndpointResolver.resolve(globalSetting, "gemini-4-live")
            fail("Expected INVALID_LOCATION")
        } catch (e: GeminiLiveException) {
            assertEquals(GeminiLiveErrorCode.INVALID_LOCATION, e.code)
        }
    }

    @Test
    fun `rejects blank projectId on Agent Platform Standard`() = runBlocking {
        val setting = ProviderSetting.Google(
            platform = GooglePlatform.AGENT_PLATFORM,
            agentPlatformMode = AgentPlatformMode.STANDARD,
            projectId = "  ",
            location = "us-central1",
            serviceAccountEmail = "svc@demo-project.iam.gserviceaccount.com",
            privateKey = "pem",
        )

        try {
            GeminiLiveEndpointResolver.resolve(setting, "gemini-4-live")
            fail("Expected MISSING_PROJECT_ID")
        } catch (e: GeminiLiveException) {
            assertEquals(GeminiLiveErrorCode.MISSING_PROJECT_ID, e.code)
        }
    }

    @Test
    fun `rejects Agent Platform Express mode with typed error`() = runBlocking {
        val expressSetting = ProviderSetting.Google(
            platform = GooglePlatform.AGENT_PLATFORM,
            agentPlatformMode = AgentPlatformMode.EXPRESS,
            apiKey = "express-key",
        )

        try {
            GeminiLiveEndpointResolver.resolve(expressSetting, "gemini-4-live")
            fail("Expected UNSUPPORTED_PLATFORM_MODE")
        } catch (e: GeminiLiveException) {
            assertEquals(GeminiLiveErrorCode.UNSUPPORTED_PLATFORM_MODE, e.code)
        }
    }

    @Test
    fun `ProviderSetting Google deserialization stays backwards compatible without liveLocation`() {
        val legacyJson = """
            {
              "type": "google",
              "name": "Google",
              "apiKey": "abc",
              "location": "global",
              "projectId": "p1"
            }
        """.trimIndent()
        val decoded = parser
            .decodeFromString(ProviderSetting.serializer(), legacyJson) as ProviderSetting.Google

        assertEquals("global", decoded.location)
        assertEquals("", decoded.liveLocation)
        assertEquals("p1", decoded.projectId)
    }
}
