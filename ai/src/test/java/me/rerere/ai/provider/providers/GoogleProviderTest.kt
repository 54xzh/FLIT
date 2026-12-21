package me.rerere.ai.provider.providers

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.AgentPlatformMode
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.GooglePlatform
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.ensureBuiltInSearchTool
import me.rerere.ai.ui.GOOGLE_GENERATE_CONTENT_SERVER_TOOL_PROTOCOL
import me.rerere.ai.ui.GoogleInteractionStep
import me.rerere.ai.ui.GoogleThoughtMetadata
import me.rerere.ai.ui.MessageChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.ToolResultImage
import me.rerere.ai.ui.WebSearchAction
import me.rerere.ai.ui.WebSearchStatus
import me.rerere.ai.ui.handleMessageChunk
import me.rerere.ai.ui.metadataAs
import me.rerere.ai.ui.toMetadata
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleProviderTest {
    private fun buildCompletionRequestBody(
        model: Model,
        level: ReasoningLevel = ReasoningLevel.AUTO,
        tools: List<Tool> = emptyList(),
        messages: List<UIMessage> = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Hello")))),
    ): JsonObject {
        val method = GoogleProvider::class.java.getDeclaredMethod(
            "buildCompletionRequestBody",
            List::class.java,
            TextGenerationParams::class.java,
        )
        method.isAccessible = true
        return method.invoke(
            GoogleProvider(OkHttpClient()),
            messages,
            TextGenerationParams(model = model, reasoningLevel = level, tools = tools),
        ) as JsonObject
    }

    @Test
    fun `Gemini 3 and 4 requests use thinking levels instead of budgets`() {
        val standard = listOf("low", null, "low", "medium", "high", "high", "high")
        val minimal = listOf("minimal", null, "low", "medium", "high", "high", "high")
        val extended = listOf("low", null, "low", "medium", "high", "xhigh", "xhigh")
        val allFive = listOf("minimal", null, "low", "medium", "high", "xhigh", "xhigh")
        val image = listOf("minimal", null, "minimal", "minimal", "high", "high", "high")
        mapOf(
            "gemini-3-pro-preview" to listOf("low", null, "low", "low", "high", "high", "high"),
            "gemini-3-flash-preview" to minimal,
            "gemini-3.1-pro-preview" to standard,
            "gemini-3.1-flash-image-preview" to image,
            "gemini-3.1-flash-lite-image" to image,
            "gemini-3.5-flash-lite" to minimal,
            "gemini-3.6-flash" to minimal,
            "gemini-3.7-flash" to standard,
            "gemini-3.8-flash" to standard,
            "gemini-4-carbon" to standard,
            "gemini-4-neon" to extended,
            "google/Gemini4hydrogen" to extended,
            "gemini-helium" to allFive,
            "google/gemini-helium-preview" to allFive,
            "gemini-4-helium" to allFive,
            "gemini-neon" to extended,
            "gemini-hydrogen" to extended,
            "gemini-carbon" to standard,
            "gemini-krypton" to standard,
            "gemini-flash-latest" to List(ReasoningLevel.entries.size) { null },
            "gemini-3.9-pro" to List(ReasoningLevel.entries.size) { null },
        ).forEach { (modelId, expectedLevels) ->
            ReasoningLevel.entries.forEach { level ->
                val body = buildCompletionRequestBody(
                    Model(modelId = modelId, abilities = listOf(ModelAbility.REASONING)),
                    level,
                )
                val config = body["generationConfig"]?.jsonObject?.get("thinkingConfig") as? JsonObject
                    ?: error("Missing thinkingConfig for $modelId/$level")
                assertFalse("$modelId/$level", config.containsKey("thinkingBudget"))
                assertEquals("$modelId/$level", expectedLevels[level.ordinal], config["thinkingLevel"]?.jsonPrimitive?.content)
            }
        }
    }

    @Test
    fun `Gemini 2_5 requests preserve thinking budgets`() {
        listOf("gemini-2.5-flash", "gemini-2.5-pro").forEach { modelId ->
            ReasoningLevel.entries.forEach { level ->
                val body = buildCompletionRequestBody(
                    Model(modelId = modelId, abilities = listOf(ModelAbility.REASONING)),
                    level,
                )
                val config = body["generationConfig"]?.jsonObject?.get("thinkingConfig") as? JsonObject
                    ?: error("Missing thinkingConfig for $modelId/$level")
                assertFalse("$modelId/$level", config.containsKey("thinkingLevel"))
                val expectedBudget = when {
                    level == ReasoningLevel.AUTO -> null
                    level == ReasoningLevel.OFF && modelId == "gemini-2.5-pro" -> null
                    else -> level.budgetTokens.toString()
                }
                assertEquals("$modelId/$level", expectedBudget, config["thinkingBudget"]?.jsonPrimitive?.content)
            }
        }
    }

    @Test
    fun `Gemini 4 search requests include google search tool`() {
        val model = Model(modelId = "gemini-4-pro").ensureBuiltInSearchTool()
        assertTrue(model.tools.contains(BuiltInTools.Search))
        val body = buildCompletionRequestBody(model, ReasoningLevel.AUTO)
        val tools = body["tools"] as? JsonArray ?: error("Missing built-in search tools")
        assertTrue(tools.any { (it as? JsonObject)?.containsKey("googleSearch") == true })
    }

    @Test
    fun `Gemini Helium search requests include google search tool`() {
        val model = Model(modelId = "gemini-helium").ensureBuiltInSearchTool()
        assertTrue(model.tools.contains(BuiltInTools.Search))
        val body = buildCompletionRequestBody(model, ReasoningLevel.AUTO)
        val tools = body["tools"] as? JsonArray ?: error("Missing built-in search tools")
        assertTrue(tools.any { (it as? JsonObject)?.containsKey("googleSearch") == true })
    }

    @Test
    fun `Argon requests include summaries and only supported thinking levels`() {
        val levels = mapOf(ReasoningLevel.AUTO to "medium", ReasoningLevel.OFF to "low",
            ReasoningLevel.LOW to "low", ReasoningLevel.MEDIUM to "medium",
            ReasoningLevel.HIGH to "high", ReasoningLevel.XHIGH to "high", ReasoningLevel.MAX to "high")
        levels.forEach { (level, expected) ->
            val body = buildCompletionRequestBody(
                Model(modelId = "gemini-4-argon", abilities = listOf(ModelAbility.REASONING)), level)
            val thinking = body["generationConfig"]?.jsonObject?.get("thinkingConfig")?.jsonObject
                ?: error("Missing thinking config")
            assertEquals(expected, thinking["thinkingLevel"]?.jsonPrimitive?.content)
            assertEquals("true", thinking["includeThoughts"]?.jsonPrimitive?.content)
            assertFalse(thinking.containsKey("thinkingBudget"))
        }
    }

    private fun parseMessagePart(part: JsonObject): UIMessagePart? {
        val method = GoogleProvider::class.java.getDeclaredMethod("parseMessagePart", JsonObject::class.java)
        method.isAccessible = true
        return method.invoke(
            GoogleProvider(OkHttpClient()),
            part,
        ) as UIMessagePart?
    }

    private fun parseStreamMessageChunk(payload: JsonObject): MessageChunk? {
        return GoogleProvider(OkHttpClient()).parseStreamMessageChunk(
            jsonData = payload,
            modelId = "gemini-test",
            rawResponse = "raw-sse-event",
        )
    }

    private fun buildContents(messages: List<UIMessage>): JsonArray {
        val method = GoogleProvider::class.java.getDeclaredMethod(
            "buildContents",
            List::class.java,
            Model::class.java,
        )
        method.isAccessible = true
        return method.invoke(
            GoogleProvider(OkHttpClient()),
            messages,
            Model(inputModalities = listOf(Modality.TEXT, Modality.IMAGE)),
        ) as JsonArray
    }

    @Test
    fun `tool result messages should not upload blank text parts`() {
        val contents = buildContents(
            listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("Run tool"))),
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(
                        UIMessagePart.ToolCall(
                            toolCallId = "call_1",
                            toolName = "lookup",
                            arguments = "{}",
                        )
                    ),
                ),
                UIMessage(
                    role = MessageRole.TOOL,
                    parts = listOf(
                        UIMessagePart.ToolResult(
                            toolCallId = "call_1",
                            toolName = "lookup",
                            content = JsonPrimitive("ok"),
                            arguments = JsonObject(emptyMap()),
                        ),
                        UIMessagePart.Text(""),
                    ),
                ),
            )
        )

        val toolResultParts = contents[2].jsonObject["parts"]!!.jsonArray
        assertEquals(1, toolResultParts.size)
        assertNotNull(toolResultParts[0].jsonObject["functionResponse"])
        assertNull(toolResultParts[0].jsonObject["text"])
    }

    @Test
    fun `blank-only messages should be omitted from google contents`() {
        val contents = buildContents(
            listOf(
                UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("   "))),
            )
        )

        assertEquals(0, contents.size)
    }

    @Test
    fun `signature-only stream parts preserve metadata and let later parts parse`() {
        val signaturePart = parseMessagePart(
            buildJsonObject { put("thoughtSignature", "opaque-signature") },
        ) as? UIMessagePart.Text
            ?: error("signature-only part should be represented as text")

        assertEquals("", signaturePart.text)
        assertEquals(
            "opaque-signature",
            signaturePart.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature,
        )
        val snakeCaseSignaturePart = parseMessagePart(
            buildJsonObject { put("thought_signature", "snake-case-signature") },
        ) as? UIMessagePart.Text
            ?: error("snake case signature-only part should be represented as text")
        assertEquals(
            "snake-case-signature",
            snakeCaseSignaturePart.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature,
        )
        assertEquals(
            "continued text",
            (parseMessagePart(buildJsonObject { put("text", "continued text") }) as UIMessagePart.Text).text,
        )
        assertNull(parseMessagePart(buildJsonObject { put("executableCode", "ignored") }))
    }

    @Test
    fun `signature-only parts are returned to Gemini unchanged`() {
        val contents = buildContents(
            listOf(
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(
                        UIMessagePart.Text(
                            text = "",
                            metadata = GoogleThoughtMetadata("opaque-signature").toMetadata(),
                        ),
                    ),
                ),
            ),
        )

        val part = contents.single().jsonObject["parts"]!!.jsonArray.single().jsonObject
        assertEquals("opaque-signature", part["thoughtSignature"]?.jsonPrimitive?.content)
        assertFalse(part.containsKey("text"))
    }

    @Test
    fun `stop frames keep usage and finish reason without an empty delta`() {
        val chunk = parseStreamMessageChunk(
            buildJsonObject {
                putJsonArray("candidates") {
                    add(buildJsonObject {
                        put("index", 0)
                        put("finishReason", "STOP")
                    })
                    add(buildJsonObject {
                        put("index", 1)
                        put("content", buildJsonObject {
                            putJsonArray("parts") { }
                        })
                    })
                }
                put("usageMetadata", buildJsonObject {
                    put("promptTokenCount", 3)
                    put("candidatesTokenCount", 5)
                    put("totalTokenCount", 8)
                })
            },
        ) ?: error("stop frame should produce a usage-only chunk")

        assertTrue(chunk.choices.isEmpty())
        assertEquals(setOf("STOP"), chunk.finishReasons)
        assertEquals(3, chunk.usage?.promptTokens)
        assertEquals(5, chunk.usage?.completionTokens)
        assertEquals("raw-sse-event", chunk.rawResponse)
    }

    @Test
    fun `image parts should use gemini camel case inline data fields`() {
        val contents = buildContents(
            listOf(
                UIMessage(
                    role = MessageRole.USER,
                    parts = listOf(UIMessagePart.Image("data:image/png;base64,AAAA")),
                ),
            )
        )

        val imagePart = contents[0].jsonObject["parts"]!!.jsonArray[0].jsonObject
        val inlineData = imagePart["inlineData"]!!.jsonObject
        assertNotNull(inlineData["mimeType"])
        assertEquals("AAAA", inlineData["data"]!!.jsonPrimitive.content)
        assertFalse(imagePart.containsKey("inline_data"))
        assertFalse(inlineData.containsKey("mime_type"))
    }

    @Test
    fun `tool result image uses functionResponse parts and media ref with actual media type`() {
        val imageFile = File.createTempFile("tool-result", ".webp").apply {
            writeBytes("RIFFxxxxWEBP".toByteArray())
            deleteOnExit()
        }
        val contents = buildContents(
            listOf(
                UIMessage(
                    role = MessageRole.TOOL,
                    parts = listOf(
                        UIMessagePart.ToolResult(
                            toolCallId = "call_1",
                            toolName = "sandbox_read_file",
                            content = JsonPrimitive("ok"),
                            arguments = JsonObject(emptyMap()),
                            images = listOf(
                                ToolResultImage(
                                    url = imageFile.toURI().toString(),
                                    mimeType = "image/webp",
                                    fileName = "diagram.webp",
                                )
                            ),
                        )
                    ),
                ),
            )
        )

        val parts = contents.single().jsonObject["parts"]?.jsonArray ?: error("missing tool parts")
        assertEquals(1, parts.size)
        val functionResponse = parts[0].jsonObject["functionResponse"]?.jsonObject ?: error("missing functionResponse")
        assertEquals("call_1", functionResponse["id"]?.jsonPrimitive?.contentOrNull)
        val responseObj = functionResponse["response"]?.jsonObject ?: error("missing response")
        assertEquals("media_ref_0", responseObj["media_ref_0"]?.jsonObject?.get("\$ref")?.jsonPrimitive?.contentOrNull)
        val responseParts = functionResponse["parts"]?.jsonArray ?: error("missing functionResponse.parts")
        val inlineData = responseParts.single().jsonObject["inlineData"]?.jsonObject ?: error("missing inlineData")
        assertEquals("image/webp", inlineData["mimeType"]?.jsonPrimitive?.content)
        assertEquals("UklGRnh4eHhXRUJQ", inlineData["data"]?.jsonPrimitive?.content)
        assertEquals("media_ref_0", inlineData["displayName"]?.jsonPrimitive?.content)
    }

    @Test
    fun `built-in tools and function tools merge into one tools array with toolConfig and strip propertyNames`() {
        val tool = Tool(
            name = "save_weather",
            description = "Save weather info",
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("city", buildJsonObject {
                            put("type", "string")
                            put("propertyNames", buildJsonObject { put("pattern", "^[a-z]+$") })
                        })
                    },
                    required = listOf("city"),
                )
            },
            execute = { JsonObject(emptyMap()) },
        )
        val model = Model(
            modelId = "gemini-3-flash-preview",
            abilities = listOf(ModelAbility.TOOL),
            tools = setOf(BuiltInTools.Search, BuiltInTools.UrlContext, BuiltInTools.ClaudeWebSearch),
        )

        val body = buildCompletionRequestBody(model = model, tools = listOf(tool))
        val tools = body["tools"] as? JsonArray ?: error("missing tools")
        assertEquals(3, tools.size)
        assertTrue(tools.any { (it as? JsonObject)?.containsKey("functionDeclarations") == true })
        assertTrue(tools.any { (it as? JsonObject)?.containsKey("googleSearch") == true })
        assertTrue(tools.any { (it as? JsonObject)?.containsKey("urlContext") == true })

        val declarations = tools.first { (it as? JsonObject)?.containsKey("functionDeclarations") == true }
            .jsonObject["functionDeclarations"]!!.jsonArray
        val citySchema = declarations.single().jsonObject["parameters"]!!.jsonObject["properties"]!!
            .jsonObject["city"]!!.jsonObject
        assertFalse(citySchema.containsKey("propertyNames"))

        val toolConfig = body["toolConfig"] as? JsonObject ?: error("missing toolConfig")
        assertTrue(toolConfig["includeServerSideToolInvocations"]?.jsonPrimitive?.boolean == true)
    }

    @Test
    fun `single tool category and non-Google built-in tools omit toolConfig and empty tools array`() {
        val tool = Tool(
            name = "lookup",
            description = "Lookup",
            execute = { JsonObject(emptyMap()) },
        )
        val builtInOnly = buildCompletionRequestBody(
            model = Model(
                modelId = "gemini-3-flash-preview",
                abilities = listOf(ModelAbility.TOOL),
                tools = setOf(BuiltInTools.Search),
            ),
        )
        assertFalse(builtInOnly.containsKey("toolConfig"))

        val functionOnly = buildCompletionRequestBody(
            model = Model(
                modelId = "gemini-3-flash-preview",
                abilities = listOf(ModelAbility.TOOL),
            ),
            tools = listOf(tool),
        )
        assertFalse(functionOnly.containsKey("toolConfig"))

        val nonGoogleOnly = buildCompletionRequestBody(
            model = Model(
                modelId = "gemini-3-flash-preview",
                abilities = listOf(ModelAbility.TOOL),
                tools = setOf(BuiltInTools.ClaudeWebSearch, BuiltInTools.GrokWebSearch),
            ),
        )
        assertFalse(nonGoogleOnly.containsKey("tools"))
        assertFalse(nonGoogleOnly.containsKey("toolConfig"))
    }

    @Test
    fun `server-side toolCall and toolResponse parse into WebSearch and replay in order with functionCall id`() {
        val toolCallPart = buildJsonObject {
            put("thoughtSignature", "search-call-sig")
            put("toolCall", buildJsonObject {
                put("toolType", "GOOGLE_SEARCH_WEB")
                put("args", buildJsonObject {
                    putJsonArray("queries") { add(JsonPrimitive("latest weather")) }
                })
                put("id", "server-call-1")
            })
        }
        val toolResponsePart = buildJsonObject {
            put("thoughtSignature", "search-response-sig")
            put("toolResponse", buildJsonObject {
                put("toolType", "GOOGLE_SEARCH_WEB")
                put("response", buildJsonObject {
                    put("search_suggestions", "weather result")
                })
                put("id", "server-call-1")
            })
        }
        val functionCallPart = buildJsonObject {
            put("functionCall", buildJsonObject {
                put("name", "save_weather")
                put("args", buildJsonObject { put("value", "sunny") })
                put("id", "function-call-1")
            })
            put("thoughtSignature", "function-sig")
        }

        val chunk1 = parseStreamMessageChunk(buildJsonObject {
            putJsonArray("candidates") {
                add(buildJsonObject {
                    put("content", buildJsonObject {
                        put("role", "model")
                        put("parts", buildJsonArray { add(toolCallPart) })
                    })
                })
            }
        }) ?: error("missing toolCall chunk")
        val chunk2 = parseStreamMessageChunk(buildJsonObject {
            putJsonArray("candidates") {
                add(buildJsonObject {
                    put("content", buildJsonObject {
                        put("role", "model")
                        put("parts", buildJsonArray {
                            add(toolResponsePart)
                            add(functionCallPart)
                        })
                    })
                })
            }
        }) ?: error("missing toolResponse chunk")

        var messages = listOf(UIMessage.user("search and save"))
        messages = messages.handleMessageChunk(chunk1)
        messages = messages.handleMessageChunk(chunk2)

        val assistant = messages.last()
        val serverTool = assistant.parts.filterIsInstance<UIMessagePart.WebSearch>().single()
        assertEquals("server-call-1", serverTool.callId)
        assertEquals(WebSearchStatus.Completed, serverTool.status)
        assertEquals(WebSearchAction.Search, serverTool.action)
        assertEquals(listOf("latest weather"), serverTool.queries)
        val serverMeta = serverTool.metadataAs<GoogleThoughtMetadata>()
        assertEquals(GOOGLE_GENERATE_CONTENT_SERVER_TOOL_PROTOCOL, serverMeta?.serverToolProtocol)
        assertEquals(toolCallPart, serverMeta?.serverToolCall)
        assertEquals(toolResponsePart, serverMeta?.serverToolResult)

        // WebSearch-only assistant message with replayable metadata must remain uploadable
        assertTrue(UIMessage(role = MessageRole.ASSISTANT, parts = listOf(serverTool)).isValidToUpload())

        val functionTool = assistant.parts.filterIsInstance<UIMessagePart.ToolCall>().single()
        assertEquals("function-call-1", functionTool.toolCallId)
        assertEquals("save_weather", functionTool.toolName)

        val toolMessage = UIMessage(
            role = MessageRole.TOOL,
            parts = listOf(
                UIMessagePart.ToolResult(
                    toolCallId = "function-call-1",
                    toolName = "save_weather",
                    content = JsonPrimitive("saved"),
                    arguments = buildJsonObject { put("value", "sunny") },
                )
            ),
        )
        val contents = buildContents(listOf(messages.first(), assistant, toolMessage))
        val modelParts = contents[1].jsonObject["parts"]!!.jsonArray
        assertEquals(toolCallPart, modelParts[0])
        assertEquals(toolResponsePart, modelParts[1])
        assertEquals(
            "function-call-1",
            modelParts[2].jsonObject["functionCall"]!!.jsonObject["id"]?.jsonPrimitive?.contentOrNull,
        )
        assertEquals(
            "function-sig",
            modelParts[2].jsonObject["thoughtSignature"]?.jsonPrimitive?.contentOrNull,
        )
        assertEquals(
            "function-call-1",
            contents[2].jsonObject["parts"]!!.jsonArray.single()
                .jsonObject["functionResponse"]!!.jsonObject["id"]?.jsonPrimitive?.contentOrNull,
        )
    }

    @Test
    fun `functionCall parses id and handles omitted or null args and malformed replay args safely`() {
        val omittedArgs = parseMessagePart(buildJsonObject {
            put("functionCall", buildJsonObject {
                put("id", "fc_1")
                put("name", "ping")
            })
        }) as UIMessagePart.ToolCall
        assertEquals("fc_1", omittedArgs.toolCallId)
        assertEquals("{}", omittedArgs.arguments)

        val nullArgs = parseMessagePart(buildJsonObject {
            put("functionCall", buildJsonObject {
                put("name", "ping")
                put("args", JsonNull)
            })
        }) as UIMessagePart.ToolCall
        assertEquals("", nullArgs.toolCallId)
        assertEquals("{}", nullArgs.arguments)

        val contents = buildContents(
            listOf(
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(
                        UIMessagePart.ToolCall(
                            toolCallId = "",
                            toolName = "ping",
                            arguments = "{malformed",
                        ),
                    ),
                )
            )
        )
        val fc = contents.single().jsonObject["parts"]!!.jsonArray.single()
            .jsonObject["functionCall"]!!.jsonObject
        assertFalse(fc.containsKey("id"))
        assertEquals(JsonObject(emptyMap()), fc["args"]?.jsonObject)
    }

    @Test
    fun `buildContents replays Reasoning parts with thought flag and skips empty unsigned reasoning`() {
        val contents = buildContents(
            listOf(
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(
                        UIMessagePart.Reasoning(reasoning = ""),
                        UIMessagePart.Reasoning(
                            reasoning = "thinking step",
                            metadata = GoogleThoughtMetadata(thoughtSignature = "sig-r").toMetadata(),
                        ),
                        UIMessagePart.Reasoning(
                            reasoning = "",
                            metadata = GoogleThoughtMetadata(thoughtSignature = "sig-empty-r").toMetadata(),
                        ),
                        UIMessagePart.Text("final answer"),
                    ),
                )
            )
        )

        val modelParts = contents.single().jsonObject["parts"]!!.jsonArray
        assertEquals(3, modelParts.size)
        assertEquals("thinking step", modelParts[0].jsonObject["text"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, modelParts[0].jsonObject["thought"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("sig-r", modelParts[0].jsonObject["thoughtSignature"]?.jsonPrimitive?.contentOrNull)

        assertEquals("", modelParts[1].jsonObject["text"]?.jsonPrimitive?.contentOrNull)
        assertEquals(true, modelParts[1].jsonObject["thought"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("sig-empty-r", modelParts[1].jsonObject["thoughtSignature"]?.jsonPrimitive?.contentOrNull)

        assertEquals("final answer", modelParts[2].jsonObject["text"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `standalone thoughtSignature attaches to unsigned text or open reasoning without overwriting`() {
        fun streamChunk(vararg parts: JsonObject): MessageChunk = parseStreamMessageChunk(buildJsonObject {
            putJsonArray("candidates") {
                add(buildJsonObject {
                    put("content", buildJsonObject {
                        put("role", "model")
                        put("parts", buildJsonArray { parts.forEach(::add) })
                    })
                })
            }
        }) ?: error("expected chunk")

        // 1. Attach to preceding unsigned text
        var textMessages = listOf(UIMessage.user("hi"))
        textMessages = textMessages.handleMessageChunk(streamChunk(buildJsonObject { put("text", "Hello") }))
        textMessages = textMessages.handleMessageChunk(streamChunk(buildJsonObject { put("text", " world") }))
        textMessages = textMessages.handleMessageChunk(streamChunk(buildJsonObject { put("thoughtSignature", "sig-1") }))
        val singleText = textMessages.last().parts.filterIsInstance<UIMessagePart.Text>().single()
        assertEquals("Hello world", singleText.text)
        assertEquals("sig-1", singleText.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)

        // 2. Attach to open reasoning without closing it early
        var reasoningMessages = listOf(UIMessage.user("hi"))
        reasoningMessages = reasoningMessages.handleMessageChunk(
            streamChunk(buildJsonObject { put("text", "thinking"); put("thought", true) }),
        )
        reasoningMessages = reasoningMessages.handleMessageChunk(
            streamChunk(buildJsonObject { put("thoughtSignature", "sig-r") }),
        )
        reasoningMessages = reasoningMessages.handleMessageChunk(
            streamChunk(buildJsonObject { put("text", "answer") }),
        )
        val reasoning = reasoningMessages.last().parts.filterIsInstance<UIMessagePart.Reasoning>().single()
        val answer = reasoningMessages.last().parts.filterIsInstance<UIMessagePart.Text>().single()
        assertEquals("sig-r", reasoning.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)
        assertEquals("answer", answer.text)
        assertNull(answer.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)

        // 3. Do not overwrite existing signature on text
        var twoSigMessages = listOf(UIMessage.user("hi"))
        twoSigMessages = twoSigMessages.handleMessageChunk(
            streamChunk(buildJsonObject { put("text", "Hello"); put("thoughtSignature", "sig-1") }),
        )
        twoSigMessages = twoSigMessages.handleMessageChunk(
            streamChunk(buildJsonObject { put("thoughtSignature", "sig-2") }),
        )
        val texts = twoSigMessages.last().parts.filterIsInstance<UIMessagePart.Text>()
        assertEquals(listOf("Hello", ""), texts.map { it.text })
        assertEquals(
            listOf("sig-1", "sig-2"),
            texts.map { it.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature },
        )

        // 4. Non-stream parseMessageParts attaches standalone signature to preceding unsigned text
        val provider = GoogleProvider(OkHttpClient())
        val parsed = provider.parseMessageParts(buildJsonArray {
            add(buildJsonObject { put("text", "Hello") })
            add(buildJsonObject { put("thoughtSignature", "sig-nonstream") })
        })
        val nonStreamText = parsed.single() as UIMessagePart.Text
        assertEquals("Hello", nonStreamText.text)
        assertEquals("sig-nonstream", nonStreamText.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)
    }

    @Test
    fun `ToolCall merge merges google metadata instead of overwriting`() {
        val base = UIMessagePart.ToolCall(
            toolCallId = "call_1",
            toolName = "lookup",
            arguments = "{\"q\":",
            metadata = GoogleThoughtMetadata(
                thoughtSignature = "sig-1",
                interactionSteps = listOf(
                    GoogleInteractionStep("turn-1", 0, buildJsonObject { put("type", "function_call") }, revision = 1),
                ),
            ).toMetadata(),
        )
        val incoming = UIMessagePart.ToolCall(
            toolCallId = "call_1",
            toolName = "",
            arguments = "\"hi\"}",
            metadata = GoogleThoughtMetadata(
                interactionSteps = listOf(
                    GoogleInteractionStep(
                        "turn-1",
                        0,
                        buildJsonObject { put("type", "function_call"); put("signature", "sig-step") },
                        revision = 2,
                    ),
                ),
            ).toMetadata(),
        )

        val merged = base.merge(incoming)
        val meta = merged.metadataAs<GoogleThoughtMetadata>()
        assertEquals("sig-1", meta?.thoughtSignature)
        assertEquals(2, meta?.interactionSteps?.single()?.revision)
        assertEquals("sig-step", meta?.interactionSteps?.single()?.step?.get("signature")?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `stream handles DONE marker and promptFeedback blockReason and empty-parts groundingMetadata`() {
        val provider = GoogleProvider(OkHttpClient())
        assertNull(provider.parseStreamEventData("[DONE]"))
        assertNull(provider.parseStreamEventData("  [DONE]  "))

        val blockError = runCatching {
            parseStreamMessageChunk(buildJsonObject {
                put("promptFeedback", buildJsonObject { put("blockReason", "SAFETY") })
            })
        }.exceptionOrNull()
        assertNotNull(blockError)
        assertTrue(blockError!!.message.orEmpty().contains("SAFETY"))

        val groundingChunk = parseStreamMessageChunk(buildJsonObject {
            putJsonArray("candidates") {
                add(buildJsonObject {
                    put("content", buildJsonObject {
                        put("role", "model")
                        putJsonArray("parts") { }
                    })
                    put("groundingMetadata", buildJsonObject {
                        putJsonArray("groundingChunks") {
                            add(buildJsonObject {
                                put("web", buildJsonObject {
                                    put("uri", "https://example.com/news")
                                    put("title", "Example News")
                                })
                            })
                        }
                    })
                })
            }
        }) ?: error("expected grounding chunk")
        assertEquals(1, groundingChunk.choices.size)
        val citation = groundingChunk.choices.single().delta?.annotations?.single() as? UIMessageAnnotation.UrlCitation
        assertEquals("Example News", citation?.title)
        assertEquals("https://example.com/news", citation?.url)
    }

    @Test
    fun `thinking draft images are filtered and image mimeType is preserved on parse and replay`() {
        val draft = parseMessagePart(buildJsonObject {
            put("thought", true)
            put("inlineData", buildJsonObject {
                put("mimeType", "image/png")
                put("data", "AAAA")
            })
        })
        assertNull(draft)

        val finalImage = parseMessagePart(buildJsonObject {
            put("inlineData", buildJsonObject {
                put("mimeType", "image/jpeg")
                put("data", "BBBB")
            })
            put("thoughtSignature", "img-sig")
        }) as UIMessagePart.Image
        assertEquals("data:image/jpeg;base64,BBBB", finalImage.url)
        assertEquals("img-sig", finalImage.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature)

        val contents = buildContents(
            listOf(
                UIMessage(role = MessageRole.ASSISTANT, parts = listOf(finalImage)),
            )
        )
        val inlineData = contents.single().jsonObject["parts"]!!.jsonArray.single()
            .jsonObject["inlineData"]!!.jsonObject
        assertEquals("image/jpeg", inlineData["mimeType"]?.jsonPrimitive?.contentOrNull)
        assertEquals("BBBB", inlineData["data"]?.jsonPrimitive?.contentOrNull)
    }

    @Test
    fun `Gemini API uses x-goog-api-key header while Agent Platform Express keeps query key`() = runBlocking {
        val provider = GoogleProvider(OkHttpClient())

        val geminiSetting = ProviderSetting.Google(
            apiKey = "gemini-secret",
            platform = GooglePlatform.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
        )
        val geminiUrl = provider.buildUrl(geminiSetting, "models/gemini-3-flash:generateContent")
        assertNull(geminiUrl.queryParameter("key"))
        val geminiReq = provider.transformRequest(geminiSetting, Request.Builder().url(geminiUrl).build())
        assertEquals("gemini-secret", geminiReq.header("x-goog-api-key"))
        assertNull(geminiReq.url.queryParameter("key"))

        val expressSetting = ProviderSetting.Google(
            apiKey = "express-secret",
            platform = GooglePlatform.AGENT_PLATFORM,
            agentPlatformMode = AgentPlatformMode.EXPRESS,
        )
        val expressUrl = provider.buildUrl(expressSetting, "publishers/google/models/gemini-3-flash:generateContent")
        val expressReq = provider.transformRequest(expressSetting, Request.Builder().url(expressUrl).build())
        assertEquals("express-secret", expressReq.url.queryParameter("key"))
        assertNull(expressReq.header("x-goog-api-key"))
    }

    @Test
    fun `canUseInteractions gates Vertex Standard on supported locations`() {
        val provider = GoogleProvider(OkHttpClient())

        assertFalse(
            provider.canUseInteractions(
                ProviderSetting.Google(useInteractionsApi = false, platform = GooglePlatform.GEMINI)
            )
        )
        assertTrue(
            provider.canUseInteractions(
                ProviderSetting.Google(useInteractionsApi = true, platform = GooglePlatform.GEMINI)
            )
        )
        assertFalse(
            provider.canUseInteractions(
                ProviderSetting.Google(
                    useInteractionsApi = true,
                    platform = GooglePlatform.AGENT_PLATFORM,
                    agentPlatformMode = AgentPlatformMode.EXPRESS,
                    location = "global",
                )
            )
        )
        listOf("global", "us", "eu").forEach { loc ->
            assertTrue(
                "Expected interactions enabled for $loc",
                provider.canUseInteractions(
                    ProviderSetting.Google(
                        useInteractionsApi = true,
                        platform = GooglePlatform.AGENT_PLATFORM,
                        agentPlatformMode = AgentPlatformMode.STANDARD,
                        location = loc,
                    )
                ),
            )
        }
        assertFalse(
            provider.canUseInteractions(
                ProviderSetting.Google(
                    useInteractionsApi = true,
                    platform = GooglePlatform.AGENT_PLATFORM,
                    agentPlatformMode = AgentPlatformMode.STANDARD,
                    location = "us-central1",
                )
            )
        )
    }
}
