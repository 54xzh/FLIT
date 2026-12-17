package me.rerere.ai.provider.providers.openai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelListingTest {
    @Test
    fun modelListingUsesTheSameHeadersForEveryHost() {
        for (host in listOf("example.org", "api.example.com")) {
            val request = modelListRequest("https://$host/v1/models", "test")
            assertEquals("deepseek-harness/compatible FLIT", request.header("User-Agent"))
            assertEquals("application/json", request.header("Accept"))
            assertEquals("Bearer test", request.header("Authorization"))
        }
    }

    @Test
    fun extractsOnlyTheSuffixOfTheExactDisplayName() {
        for (label in listOf("routing group", "ChatGPT", "WorkBuddy AI", "CodeArts")) {
            val entry = Json.parseToJsonElement(
                """{"display_name":"Test · V2","name":"Test · V2 · $label","owned_by":"codearts"}"""
            ).jsonObject
            assertEquals(label, entry.channelLabel())
        }
    }

    @Test
    fun unrelatedNamesAndMissingFieldsFallBackToOwner() {
        for (body in listOf(
            """{"display_name":"A","name":"B · channel"}""",
            """{"name":"A · channel"}""",
            """{"display_name":"A","name":"A · "}""",
            """{"display_name":"A","name":{}}""",
        )) {
            assertNull(Json.parseToJsonElement(body).jsonObject.channelLabel())
        }
    }
}
