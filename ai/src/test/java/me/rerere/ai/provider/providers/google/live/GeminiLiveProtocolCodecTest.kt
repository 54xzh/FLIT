package me.rerere.ai.provider.providers.google.live

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GeminiLiveProtocolCodecTest {
    private val parser = Json { ignoreUnknownKeys = true }

    @Test
    fun `Live Interactions uses model specific reasoning and flat tools`() {
        for (model in LiveInteractionModel.entries) {
            val config = GeminiLiveConfig(
                modelId = model.id,
                systemInstruction = "Be concise.",
                voiceName = "Aoede",
                thinkingLevel = ReasoningLevel.OFF,
                builtInTools = setOf(BuiltInTools.Search),
            )
            val frame = LiveInteractionsCodec.create(config, model, emptyList())
            val root = parser.parseToJsonElement(frame) as JsonObject
            assertEquals(JsonPrimitive(model.id), root["model"])
            assertEquals(JsonPrimitive(false), root["store"])
            assertEquals(JsonPrimitive("Be concise."), root["system_instruction"])
            assertFalse(root.containsKey("input"))
            val generation = root["generation_config"] as JsonObject
            val level = if (model == LiveInteractionModel.DUPLEX_1) "low" else "minimal"
            assertEquals(JsonPrimitive(level), generation["thinking_level"])
            assertEquals(parser.parseToJsonElement("""[{"voice":"Aoede"}]"""), generation["speech_config"])
            assertEquals(parser.parseToJsonElement("""[{"type":"google_search"}]"""), root["tools"])
        }
    }

    @Test
    fun `Live Interactions distinguishes speech segments from idle and handles tool events`() {
        fun decode(event: String) = LiveInteractionsCodec.decode(event).single()
        assertEquals(GeminiLiveEvent.GenerationComplete, decode("""{"event_type":"output.audio.stop"}"""))
        assertEquals(GeminiLiveEvent.TurnComplete, decode("""{"event_type":"interaction.status_update","status":"idle"}"""))
        assertEquals(GeminiLiveEvent.Interrupted, decode("""{"event_type":"output.interrupted"}"""))
        assertTrue(LiveInteractionsCodec.decode("""{"event_type":"output.audio.append","data":"%"}""").isEmpty())
        val call = decode("""{"event_type":"function_call","call_id":"c","name":"foo","arguments":{"a":1}}""")
            as GeminiLiveEvent.ToolCallRequested
        assertEquals(JsonPrimitive(1), call.calls.single().args["a"])
        val result = LiveInteractionsCodec.toolResult(GeminiLiveToolResponse("c", "foo", buildJsonObject { put("ok", true) }))
        assertEquals(
            parser.parseToJsonElement("""{"event_type":"function_result","call_id":"c","name":"foo","is_error":false,"result":{"ok":true}}"""),
            parser.parseToJsonElement(result),
        )
    }

    @Test
    fun `encodeSetup builds complete Gemini Developer API setup frame`() {
        val weatherTool = Tool(
            name = "get_weather",
            description = "Get current weather",
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("city", buildJsonObject {
                            put("type", "string")
                            put("format", "city-name")
                        })
                    },
                    required = listOf("city"),
                )
            },
            execute = { JsonObject(emptyMap()) },
        )
        val config = GeminiLiveConfig(
            modelId = "gemini-4-live",
            systemInstruction = "Be concise and helpful.",
            responseModalities = listOf("AUDIO"),
            voiceName = "Aoede",
            thinkingLevel = ReasoningLevel.OFF,
            enableInputTranscription = true,
            enableOutputTranscription = true,
            enableContextWindowCompression = true,
            enableSessionResumption = true,
            resumptionHandle = "handle-123",
            tools = listOf(weatherTool),
            builtInTools = setOf(BuiltInTools.Search),
        )

        val raw = GeminiLiveProtocolCodec.encodeSetup(
            config = config,
            modelResourceName = "models/gemini-4-live",
        )
        val root = parser.parseToJsonElement(raw) as JsonObject
        val setup = root["setup"] as JsonObject

        assertEquals("models/gemini-4-live", (setup["model"] as JsonPrimitive).contentOrNull)

        val genConfig = setup["generationConfig"] as JsonObject
        val modalities = (genConfig["responseModalities"] as JsonArray).map { (it as JsonPrimitive).contentOrNull }
        assertEquals(listOf("AUDIO"), modalities)

        val voiceName = (((genConfig["speechConfig"] as JsonObject)["voiceConfig"] as JsonObject)
            ["prebuiltVoiceConfig"] as JsonObject)["voiceName"] as JsonPrimitive
        assertEquals("Aoede", voiceName.contentOrNull)

        val thinkingConfig = genConfig["thinkingConfig"] as JsonObject
        assertEquals("minimal", (thinkingConfig["thinkingLevel"] as JsonPrimitive).contentOrNull)

        val sysParts = (setup["systemInstruction"] as JsonObject)["parts"] as JsonArray
        assertEquals("Be concise and helpful.", ((sysParts[0] as JsonObject)["text"] as JsonPrimitive).contentOrNull)

        assertNotNull(setup["inputAudioTranscription"] as? JsonObject)
        assertNotNull(setup["outputAudioTranscription"] as? JsonObject)
        assertNotNull((setup["contextWindowCompression"] as JsonObject)["slidingWindow"] as? JsonObject)
        assertEquals(
            "handle-123",
            ((setup["sessionResumption"] as JsonObject)["handle"] as JsonPrimitive).contentOrNull,
        )

        val tools = setup["tools"] as JsonArray
        assertEquals(2, tools.size)
        val decl = ((tools[0] as JsonObject)["functionDeclarations"] as JsonArray)[0] as JsonObject
        assertEquals("get_weather", (decl["name"] as JsonPrimitive).contentOrNull)
        val citySchema = ((decl["parameters"] as JsonObject)["properties"] as JsonObject)["city"] as JsonObject
        assertFalse(citySchema.containsKey("format"))
        assertNotNull((tools[1] as JsonObject)["googleSearch"] as? JsonObject)
    }

    @Test
    fun `encodeSetup supports Agent Platform model resource name and omits disabled blocks`() {
        val config = GeminiLiveConfig(
            modelId = "gemini-4-live",
            thinkingLevel = ReasoningLevel.HIGH,
            enableInputTranscription = false,
            enableOutputTranscription = false,
            enableContextWindowCompression = false,
            enableSessionResumption = false,
        )

        val raw = GeminiLiveProtocolCodec.encodeSetup(
            config = config,
            modelResourceName = "projects/my-proj/locations/us-central1/publishers/google/models/gemini-4-live",
        )
        val setup = (parser.parseToJsonElement(raw) as JsonObject)["setup"] as JsonObject

        assertEquals(
            "projects/my-proj/locations/us-central1/publishers/google/models/gemini-4-live",
            (setup["model"] as JsonPrimitive).contentOrNull,
        )
        val thinkingConfig = (setup["generationConfig"] as JsonObject)["thinkingConfig"] as JsonObject
        assertEquals("high", (thinkingConfig["thinkingLevel"] as JsonPrimitive).contentOrNull)
        assertNull(setup["inputAudioTranscription"])
        assertNull(setup["outputAudioTranscription"])
        assertNull(setup["contextWindowCompression"])
        assertNull(setup["sessionResumption"])
        assertNull(setup["systemInstruction"])
    }

    @Test
    fun `realtimeInput encoders use non-deprecated audio video text and audioStreamEnd fields`() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val audioRoot = parser.parseToJsonElement(GeminiLiveProtocolCodec.encodeRealtimeAudio(pcm)) as JsonObject
        val audioRt = audioRoot["realtimeInput"] as JsonObject
        assertFalse(audioRt.containsKey("mediaChunks"))
        val audioObj = audioRt["audio"] as JsonObject
        assertEquals("audio/pcm;rate=16000", (audioObj["mimeType"] as JsonPrimitive).contentOrNull)
        assertArrayEquals(pcm, Base64.getDecoder().decode((audioObj["data"] as JsonPrimitive).content))

        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val videoRoot = parser.parseToJsonElement(GeminiLiveProtocolCodec.encodeRealtimeVideo(jpeg)) as JsonObject
        val videoRt = videoRoot["realtimeInput"] as JsonObject
        assertFalse(videoRt.containsKey("mediaChunks"))
        val videoObj = videoRt["video"] as JsonObject
        assertEquals("image/jpeg", (videoObj["mimeType"] as JsonPrimitive).contentOrNull)
        assertArrayEquals(jpeg, Base64.getDecoder().decode((videoObj["data"] as JsonPrimitive).content))

        val textRoot = parser.parseToJsonElement(GeminiLiveProtocolCodec.encodeRealtimeText("Hello live")) as JsonObject
        assertEquals(
            "Hello live",
            ((textRoot["realtimeInput"] as JsonObject)["text"] as JsonPrimitive).contentOrNull,
        )

        val endRoot = parser.parseToJsonElement(GeminiLiveProtocolCodec.encodeRealtimeAudioStreamEnd()) as JsonObject
        assertEquals(
            true,
            ((endRoot["realtimeInput"] as JsonObject)["audioStreamEnd"] as JsonPrimitive).booleanOrNull,
        )
    }

    @Test
    fun `encodeClientContent converts history turns and skips system and blank messages`() {
        val messages = listOf(
            UIMessage.system("System prompt"),
            UIMessage.user("What is the weather?"),
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("   "))),
            UIMessage.assistant("It is sunny."),
        )

        val encoded = GeminiLiveProtocolCodec.encodeClientContent(messages, turnComplete = false)
        assertNotNull(encoded)
        val clientContent = (parser.parseToJsonElement(encoded!!) as JsonObject)["clientContent"] as JsonObject
        assertEquals(false, (clientContent["turnComplete"] as JsonPrimitive).booleanOrNull)
        val turns = clientContent["turns"] as JsonArray
        assertEquals(2, turns.size)
        assertEquals("user", ((turns[0] as JsonObject)["role"] as JsonPrimitive).contentOrNull)
        assertEquals("model", ((turns[1] as JsonObject)["role"] as JsonPrimitive).contentOrNull)
    }

    @Test
    fun `encodeToolResponse serializes functionResponses`() {
        val encoded = GeminiLiveProtocolCodec.encodeToolResponse(
            listOf(
                GeminiLiveToolResponse(
                    id = "call-42",
                    name = "lookup",
                    response = buildJsonObject { put("status", "ok") },
                )
            )
        )
        val toolResp = (parser.parseToJsonElement(encoded) as JsonObject)["toolResponse"] as JsonObject
        val first = (toolResp["functionResponses"] as JsonArray)[0] as JsonObject
        assertEquals("call-42", (first["id"] as JsonPrimitive).contentOrNull)
        assertEquals("lookup", (first["name"] as JsonPrimitive).contentOrNull)
        assertEquals("ok", ((first["response"] as JsonObject)["status"] as JsonPrimitive).contentOrNull)
    }

    @Test
    fun `decodeServerMessage parses setupComplete audio transcripts interrupted turnComplete and usage`() {
        val setupEvents = GeminiLiveProtocolCodec.decodeServerMessage("""{"setupComplete": {}}""")
        assertEquals(listOf(GeminiLiveEvent.SetupComplete), setupEvents)

        val pcmBytes = byteArrayOf(10, 20, 30, 40)
        val pcmBase64 = Base64.getEncoder().encodeToString(pcmBytes)
        val serverFrame = """
            {
              "serverContent": {
                "modelTurn": {
                  "parts": [
                    { "text": "thinking...", "thought": true },
                    { "inlineData": { "mimeType": "audio/pcm;rate=24000", "data": "$pcmBase64" } },
                    { "text": "Hello!" }
                  ]
                },
                "inputTranscription": { "text": "Hi Gemini", "finished": true },
                "outputTranscription": { "text": "Hello!", "finished": false },
                "interrupted": true,
                "generationComplete": true,
                "turnComplete": true
              },
              "usageMetadata": {
                "promptTokenCount": 12,
                "responseTokenCount": 34,
                "cachedContentTokenCount": 2,
                "totalTokenCount": 46
              }
            }
        """.trimIndent()

        val events = GeminiLiveProtocolCodec.decodeServerMessage(serverFrame)
        assertEquals(9, events.size)
        assertEquals(GeminiLiveEvent.TextDelta("thinking...", isThought = true), events[0])
        val audio = events[1] as GeminiLiveEvent.AudioChunk
        assertArrayEquals(pcmBytes, audio.pcmData)
        assertEquals("audio/pcm;rate=24000", audio.mimeType)
        assertEquals(GeminiLiveEvent.TextDelta("Hello!", isThought = false), events[2])
        assertEquals(GeminiLiveEvent.InputTranscription("Hi Gemini", finished = true), events[3])
        assertEquals(GeminiLiveEvent.OutputTranscription("Hello!", finished = false), events[4])
        assertEquals(GeminiLiveEvent.Interrupted, events[5])
        assertEquals(GeminiLiveEvent.GenerationComplete, events[6])
        assertEquals(GeminiLiveEvent.TurnComplete, events[7])
        val usage = (events[8] as GeminiLiveEvent.UsageMetadata).usage
        assertEquals(12, usage.promptTokens)
        assertEquals(34, usage.completionTokens)
        assertEquals(2, usage.cachedTokens)
        assertEquals(46, usage.totalTokens)
    }

    @Test
    fun `decodeServerMessage handles snake_case resumption goAway toolCall cancellation and malformed json`() {
        val snakeFrame = """
            {
              "session_resumption_update": {
                "new_handle": "resume-token-99",
                "resumable": true
              },
              "go_away": {
                "time_left": "30s"
              },
              "tool_call": {
                "function_calls": [
                  { "id": "fc-1", "name": "get_time", "args": { "tz": "UTC" } }
                ]
              },
              "tool_call_cancellation": {
                "ids": ["fc-1"]
              }
            }
        """.trimIndent()

        val events = GeminiLiveProtocolCodec.decodeServerMessage(snakeFrame)
        assertEquals(4, events.size)
        assertEquals(
            GeminiLiveEvent.SessionResumptionUpdate(newHandle = "resume-token-99", resumable = true),
            events[0],
        )
        assertEquals(GeminiLiveEvent.GoAway(timeLeft = "30s"), events[1])
        val toolCall = events[2] as GeminiLiveEvent.ToolCallRequested
        assertEquals(1, toolCall.calls.size)
        assertEquals("fc-1", toolCall.calls[0].id)
        assertEquals("get_time", toolCall.calls[0].name)
        assertEquals("UTC", (toolCall.calls[0].args["tz"] as JsonPrimitive).contentOrNull)
        assertEquals(GeminiLiveEvent.ToolCallCancelled(listOf("fc-1")), events[3])

        // Malformed or empty JSON must not crash
        assertTrue(GeminiLiveProtocolCodec.decodeServerMessage("not-json").isEmpty())
        assertTrue(GeminiLiveProtocolCodec.decodeServerMessage("[]").isEmpty())
    }
}
