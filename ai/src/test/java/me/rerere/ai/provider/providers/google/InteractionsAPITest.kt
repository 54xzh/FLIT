package me.rerere.ai.provider.providers.google

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.AgentPlatformMode
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.GooglePlatform
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.providers.vertex.ServiceAccountTokenProvider
import me.rerere.ai.ui.GoogleThoughtMetadata
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.WebSearchStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.finishGoogleSearches
import me.rerere.ai.ui.metadataAs
import me.rerere.ai.ui.toMetadata
import me.rerere.ai.util.json
import me.rerere.ai.util.KeyRoulette
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractionsAPITest {

    private val interactionsAPI = InteractionsAPI(
        client = OkHttpClient(),
        keyRoulette = KeyRoulette.default(),
        serviceAccountTokenProvider = ServiceAccountTokenProvider(OkHttpClient()),
    )

    @Test
    fun `stream completion marker does not turn a completed response into an error`() {
        val tracker = InteractionsAPI.StepContextTracker()
        val events = listOf(
            """{"event_type":"step.start","index":0,"step":{"type":"model_output"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"text","text":"Hello"}}""",
            """{"event_type":"step.stop","index":0}""",
            """{"event_type":"interaction.completed","interaction":{"id":"v1_test","status":"completed","usage":{"total_tokens":2}}}""",
            "[DONE]",
        )

        val chunks = events.mapNotNull { data ->
            interactionsAPI.parseStreamEventData(data)?.let { event ->
                interactionsAPI.parseStreamMessageChunk(
                    jsonData = event,
                    eventType = event["event_type"]?.jsonPrimitive?.contentOrNull,
                    modelId = "gemini-2.5-pro",
                    rawResponse = data,
                    stepTracker = tracker,
                )
            }
        }

        assertTrue(chunks.any { chunk ->
            chunk.choices.any { choice ->
                choice.delta?.parts?.any { part -> part is UIMessagePart.Text && part.text == "Hello" } == true
            }
        })
        assertEquals("completed", chunks.last().finishReasons.single())
        assertEquals(2, chunks.last().usage?.totalTokens)
        assertThrows(IllegalStateException::class.java) {
            interactionsAPI.parseStreamEventData("[]")
        }
    }

    @Test
    fun `buildRequestBody should format system instruction, input steps, thinking and tools properly`() {
        val messages = listOf(
            UIMessage(
                role = MessageRole.SYSTEM,
                parts = listOf(UIMessagePart.Text("You are an AI assistant."))
            ),
            UIMessage(
                role = MessageRole.USER,
                parts = listOf(UIMessagePart.Text("Hello world!"))
            ),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Text("Hi there!"),
                    UIMessagePart.ToolCall(
                        toolCallId = "call_abc123",
                        toolName = "get_weather",
                        arguments = "{\"location\":\"Beijing\"}"
                    )
                )
            ),
            UIMessage(
                role = MessageRole.TOOL,
                parts = listOf(
                    UIMessagePart.ToolResult(
                        toolCallId = "call_abc123",
                        toolName = "get_weather",
                        content = JsonPrimitive("Sunny 25C"),
                        arguments = kotlinx.serialization.json.JsonObject(emptyMap()),
                    )
                )
            )
        )

        val params = TextGenerationParams(
            model = Model(
                modelId = "gemini-2.5-pro",
                abilities = listOf(ModelAbility.REASONING, ModelAbility.TOOL),
                tools = setOf(BuiltInTools.Search)
            ),
            temperature = 0.7f,
            reasoningLevel = ReasoningLevel.HIGH,
            tools = listOf(
                Tool(
                    name = "get_weather",
                    description = "Get current weather",
                    parameters = { null },
                    execute = { it }
                )
            )
        )

        val body = interactionsAPI.buildRequestBody(messages, params, stream = true)

        assertEquals("gemini-2.5-pro", body["model"]?.jsonPrimitive?.contentOrNull)
        assertEquals(false, body["store"]?.jsonPrimitive?.booleanOrNull)
        assertEquals(true, body["stream"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("You are an AI assistant.", body["system_instruction"]?.jsonPrimitive?.contentOrNull)

        val input = body["input"]?.jsonArray
        assertNotNull(input)
        assertEquals(4, input!!.size)

        // 1. User turn
        val userTurn = input[0].jsonObject
        assertEquals("user_input", userTurn["type"]?.jsonPrimitive?.contentOrNull)
        val userContent = userTurn["content"]?.jsonArray
        assertEquals("Hello world!", userContent?.get(0)?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull)

        // 2. Assistant text and tool call
        val assistantTextTurn = input[1].jsonObject
        assertEquals("model_output", assistantTextTurn["type"]?.jsonPrimitive?.contentOrNull)

        val assistantCallTurn = input[2].jsonObject
        assertEquals("function_call", assistantCallTurn["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("get_weather", assistantCallTurn["name"]?.jsonPrimitive?.contentOrNull)
        assertEquals("call_abc123", assistantCallTurn["id"]?.jsonPrimitive?.contentOrNull)

        // 3. Tool result formatted with result array
        val toolResultTurn = input[3].jsonObject
        assertEquals("function_result", toolResultTurn["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("get_weather", toolResultTurn["name"]?.jsonPrimitive?.contentOrNull)
        assertEquals("call_abc123", toolResultTurn["call_id"]?.jsonPrimitive?.contentOrNull)
        val toolResultContent = toolResultTurn["result"]?.jsonArray
        assertNotNull(toolResultContent)
        assertEquals(1, toolResultContent!!.size)
        assertEquals("text", toolResultContent[0].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Sunny 25C", toolResultContent[0].jsonObject["text"]?.jsonPrimitive?.contentOrNull)

        // 4. Generation Config with flat thinking_level & thinking_summaries
        val genConfig = body["generation_config"]?.jsonObject
        assertNotNull(genConfig)
        assertEquals("high", genConfig!!["thinking_level"]?.jsonPrimitive?.contentOrNull)
        assertEquals("auto", genConfig["thinking_summaries"]?.jsonPrimitive?.contentOrNull)

        // 5. Flat tools array containing both built-in search and custom function
        val tools = body["tools"]?.jsonArray
        assertNotNull(tools)
        assertEquals(2, tools!!.size)
        val searchTool = tools[0].jsonObject
        assertEquals("google_search", searchTool["type"]?.jsonPrimitive?.contentOrNull)
        val funcTool = tools[1].jsonObject
        assertEquals("function", funcTool["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("get_weather", funcTool["name"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Get current weather", funcTool["description"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `parseStreamMessageChunk handles thought and text steps with official fields`() {
        val tracker = InteractionsAPI.StepContextTracker()

        // 1. Thought step start (supports index-only without id)
        val stepStartJson = buildJsonObject {
            put("step", buildJsonObject {
                put("index", 0)
                put("type", "thought")
            })
        }
        interactionsAPI.parseStreamMessageChunk(
            jsonData = stepStartJson,
            eventType = "step.start",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker
        )
        assertEquals("thought", tracker.currentStepType)

        // 2. Thought delta using official thought_summary and thought_signature fields
        val thoughtSummaryJson = buildJsonObject {
            put("event_type", "step.delta")
            put("delta", buildJsonObject {
                put("type", "thought_summary")
                put("content", buildJsonObject {
                    put("type", "text")
                    put("text", "Analyzing the user query...")
                })
            })
        }
        val chunk2 = interactionsAPI.parseStreamMessageChunk(
            jsonData = thoughtSummaryJson,
            eventType = "step.delta",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker
        )
        assertNotNull(chunk2)
        val choice2 = chunk2!!.choices.first()
        val part2 = choice2.delta?.parts?.first()
        assertTrue(part2 is UIMessagePart.Reasoning)
        assertEquals("Analyzing the user query...", (part2 as UIMessagePart.Reasoning).reasoning)

        val thoughtSignatureJson = buildJsonObject {
            put("event_type", "step.delta")
            put("delta", buildJsonObject {
                put("type", "thought_signature")
                put("signature", "sig_xyz_123")
            })
        }
        val chunk2Sig = interactionsAPI.parseStreamMessageChunk(
            jsonData = thoughtSignatureJson,
            eventType = "step.delta",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker
        )
        assertNotNull(chunk2Sig)
        val part2Sig = chunk2Sig!!.choices.first().delta?.parts?.first()
        assertTrue(part2Sig is UIMessagePart.Reasoning)
        assertEquals("sig_xyz_123", part2Sig?.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)
        val rawThought = part2Sig?.metadataAs<GoogleThoughtMetadata>()?.interactionStep
        assertEquals("thought", rawThought?.get("type")?.jsonPrimitive?.contentOrNull)
        assertEquals("sig_xyz_123", rawThought?.get("signature")?.jsonPrimitive?.contentOrNull)
        assertEquals(
            "Analyzing the user query...",
            rawThought?.get("summary")?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("text")?.jsonPrimitive?.contentOrNull,
        )

        // 3. Model output step start
        val modelOutputStartJson = buildJsonObject {
            put("step", buildJsonObject {
                put("index", 1)
                put("type", "model_output")
            })
        }
        interactionsAPI.parseStreamMessageChunk(
            jsonData = modelOutputStartJson,
            eventType = "step.start",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker
        )
        assertEquals("model_output", tracker.currentStepType)

        // 4. Model output text delta
        val textDeltaJson = buildJsonObject {
            put("delta", buildJsonObject {
                put("text", "Hello, I am ready to help!")
            })
        }
        val chunk4 = interactionsAPI.parseStreamMessageChunk(
            jsonData = textDeltaJson,
            eventType = "step.delta",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker
        )
        assertNotNull(chunk4)
        val part4 = chunk4!!.choices.first().delta?.parts?.first()
        assertTrue(part4 is UIMessagePart.Text)
        assertEquals("Hello, I am ready to help!", (part4 as UIMessagePart.Text).text)

        // 5. Official interaction.completed event with nested interaction usage and status
        val interactionCompletedJson = buildJsonObject {
            put("event_type", "interaction.completed")
            put("interaction", buildJsonObject {
                put("id", "v1_completed_id")
                put("status", "completed")
                put("usage", buildJsonObject {
                    put("total_input_tokens", 100)
                    put("total_output_tokens", 50)
                    put("total_cached_tokens", 20)
                    put("total_tokens", 150)
                })
            })
        }
        val chunk5 = interactionsAPI.parseStreamMessageChunk(
            jsonData = interactionCompletedJson,
            eventType = "interaction.completed",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker
        )
        assertNotNull(chunk5)
        assertEquals("v1_completed_id", chunk5!!.id)
        assertEquals(100, chunk5.usage?.promptTokens)
        assertEquals(50, chunk5.usage?.completionTokens)
        assertEquals(20, chunk5.usage?.cachedTokens)
        assertEquals(150, chunk5.usage?.totalTokens)
        assertEquals("completed", chunk5.finishReasons.firstOrNull())
    }

    @Test
    fun `parseStreamMessageChunk handles streaming function_call with partial_arguments`() {
        val tracker = InteractionsAPI.StepContextTracker()

        // 1. Step start registers call_id and name, and carries empty arguments {}
        val functionCallStartJson = buildJsonObject {
            put("event_type", "step.start")
            put("step", buildJsonObject {
                put("index", 2)
                put("type", "function_call")
                put("call_id", "call_weather_999")
                put("name", "get_weather")
                put("arguments", buildJsonObject {})
            })
        }
        val startChunk = interactionsAPI.parseStreamMessageChunk(
            jsonData = functionCallStartJson,
            eventType = "step.start",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker
        )
        assertEquals("function_call", tracker.currentStepType)
        assertEquals("call_weather_999", tracker.currentFunctionCallId)
        assertEquals("get_weather", tracker.currentFunctionName)
        assertNotNull(startChunk)
        val startPart = startChunk!!.choices.first().delta?.parts?.first() as UIMessagePart.ToolCall
        assertEquals("", startPart.arguments)

        // 2. Step delta arrives with type "arguments_delta" and arguments string
        val functionCallDeltaJson = buildJsonObject {
            put("event_type", "step.delta")
            put("delta", buildJsonObject {
                put("type", "arguments_delta")
                put("arguments", "{\"location\": \"Tokyo\"}")
            })
        }
        val deltaChunk = interactionsAPI.parseStreamMessageChunk(
            jsonData = functionCallDeltaJson,
            eventType = "step.delta",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker
        )

        assertNotNull(deltaChunk)
        val deltaPart = deltaChunk!!.choices.first().delta?.parts?.first() as UIMessagePart.ToolCall
        assertEquals("get_weather", deltaPart.toolName)
        assertEquals("call_weather_999", deltaPart.toolCallId)
        assertEquals("{\"location\": \"Tokyo\"}", deltaPart.arguments)

        // 3. Merging start and delta must NOT produce {}{"location": "Tokyo"}
        val mergedPart = startPart.merge(deltaPart)
        assertEquals("{\"location\": \"Tokyo\"}", mergedPart.arguments)

        // 4. Defensive check: even if start was "{}" placeholder, merge replaces it
        val placeholderPart = startPart.copy(arguments = "{}")
        val mergedFromPlaceholder = placeholderPart.merge(deltaPart)
        assertEquals("{\"location\": \"Tokyo\"}", mergedFromPlaceholder.arguments)
    }

    @Test
    fun `parseNonStreamResponse keeps output media and top-level incomplete status`() {
        val nonStreamBody = buildJsonObject {
            put("id", "interaction_response_1")
            put("status", "incomplete")
            put("steps", buildJsonArray {
                add(buildJsonObject {
                    put("type", "thought")
                    put("signature", "sig_456")
                    put("summary", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "Planning response...")
                        })
                    })
                })
                add(buildJsonObject {
                    put("type", "function_call")
                    put("id", "call_789")
                    put("name", "search_tool")
                    put("arguments", buildJsonObject {
                        put("query", "Android 16 preview")
                    })
                })
                add(buildJsonObject {
                    put("type", "model_output")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "Let me search that for you.")
                        })
                        add(buildJsonObject {
                            put("type", "image")
                            put("data", "aW1hZ2U=")
                            put("mime_type", "image/jpeg")
                        })
                        add(buildJsonObject {
                            put("type", "audio")
                            put("data", "YXVkaW8=")
                            put("mime_type", "audio/wav")
                        })
                    })
                })
            })
            put("usage", buildJsonObject {
                put("total_input_tokens", 80)
                put("total_output_tokens", 30)
                put("total_cached_tokens", 10)
                put("total_tokens", 110)
            })
        }

        val result = interactionsAPI.parseNonStreamResponse(
            bodyJson = nonStreamBody,
            modelId = "gemini-2.5-pro",
            rawResponse = nonStreamBody.toString()
        )

        val choice = result.choices.first()
        val parts = choice.message?.parts
        assertNotNull(parts)
        assertEquals(5, parts!!.size)

        // Thought
        assertTrue(parts[0] is UIMessagePart.Reasoning)
        assertEquals("Planning response...", (parts[0] as UIMessagePart.Reasoning).reasoning)
        assertEquals("sig_456", parts[0].metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)
        assertEquals(
            nonStreamBody["steps"]?.jsonArray?.get(0),
            parts[0].metadataAs<GoogleThoughtMetadata>()?.interactionStep,
        )

        // Function call
        assertTrue(parts[1] is UIMessagePart.ToolCall)
        val toolCall = parts[1] as UIMessagePart.ToolCall
        assertEquals("search_tool", toolCall.toolName)
        assertEquals("call_789", toolCall.toolCallId)
        assertTrue(toolCall.arguments.contains("Android 16 preview"))

        // Text
        assertTrue(parts[2] is UIMessagePart.Text)
        assertEquals("Let me search that for you.", (parts[2] as UIMessagePart.Text).text)
        assertEquals("data:image/jpeg;base64,aW1hZ2U=", (parts[3] as UIMessagePart.Image).url)
        assertEquals("data:audio/wav;base64,YXVkaW8=", (parts[4] as UIMessagePart.Audio).url)

        // Usage
        assertNotNull(result.usage)
        assertEquals(80, result.usage?.promptTokens)
        assertEquals(30, result.usage?.completionTokens)
        assertEquals(10, result.usage?.cachedTokens)
        assertEquals(110, result.usage?.totalTokens)
        assertEquals("incomplete", choice.finishReason)
        assertEquals(setOf("incomplete"), result.finishReasons)
    }

    @Test
    fun `buildRequestBody preserves signed stateless interaction steps`() {
        val thought = buildJsonObject {
            put("type", "thought")
            put("signature", "thought-signature")
            put("summary", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", "I need to search first.")
                })
            })
        }
        val searchCall = buildJsonObject {
            put("type", "google_search_call")
            put("id", "search-1")
            put("signature", "search-call-signature")
            put("query", "Gemini Interactions API")
        }
        val searchResult = buildJsonObject {
            put("type", "google_search_result")
            put("call_id", "search-1")
            put("signature", "search-result-signature")
            put("result", buildJsonArray {})
        }
        val response = buildJsonObject {
            put("id", "interaction-response")
            put("status", "completed")
            put("steps", buildJsonArray {
                add(thought)
                add(searchCall)
                add(searchResult)
            })
        }

        val responseMessage = interactionsAPI.parseNonStreamResponse(
            bodyJson = response,
            modelId = "gemini-2.5-pro",
            rawResponse = response.toString(),
        ).choices.single().message!!
        val body = interactionsAPI.buildRequestBody(
            messages = listOf(
                UIMessage(
                    role = MessageRole.USER,
                    parts = listOf(UIMessagePart.Text("Search this.")),
                ),
                responseMessage,
            ),
            params = TextGenerationParams(model = Model(modelId = "gemini-2.5-pro")),
            stream = false,
        )

        val input = body["input"]?.jsonArray
        assertNotNull(input)
        assertEquals("user_input", input!![0].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals(response["steps"]?.jsonArray?.toList(), input.drop(1))
    }

    @Test
    fun `parseStreamMessageChunk keeps image and audio output`() {
        val tracker = InteractionsAPI.StepContextTracker()
        interactionsAPI.parseStreamMessageChunk(
            jsonData = buildJsonObject {
                put("step", buildJsonObject {
                    put("type", "model_output")
                    put("index", 0)
                })
            },
            eventType = "step.start",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker,
        )

        val image = interactionsAPI.parseStreamMessageChunk(
            jsonData = buildJsonObject {
                put("delta", buildJsonObject {
                    put("type", "image")
                    put("data", "aW1hZ2U=")
                    put("mime_type", "image/jpeg")
                })
            },
            eventType = "step.delta",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker,
        )?.choices?.single()?.delta?.parts?.single() as? UIMessagePart.Image
        assertEquals("data:image/jpeg;base64,aW1hZ2U=", image?.url)

        val audio = interactionsAPI.parseStreamMessageChunk(
            jsonData = buildJsonObject {
                put("delta", buildJsonObject {
                    put("type", "audio")
                    put("data", "YXVkaW8=")
                    put("mime_type", "audio/wav")
                })
            },
            eventType = "step.delta",
            modelId = "gemini-2.5-pro",
            rawResponse = "",
            stepTracker = tracker,
        )?.choices?.single()?.delta?.parts?.single() as? UIMessagePart.Audio
        assertEquals("data:audio/wav;base64,YXVkaW8=", audio?.url)
    }
    private fun parseEvents(vararg events: String): UIMessage {
        val tracker = InteractionsAPI.StepContextTracker()
        var message = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        events.forEach { raw ->
            val event = interactionsAPI.parseStreamEventData(raw) ?: return@forEach
            interactionsAPI.parseStreamMessageChunk(event, null, "gemini-4-argon", raw, tracker)
                ?.let { message += it }
        }
        return message
    }

    @Test
    fun `Argon interactions request enables summaries with legal levels`() {
        listOf(ReasoningLevel.AUTO to "medium", ReasoningLevel.OFF to "low", ReasoningLevel.HIGH to "high").forEach { (level, expected) ->
            val body = interactionsAPI.buildRequestBody(listOf(UIMessage.user("Hello")),
                TextGenerationParams(model = Model(modelId = "gemini-4-argon", abilities = listOf(ModelAbility.REASONING)), reasoningLevel = level), true)
            val config = body["generation_config"]?.jsonObject ?: error("Missing config")
            assertEquals("auto", config["thinking_summaries"]?.jsonPrimitive?.content)
            assertEquals(expected, config["thinking_level"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun `background Interactions requests choose the lowest documented thinking level`() {
        val cases = mapOf(
            "Gemini4hydrogen" to "low",
            "gemini-helium" to "minimal",
            "gemini-4-neon" to "low",
            "gemini-4-carbon" to "low",
            "gemini-carbon" to "low",
            "gemini-krypton" to "low",
            "gemini-3.8-flash" to "low",
            "gemini-3.1-pro-preview" to "low",
            "gemini-3.6-flash" to "minimal",
            "gemini-3.1-flash-image" to "minimal",
            "gemini-2.5-flash-lite" to null,
            "gemini-flash-latest" to null,
        )
        cases.forEach { (modelId, expected) ->
            val model = Model(modelId = modelId, abilities = listOf(ModelAbility.REASONING))
            val body = interactionsAPI.buildRequestBody(
                listOf(UIMessage.user("Hello")),
                TextGenerationParams(model = model),
                stream = false,
            )
            val config = body["generation_config"]?.jsonObject ?: error("Missing config")
            assertEquals(modelId, expected, config["thinking_level"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun `initial thought summary survives stop and repeated full snapshot without duplication`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"thought","summary":[{"type":"text","text":"Planning"}]}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"thought_signature","signature":"signed"}}""",
            """{"event_type":"step.stop","index":0,"step":{"type":"thought","summary":[{"type":"text","text":"Planning"}],"signature":"signed"}}""",
        )
        val thought = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Planning", thought.reasoning)
        assertNotNull(thought.finishedAt)
        assertEquals("signed", thought.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)
    }

    @Test
    fun `search call and result form one step and preserve complete signed history`() {
        val rawSteps = listOf(
            """{"type":"thought","summary":[{"type":"text","text":"Before search"}],"signature":"before"}""",
            """{"type":"google_search_call","id":"s1","arguments":{"queries":["Gemini Argon"]},"signature":"call-signature"}""",
            """{"type":"thought","summary":[{"type":"text","text":"After call"}],"signature":"after"}""",
            """{"type":"google_search_result","call_id":"s1","result":[{"search_suggestions":"<div>Google</div>"}],"signature":"result-signature"}""",
            """{"type":"model_output","content":[{"type":"text","text":"Answer","annotations":[{"type":"url_citation","title":"Google","url":"https://ai.google.dev/"}]}]}""",
        )
        val response = json.parseToJsonElement("{\"id\":\"v1_test\",\"status\":\"completed\",\"steps\":[" + rawSteps.joinToString(",") + "]}").jsonObject
        val message = interactionsAPI.parseNonStreamResponse(response, "gemini-4-argon", "").choices.single().message
            ?: error("Missing message")
        val search = message.parts.filterIsInstance<UIMessagePart.WebSearch>().single()
        assertEquals(listOf("Gemini Argon"), search.queries)
        assertEquals(WebSearchStatus.Completed, search.status)
        assertEquals(2, search.metadataAs<GoogleThoughtMetadata>()?.interactionSteps?.size)
        assertEquals(2, message.parts.filterIsInstance<UIMessagePart.Reasoning>().size)
        assertEquals(1, search.sources.size)
        val restored = json.decodeFromString<UIMessage>(json.encodeToString(UIMessage.serializer(), message))
        val request = interactionsAPI.buildRequestBody(listOf(restored), TextGenerationParams(model = Model(modelId = "gemini-4-argon")), false)
        assertEquals(rawSteps.map { json.parseToJsonElement(it) }, request["input"]?.jsonArray?.toList())
    }

    @Test
    fun `search completes only after result stop and late updates cannot reopen it`() {
        val tracker = InteractionsAPI.StepContextTracker()
        var message = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        val events = listOf(
            """{"event_type":"step.start","index":0,"step":{"type":"google_search_call","id":"s1"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"google_search_call","arguments":{"queries":["one","two"]}}}""",
            """{"event_type":"step.stop","index":0}""",
            """{"event_type":"step.start","index":1,"step":{"type":"google_search_result","call_id":"s1"}}""",
            """{"event_type":"step.delta","index":1,"delta":{"type":"google_search_result","signature":"result"}}""",
            """{"event_type":"step.stop","index":1}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"google_search_call","signature":"call"}}""",
        )
        events.forEachIndexed { index, raw ->
            interactionsAPI.parseStreamMessageChunk(json.parseToJsonElement(raw).jsonObject, null, "gemini-4-argon", raw, tracker)?.let { message += it }
            val search = message.parts.filterIsInstance<UIMessagePart.WebSearch>().single()
            assertEquals(if (index < 5) WebSearchStatus.Searching else WebSearchStatus.Completed, search.status)
        }
        assertEquals(listOf("one", "two"), message.parts.filterIsInstance<UIMessagePart.WebSearch>().single().queries)
    }

    @Test
    fun `annotations arrive separately and multiple searches keep shared sources`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"google_search_call","id":"s1","arguments":{"queries":["first"]}}}""",
            """{"event_type":"step.start","index":1,"step":{"type":"google_search_result","call_id":"s1"}}""",
            """{"event_type":"step.stop","index":1}""",
            """{"event_type":"step.start","index":2,"step":{"type":"google_search_call","id":"s2","arguments":{"queries":["second"]}}}""",
            """{"event_type":"step.start","index":3,"step":{"type":"google_search_result","call_id":"s2"}}""",
            """{"event_type":"step.stop","index":3}""",
            """{"event_type":"step.start","index":4,"step":{"type":"model_output"}}""",
            """{"event_type":"step.delta","index":4,"delta":{"type":"text","text":"中文回答"}}""",
            """{"event_type":"step.delta","index":4,"delta":{"type":"text_annotation_delta","annotations":[{"type":"url_citation","title":"Source","url":"https://example.com"}]}}""",
            """{"event_type":"interaction.completed","interaction":{"status":"completed"}}""",
        )
        assertEquals("中文回答", message.parts.filterIsInstance<UIMessagePart.Text>().single().text)
        assertEquals(1, message.annotations.size)
        val searches = message.parts.filterIsInstance<UIMessagePart.WebSearch>()
        assertEquals(2, searches.size)
        assertTrue(searches.all { it.sources.isEmpty() && it.status == WebSearchStatus.Completed })
    }

    @Test
    fun `failed search and unfinished call both stop loading`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"google_search_call","id":"failed"}}""",
            """{"event_type":"step.start","index":1,"step":{"type":"google_search_result","call_id":"failed"}}""",
            """{"event_type":"step.delta","index":1,"delta":{"type":"google_search_result","is_error":true}}""",
            """{"event_type":"step.start","index":2,"step":{"type":"google_search_call","id":"unfinished"}}""",
            """{"event_type":"interaction.completed","interaction":{"status":"incomplete"}}""",
        )
        assertTrue(message.parts.filterIsInstance<UIMessagePart.WebSearch>().all { it.status == WebSearchStatus.Failed && it.finishedAt != null })
    }

    @Test
    fun `thought fragments concatenate without extra line breaks`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"thought"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"thought_summary","content":{"type":"text","text":"I will "}}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"thought_summary","content":{"type":"text","text":"search now."}}}""",
            """{"event_type":"step.stop","index":0}""",
        )
        assertEquals("I will search now.", message.parts.filterIsInstance<UIMessagePart.Reasoning>().single().reasoning)
    }

    @Test
    fun `media and annotation snapshots replay the newest complete output`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"model_output"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"text","text":"Answer"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"image","data":"aW1hZ2U=","mime_type":"image/jpeg"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"audio","data":"YXVkaW8=","mime_type":"audio/wav"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"text_annotation_delta","annotations":[{"type":"url_citation","url":"https://example.com","title":"Source"}]}}""",
            """{"event_type":"step.stop","index":0}""",
        )
        assertEquals(1, message.parts.filterIsInstance<UIMessagePart.Audio>().size)
        val input = interactionsAPI.buildRequestBody(listOf(message), TextGenerationParams(model = Model(modelId = "gemini-4-argon")), false)["input"]?.jsonArray ?: error("Missing input")
        assertEquals(1, input.size)
        val content = input.single().jsonObject["content"]?.jsonArray ?: error("Missing content")
        assertEquals(3, content.size)
        assertEquals(1, content[0].jsonObject["annotations"]?.jsonArray?.size)
    }

    @Test
    fun `temporary search id is replaced and interrupted searches finish`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"google_search_call"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"google_search_call","id":"real-id","arguments":{"queries":["test"]}}}""",
        )
        val search = message.parts.filterIsInstance<UIMessagePart.WebSearch>().single()
        assertTrue(search.callId.endsWith(":real-id"))
        val finalized = message.finishGoogleSearches()
        val stoppedSearch = finalized.parts.filterIsInstance<UIMessagePart.WebSearch>().single()
        assertEquals(WebSearchStatus.Failed, stoppedSearch.status)
        assertEquals(search.metadata, stoppedSearch.metadata)
        assertNotNull(stoppedSearch.finishedAt)
    }

    @Test
    fun `late call identity joins a previously separate result without losing history`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"google_search_call","arguments":{"queries":["test"]}}}""",
            """{"event_type":"step.start","index":1,"step":{"type":"google_search_result","call_id":"linked"}}""",
            """{"event_type":"step.stop","index":1}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"google_search_call","id":"linked"}}""",
        )
        val search = message.parts.filterIsInstance<UIMessagePart.WebSearch>().single()
        assertEquals(WebSearchStatus.Completed, search.status)
        assertEquals(listOf("test"), search.queries)
        assertEquals(2, search.metadataAs<GoogleThoughtMetadata>()?.interactionSteps?.size)
    }

    @Test
    fun `incremental function arguments replay as a single signed call`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"f1","name":"lookup","arguments":{}}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"function_call","partial_arguments":"{\"q\":"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"function_call","partial_arguments":"\"Gemini\"}","signature":"signed"}}""",
            """{"event_type":"step.stop","index":0}""",
        )
        val call = message.parts.filterIsInstance<UIMessagePart.ToolCall>().single()
        assertEquals("{\"q\":\"Gemini\"}", call.arguments)
        val input = interactionsAPI.buildRequestBody(listOf(message), TextGenerationParams(model = Model(modelId = "gemini-4-argon")), false)["input"]?.jsonArray ?: error("Missing input")
        assertEquals(1, input.size)
        assertEquals("Gemini", input.single().jsonObject["arguments"]?.jsonObject?.get("q")?.jsonPrimitive?.content)
        assertEquals("signed", input.single().jsonObject["signature"]?.jsonPrimitive?.content)
    }

    @Test
    fun `search call is emitted while streaming before any result or completion event`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"thought","summary":[{"type":"text","text":"Planning"}]}}""",
            """{"event_type":"step.start","index":1,"step":{"type":"model_output","content":[{"type":"text","text":"Let me search."}]}}""",
            """{"event_type":"step.start","index":2,"step":{"type":"google_search_call","id":"s1","arguments":{"queries":["Gemini"]}}}""",
        )
        assertTrue(message.parts[0] is UIMessagePart.Reasoning)
        assertTrue(message.parts[1] is UIMessagePart.Text)
        val search = message.parts[2] as UIMessagePart.WebSearch
        assertEquals(WebSearchStatus.Searching, search.status)
        assertEquals(listOf("Gemini"), search.queries)
        assertEquals(null, search.finishedAt)
    }

    @Test
    fun `text stages remain around searches while raw output steps are replayed once`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"model_output"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"text","text":"先查资料"}}""",
            """{"event_type":"step.start","index":1,"step":{"type":"google_search_call","id":"s1","arguments":{"queries":["资料"]}}}""",
            """{"event_type":"step.start","index":2,"step":{"type":"google_search_result","call_id":"s1"}}""",
            """{"event_type":"step.stop","index":2}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"text","text":"查完整理"}}""",
            """{"event_type":"step.start","index":3,"step":{"type":"model_output"}}""",
            """{"event_type":"step.delta","index":3,"delta":{"type":"text","text":"最终回答"}}""",
        )
        val visible = message.parts.filterNot { it is UIMessagePart.Text && it.text.isEmpty() }
        assertEquals("先查资料", (visible[0] as UIMessagePart.Text).text)
        assertTrue(visible[1] is UIMessagePart.WebSearch)
        assertEquals("查完整理", (visible[2] as UIMessagePart.Text).text)
        assertEquals("最终回答", (visible[3] as UIMessagePart.Text).text)
        val replay = interactionsAPI.buildRequestBody(listOf(message), TextGenerationParams(model = Model(modelId = "gemini-4-argon")), true)["input"]?.jsonArray ?: error("Missing input")
        assertEquals(4, replay.size)
        assertEquals("先查资料查完整理", replay[0].jsonObject["content"]?.jsonArray?.single()?.jsonObject?.get("text")?.jsonPrimitive?.content)
        assertEquals("google_search_call", replay[1].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("google_search_result", replay[2].jsonObject["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("最终回答", replay[3].jsonObject["content"]?.jsonArray?.single()?.jsonObject?.get("text")?.jsonPrimitive?.content)
    }

    @Test
    fun `annotation only output from Agent Platform preserves citation in replay`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"model_output"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"text","text":"正文"}}""",
            """{"event_type":"step.start","index":1,"step":{"type":"model_output"}}""",
            """{"event_type":"step.delta","index":1,"delta":{"type":"text_annotation_delta","annotations":[{"type":"url_citation","url":"https://example.com","title":"Source"}]}}""",
        )
        assertEquals("正文", message.toContentText())
        assertEquals(1, message.annotations.size)
        val replay = interactionsAPI.buildRequestBody(listOf(message), TextGenerationParams(model = Model(modelId = "gemini-3.8-flash")), true)["input"]?.jsonArray ?: error("Missing input")
        assertEquals(2, replay.size)
        assertEquals("https://example.com", replay[1].jsonObject["content"]?.jsonArray?.single()?.jsonObject?.get("annotations")?.jsonArray?.single()?.jsonObject?.get("url")?.jsonPrimitive?.content)
    }

    @Test
    fun `buildUrl and transformRequest use x-goog-api-key for Gemini API and regional v1 hosts for Vertex`() = runBlocking {
        val geminiSetting = ProviderSetting.Google(
            platform = GooglePlatform.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/",
            apiKey = "secret-gemini-key",
        )
        val geminiUrl = interactionsAPI.buildUrl(geminiSetting)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/interactions", geminiUrl.toString())
        assertNull(geminiUrl.queryParameter("key"))

        val authedGeminiRequest = interactionsAPI.transformRequest(
            providerSetting = geminiSetting,
            request = Request.Builder().url(geminiUrl).build(),
        )
        assertEquals("secret-gemini-key", authedGeminiRequest.header("x-goog-api-key"))

        val vertexBase = ProviderSetting.Google(
            platform = GooglePlatform.AGENT_PLATFORM,
            agentPlatformMode = AgentPlatformMode.STANDARD,
            projectId = "my-project",
        )
        assertEquals(
            "https://aiplatform.googleapis.com/v1/projects/my-project/locations/global/interactions",
            interactionsAPI.buildUrl(vertexBase.copy(location = "global")).toString(),
        )
        assertEquals(
            "https://aiplatform.googleapis.com/v1/projects/my-project/locations/global/interactions",
            interactionsAPI.buildUrl(vertexBase.copy(location = " GLOBAL ")).toString(),
        )
        assertEquals(
            "https://aiplatform.us.rep.googleapis.com/v1/projects/my-project/locations/us/interactions",
            interactionsAPI.buildUrl(vertexBase.copy(location = "us")).toString(),
        )
        assertEquals(
            "https://aiplatform.us.rep.googleapis.com/v1/projects/my-project/locations/us/interactions",
            interactionsAPI.buildUrl(vertexBase.copy(location = " US ")).toString(),
        )
        assertEquals(
            "https://aiplatform.eu.rep.googleapis.com/v1/projects/my-project/locations/eu/interactions",
            interactionsAPI.buildUrl(vertexBase.copy(location = "eu")).toString(),
        )

        val expressSetting = ProviderSetting.Google(
            platform = GooglePlatform.AGENT_PLATFORM,
            agentPlatformMode = AgentPlatformMode.EXPRESS,
            apiKey = "express-key",
        )
        val expressUrl = interactionsAPI.buildUrl(expressSetting)
        assertEquals("express-key", expressUrl.queryParameter("key"))

        assertEquals(setOf("global", "us", "eu"), VERTEX_INTERACTIONS_LOCATIONS)
        assertFalse("us-central1" in VERTEX_INTERACTIONS_LOCATIONS)
    }

    @Test
    fun `buildRequestBody preserves JSON Schema keywords like enum const format and additionalProperties`() {
        val schema = InputSchema.Obj(
            properties = buildJsonObject {
                put("unit", buildJsonObject {
                    put("type", "string")
                    put("enum", buildJsonArray {
                        add(JsonPrimitive("celsius"))
                        add(JsonPrimitive("fahrenheit"))
                    })
                })
                put("version", buildJsonObject {
                    put("const", "v2")
                })
                put("date", buildJsonObject {
                    put("type", "string")
                    put("format", "date")
                })
                put("extra", buildJsonObject {
                    put("type", "object")
                    put("additionalProperties", false)
                })
            },
            required = listOf("unit"),
        )
        val body = interactionsAPI.buildRequestBody(
            messages = listOf(UIMessage.user("Weather in Paris")),
            params = TextGenerationParams(
                model = Model(modelId = "gemini-3.8-flash", abilities = listOf(ModelAbility.TOOL)),
                tools = listOf(
                    Tool(
                        name = "get_weather",
                        description = "Get weather",
                        parameters = { schema },
                        execute = { it },
                    )
                ),
            ),
            stream = true,
        )

        val paramsObj = body["tools"]?.jsonArray?.single()?.jsonObject?.get("parameters")?.jsonObject
        val properties = paramsObj?.get("properties")?.jsonObject
        assertEquals(
            listOf("celsius", "fahrenheit"),
            properties?.get("unit")?.jsonObject?.get("enum")?.jsonArray?.map { it.jsonPrimitive.content },
        )
        assertEquals("v2", properties?.get("version")?.jsonObject?.get("const")?.jsonPrimitive?.contentOrNull)
        assertEquals("date", properties?.get("date")?.jsonObject?.get("format")?.jsonPrimitive?.contentOrNull)
        assertEquals(false, properties?.get("extra")?.jsonObject?.get("additionalProperties")?.jsonPrimitive?.booleanOrNull)
    }

    @Test
    fun `buildRequestBody omits tools array when model only has non-Google built-in tools`() {
        val body = interactionsAPI.buildRequestBody(
            messages = listOf(UIMessage.user("Hi")),
            params = TextGenerationParams(
                model = Model(
                    modelId = "gemini-3.8-flash",
                    tools = setOf(BuiltInTools.ClaudeWebSearch, BuiltInTools.GrokWebSearch),
                ),
            ),
            stream = true,
        )

        assertFalse(body.containsKey("tools"))
    }

    @Test
    fun `image output model omits system_instruction and requests text and image response_format`() {
        val body = interactionsAPI.buildRequestBody(
            messages = listOf(
                UIMessage(role = MessageRole.SYSTEM, parts = listOf(UIMessagePart.Text("ignored"))),
                UIMessage.user("Draw a cat"),
            ),
            params = TextGenerationParams(
                model = Model(
                    modelId = "gemini-3.1-flash-image",
                    outputModalities = listOf(Modality.TEXT, Modality.IMAGE),
                ),
            ),
            stream = true,
        )

        assertFalse(body.containsKey("system_instruction"))
        assertFalse(body.containsKey("generation_config"))
        assertEquals(
            listOf("text", "image"),
            body["response_format"]?.jsonArray?.map { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull },
        )
    }

    @Test
    fun `user image upload preserves actual mime_type and supports http and https URIs`() {
        val body = interactionsAPI.buildRequestBody(
            messages = listOf(
                UIMessage(
                    role = MessageRole.USER,
                    parts = listOf(
                        UIMessagePart.Image("data:image/jpeg;base64,AAAA"),
                        UIMessagePart.Image("https://example.com/cat.webp"),
                        UIMessagePart.Image("http://example.com/dog.png"),
                    ),
                )
            ),
            params = TextGenerationParams(model = Model(modelId = "gemini-3.8-flash")),
            stream = false,
        )

        val content = body["input"]?.jsonArray?.single()?.jsonObject?.get("content")?.jsonArray
            ?: error("Missing content")
        assertEquals(3, content.size)
        assertEquals("image/jpeg", content[0].jsonObject["mime_type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("AAAA", content[0].jsonObject["data"]?.jsonPrimitive?.contentOrNull)
        assertEquals("https://example.com/cat.webp", content[1].jsonObject["uri"]?.jsonPrimitive?.contentOrNull)
        assertNull(content[1].jsonObject["data"])
        assertEquals("http://example.com/dog.png", content[2].jsonObject["uri"]?.jsonPrimitive?.contentOrNull)
        assertNull(content[2].jsonObject["data"])
    }

    @Test
    fun `parseUsage includes total_thought_tokens in completionTokens`() {
        val tracker = InteractionsAPI.StepContextTracker()
        val chunk = interactionsAPI.parseStreamMessageChunk(
            jsonData = buildJsonObject {
                put("event_type", "interaction.completed")
                put("interaction", buildJsonObject {
                    put("id", "v1_usage")
                    put("status", "completed")
                    put("usage", buildJsonObject {
                        put("total_input_tokens", 11)
                        put("total_output_tokens", 90)
                        put("total_thought_tokens", 245)
                        put("total_cached_tokens", 2)
                        put("total_tokens", 346)
                    })
                })
            },
            eventType = "interaction.completed",
            modelId = "gemini-3.8-flash",
            rawResponse = "",
            stepTracker = tracker,
        )
        assertNotNull(chunk?.usage)
        assertEquals(11, chunk?.usage?.promptTokens)
        assertEquals(335, chunk?.usage?.completionTokens)
        assertEquals(2, chunk?.usage?.cachedTokens)
        assertEquals(346, chunk?.usage?.totalTokens)

        val nonStream = interactionsAPI.parseNonStreamResponse(
            bodyJson = buildJsonObject {
                put("id", "int_usage")
                put("status", "completed")
                put("steps", buildJsonArray {})
                put("usage", buildJsonObject {
                    put("total_input_tokens", 10)
                    put("total_output_tokens", 5)
                    put("total_thought_tokens", 3)
                    put("total_tokens", 18)
                })
            },
            modelId = "gemini-3.8-flash",
            rawResponse = "",
        )
        assertEquals(8, nonStream.usage?.completionTokens)
    }

    @Test
    fun `missing step_start does not drop thought text or function_call deltas`() {
        val message = parseEvents(
            """{"event_type":"step.delta","index":0,"delta":{"type":"thought_summary","content":{"type":"text","text":"Thinking without start."}}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"thought_signature","signature":"sig-no-start"}}""",
            """{"event_type":"step.stop","index":0}""",
            """{"event_type":"step.delta","index":1,"delta":{"type":"text","text":"Hello without start."}}""",
            """{"event_type":"step.stop","index":1}""",
            """{"event_type":"step.delta","index":2,"delta":{"type":"arguments_delta","name":"get_weather","arguments":"{\"city\":"}}""",
            """{"event_type":"step.delta","index":2,"delta":{"type":"arguments_delta","arguments":"\"Tokyo\"}","signature":"fc-sig"}}""",
            """{"event_type":"step.stop","index":2}""",
        )

        val reasoning = message.parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        assertEquals("Thinking without start.", reasoning.reasoning)
        assertEquals("sig-no-start", reasoning.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)

        val text = message.parts.filterIsInstance<UIMessagePart.Text>().filter { it.text.isNotEmpty() }.single()
        assertEquals("Hello without start.", text.text)

        val call = message.parts.filterIsInstance<UIMessagePart.ToolCall>().single()
        assertTrue(call.toolCallId.isNotBlank())
        assertEquals("get_weather", call.toolName)
        assertEquals("""{"city":"Tokyo"}""", call.arguments)
        assertEquals("fc-sig", call.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)
        val storedStep = call.metadataAs<GoogleThoughtMetadata>()?.interactionSteps?.single()?.step
        assertEquals(call.toolCallId, storedStep?.get("id")?.jsonPrimitive?.contentOrNull)
        assertEquals("Tokyo", storedStep?.get("arguments")?.jsonObject?.get("city")?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `function_call without id gets stable fallback id so streaming arguments_delta do not split and replay matches`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"function_call","name":"search_docs","arguments":{}}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"arguments_delta","arguments":"{\"query\":\"kotlin"}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"arguments_delta","arguments":" coroutines\"}"}}""",
            """{"event_type":"step.stop","index":0}""",
        )

        val calls = message.parts.filterIsInstance<UIMessagePart.ToolCall>()
        assertEquals(1, calls.size)
        val call = calls.single()
        assertTrue(call.toolCallId.isNotBlank())
        assertTrue(call.toolCallId.endsWith(":tool-0"))
        assertEquals("""{"query":"kotlin coroutines"}""", call.arguments)

        val toolResultMessage = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult(
                    toolCallId = call.toolCallId,
                    toolName = call.toolName,
                    content = JsonPrimitive("ok"),
                    arguments = buildJsonObject { put("query", "kotlin coroutines") },
                )
            ),
        )
        val input = interactionsAPI.buildRequestBody(
            messages = listOf(UIMessage.user("find docs"), message, toolResultMessage),
            params = TextGenerationParams(model = Model(modelId = "gemini-3.8-flash")),
            stream = false,
        )["input"]?.jsonArray ?: error("Missing input")

        val replayedCall = input[1].jsonObject
        val replayedResult = input[2].jsonObject
        assertEquals("function_call", replayedCall["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals("function_result", replayedResult["type"]?.jsonPrimitive?.contentOrNull)
        assertEquals(call.toolCallId, replayedCall["id"]?.jsonPrimitive?.contentOrNull)
        assertEquals(call.toolCallId, replayedResult["call_id"]?.jsonPrimitive?.contentOrNull)
        assertEquals(
            "kotlin coroutines",
            replayedCall["arguments"]?.jsonObject?.get("query")?.jsonPrimitive?.contentOrNull,
        )
    }

    @Test
    fun `function_call handles initial non-empty arguments and stop snapshot without duplicating or losing arguments`() {
        val fromStart = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"fc_start","name":"ping","arguments":{"host":"example.com"}}}""",
            """{"event_type":"step.stop","index":0,"step":{"type":"function_call","id":"fc_start","name":"ping","arguments":{"host":"example.com"},"signature":"sig_start"}}""",
        )
        val startCall = fromStart.parts.filterIsInstance<UIMessagePart.ToolCall>().single()
        assertEquals("""{"host":"example.com"}""", startCall.arguments)
        assertEquals("sig_start", startCall.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)

        val fromStopOnly = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"fc_stop","name":"ping","arguments":{}}}""",
            """{"event_type":"step.stop","index":0,"step":{"type":"function_call","id":"fc_stop","name":"ping","arguments":{"host":"delayed.com"}}}""",
        )
        val stopCall = fromStopOnly.parts.filterIsInstance<UIMessagePart.ToolCall>().single()
        assertEquals("""{"host":"delayed.com"}""", stopCall.arguments)
    }

    @Test
    fun `unpaired server tool calls and orphan results are not replayed`() {
        val message = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"google_search_call","id":"paired","arguments":{"queries":["ok"]},"signature":"sig-call"}}""",
            """{"event_type":"step.start","index":1,"step":{"type":"google_search_result","call_id":"paired","signature":"sig-res"}}""",
            """{"event_type":"step.stop","index":1}""",
            """{"event_type":"step.start","index":2,"step":{"type":"google_search_call","id":"interrupted","arguments":{"queries":["cut off"]}}}""",
            """{"event_type":"step.start","index":3,"step":{"type":"url_context_call","id":"url_interrupted","arguments":{"urls":["https://example.com"]}}}""",
            """{"event_type":"step.start","index":4,"step":{"type":"google_search_result","call_id":"missing_call"}}""",
            """{"event_type":"step.stop","index":4}""",
            """{"event_type":"step.start","index":5,"step":{"type":"model_output"}}""",
            """{"event_type":"step.delta","index":5,"delta":{"type":"text","text":"Answer"}}""",
        )

        val input = interactionsAPI.buildRequestBody(
            messages = listOf(message),
            params = TextGenerationParams(model = Model(modelId = "gemini-3.8-flash")),
            stream = false,
        )["input"]?.jsonArray ?: error("Missing input")

        assertEquals(
            listOf("google_search_call", "google_search_result", "model_output"),
            input.map { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull },
        )
        assertEquals("paired", input[0].jsonObject["id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("paired", input[1].jsonObject["call_id"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `replayed function_call id reconciles with downstream updated ToolCall toolCallId`() {
        val streamed = parseEvents(
            """{"event_type":"step.start","index":0,"step":{"type":"function_call","id":"original_id","name":"lookup","arguments":{}}}""",
            """{"event_type":"step.delta","index":0,"delta":{"type":"arguments_delta","arguments":"{\"q\":\"test\"}","signature":"fc-sig"}}""",
            """{"event_type":"step.stop","index":0}""",
        )
        val updatedAssistant = streamed.copy(
            parts = streamed.parts.map { part ->
                if (part is UIMessagePart.ToolCall) part.copy(toolCallId = "gen_override_42") else part
            }
        )
        val toolResult = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult(
                    toolCallId = "gen_override_42",
                    toolName = "lookup",
                    content = JsonPrimitive("done"),
                    arguments = buildJsonObject { put("q", "test") },
                )
            ),
        )

        val input = interactionsAPI.buildRequestBody(
            messages = listOf(UIMessage.user("go"), updatedAssistant, toolResult),
            params = TextGenerationParams(model = Model(modelId = "gemini-3.8-flash")),
            stream = false,
        )["input"]?.jsonArray ?: error("Missing input")

        val replayedCall = input[1].jsonObject
        val replayedResult = input[2].jsonObject
        assertEquals("gen_override_42", replayedCall["id"]?.jsonPrimitive?.contentOrNull)
        assertEquals("fc-sig", replayedCall["signature"]?.jsonPrimitive?.contentOrNull)
        assertEquals("gen_override_42", replayedResult["call_id"]?.jsonPrimitive?.contentOrNull)
    }
}
