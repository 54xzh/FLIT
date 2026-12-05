package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.common.http.jsonPrimitiveOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationHandlerFinishReasonTest {

    @Test
    fun `detectAbnormalFinishReason classifies Gemini malformed tool call reasons`() {
        listOf(
            "MALFORMED_FUNCTION_CALL",
            "malformed_function_call",
            "  UNEXPECTED_TOOL_CALL  ",
            "TOO_MANY_TOOL_CALLS",
        ).forEach { reason ->
            val detected = detectAbnormalFinishReason(setOf(reason))
            assertNotNull("Expected abnormal finish reason for $reason", detected)
            assertEquals(AbnormalFinishReasonKind.MALFORMED_TOOL_CALL, detected?.kind)
        }
    }

    @Test
    fun `detectAbnormalFinishReason classifies Gemini safety and recitation reasons`() {
        listOf(
            "SAFETY",
            "PROHIBITED_CONTENT",
            "BLOCKLIST",
            "SPII",
            "IMAGE_SAFETY",
            "IMAGE_PROHIBITED_CONTENT",
            "MODEL_ARMOR",
        ).forEach { reason ->
            val detected = detectAbnormalFinishReason(setOf(reason))
            assertNotNull("Expected safety abnormal finish reason for $reason", detected)
            assertEquals(AbnormalFinishReasonKind.SAFETY_BLOCKED, detected?.kind)
        }

        listOf("RECITATION", "IMAGE_RECITATION").forEach { reason ->
            val detected = detectAbnormalFinishReason(setOf(reason))
            assertNotNull("Expected recitation abnormal finish reason for $reason", detected)
            assertEquals(AbnormalFinishReasonKind.RECITATION_BLOCKED, detected?.kind)
        }
    }

    @Test
    fun `detectAbnormalFinishReason ignores normal and handled finish reasons`() {
        listOf(
            emptySet(),
            setOf("STOP"),
            setOf("stop"),
            setOf("end_turn"),
            setOf("MAX_TOKENS"),
            setOf("length"),
            setOf("pause_turn"),
            setOf("tool_calls"),
            setOf("OTHER"),
            // Multi-candidate where one candidate finished normally
            setOf("STOP", "SAFETY"),
        ).forEach { reasons ->
            assertNull("Expected null for $reasons", detectAbnormalFinishReason(reasons))
        }
    }

    @Test
    fun `shouldRetryMalformedToolCallStep allows bounded retry only on empty MALFORMED_FUNCTION_CALL`() {
        val malformed = AbnormalFinishReason("MALFORMED_FUNCTION_CALL", AbnormalFinishReasonKind.MALFORMED_TOOL_CALL)
        val unexpected = AbnormalFinishReason("UNEXPECTED_TOOL_CALL", AbnormalFinishReasonKind.MALFORMED_TOOL_CALL)
        val safety = AbnormalFinishReason("SAFETY", AbnormalFinishReasonKind.SAFETY_BLOCKED)

        assertTrue(
            shouldRetryMalformedToolCallStep(
                abnormalFinishReason = malformed,
                stepProducedVisibleContent = false,
                retriesForCurrentPosition = 0,
                totalRetriesUsed = 0,
                hasRemainingSteps = true,
            )
        )
        assertFalse(
            shouldRetryMalformedToolCallStep(
                abnormalFinishReason = malformed,
                stepProducedVisibleContent = true,
                retriesForCurrentPosition = 0,
                totalRetriesUsed = 0,
                hasRemainingSteps = true,
            )
        )
        assertFalse(
            shouldRetryMalformedToolCallStep(
                abnormalFinishReason = malformed,
                stepProducedVisibleContent = false,
                retriesForCurrentPosition = 1,
                totalRetriesUsed = 1,
                hasRemainingSteps = true,
            )
        )
        assertFalse(
            shouldRetryMalformedToolCallStep(
                abnormalFinishReason = malformed,
                stepProducedVisibleContent = false,
                retriesForCurrentPosition = 0,
                totalRetriesUsed = 2,
                hasRemainingSteps = true,
            )
        )
        assertFalse(
            shouldRetryMalformedToolCallStep(
                abnormalFinishReason = malformed,
                stepProducedVisibleContent = false,
                retriesForCurrentPosition = 0,
                totalRetriesUsed = 0,
                hasRemainingSteps = false,
            )
        )
        assertFalse(
            shouldRetryMalformedToolCallStep(
                abnormalFinishReason = unexpected,
                stepProducedVisibleContent = false,
                retriesForCurrentPosition = 0,
                totalRetriesUsed = 0,
                hasRemainingSteps = true,
            )
        )
        assertFalse(
            shouldRetryMalformedToolCallStep(
                abnormalFinishReason = safety,
                stepProducedVisibleContent = false,
                retriesForCurrentPosition = 0,
                totalRetriesUsed = 0,
                hasRemainingSteps = true,
            )
        )
    }

    @Test
    fun `hasStepProducedVisibleContent distinguishes empty reasoning from visible output`() {
        val userMsg = UIMessage.user("find files")
        val start = listOf(userMsg)

        assertFalse(hasStepProducedVisibleContent(start, start))
        assertFalse(
            hasStepProducedVisibleContent(
                start,
                start + UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(UIMessagePart.Reasoning("thinking...")),
                ),
            )
        )
        assertTrue(
            hasStepProducedVisibleContent(
                start,
                start + UIMessage.assistant("Let me check."),
            )
        )

        val partialAssistant = UIMessage.assistant("Part 1")
        assertTrue(
            hasStepProducedVisibleContent(
                listOf(userMsg, partialAssistant),
                listOf(userMsg, partialAssistant.copy(parts = listOf(UIMessagePart.Text("Part 1 and Part 2")))),
            )
        )
    }

    @Test
    fun `syncResolvedToolCallIdInMetadata updates blank function_call ids in interactionStep and interactionSteps`() {
        val originalMetadata = buildJsonObject {
            put("thoughtSignature", "sig_123")
            put(
                "interactionStep",
                buildJsonObject {
                    put("type", "function_call")
                    put("name", "search_web")
                    put("id", "")
                    put("call_id", "")
                },
            )
            put(
                "interactionSteps",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("turnId", "turn-1")
                            put("index", 0)
                            put("revision", 1)
                            put(
                                "step",
                                buildJsonObject {
                                    put("type", "thought")
                                    put("signature", "sig_123")
                                },
                            )
                        },
                    )
                    add(
                        buildJsonObject {
                            put("turnId", "turn-1")
                            put("index", 1)
                            put("revision", 2)
                            put(
                                "step",
                                buildJsonObject {
                                    put("type", "function_call")
                                    put("name", "search_web")
                                },
                            )
                        },
                    )
                },
            )
        }

        val synced = requireNotNull(syncResolvedToolCallIdInMetadata(originalMetadata, "gen_search_web_0_abc"))

        val interactionStep = synced["interactionStep"] as JsonObject
        assertEquals("gen_search_web_0_abc", interactionStep["id"]?.jsonPrimitiveOrNull?.contentOrNull)
        assertEquals("gen_search_web_0_abc", interactionStep["call_id"]?.jsonPrimitiveOrNull?.contentOrNull)

        val interactionSteps = synced["interactionSteps"] as JsonArray
        val thoughtStep = (interactionSteps[0] as JsonObject)["step"] as JsonObject
        assertNull(thoughtStep["id"])
        val functionCallStep = (interactionSteps[1] as JsonObject)["step"] as JsonObject
        assertEquals("gen_search_web_0_abc", functionCallStep["id"]?.jsonPrimitiveOrNull?.contentOrNull)
        assertEquals("sig_123", synced["thoughtSignature"]?.jsonPrimitiveOrNull?.contentOrNull)
    }

    @Test
    fun `resolveMissingToolCallIds preserves server side tool calls and updates only local tool calls`() {
        val model = Model(
            modelId = "gemini-2.5-pro",
            displayName = "Gemini 2.5 Pro",
        )
        val serverToolCall = UIMessagePart.ToolCall(
            toolCallId = "srv_1",
            toolName = "google_search",
            arguments = "{}",
            metadata = buildJsonObject {
                put(
                    "interactionStep",
                    buildJsonObject {
                        put("type", "google_search_call")
                        put("id", "srv_1")
                    },
                )
            },
        )
        val localToolCall = UIMessagePart.ToolCall(
            toolCallId = "",
            toolName = "read_file",
            arguments = "{\"path\":\"a.kt\"}",
            metadata = buildJsonObject {
                put(
                    "interactionStep",
                    buildJsonObject {
                        put("type", "function_call")
                        put("name", "read_file")
                    },
                )
            },
        )
        val assistantMsg = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(serverToolCall, localToolCall),
        )
        val localCalls = assistantMsg.getToolCalls().filter { it.requiresLocalToolResult(model) }
        assertEquals(1, localCalls.size)

        val (updatedMsg, resolvedCalls) = resolveMissingToolCallIds(
            lastMessage = assistantMsg,
            localToolCalls = localCalls,
            model = model,
            idGenerator = { index, call -> "gen_${call.toolName}_$index" },
        )

        assertEquals(1, resolvedCalls.size)
        assertEquals("gen_read_file_0", resolvedCalls[0].toolCallId)
        assertEquals(serverToolCall, updatedMsg.parts[0])
        val updatedLocal = updatedMsg.parts[1] as UIMessagePart.ToolCall
        assertEquals("gen_read_file_0", updatedLocal.toolCallId)
        val syncedStep = updatedLocal.metadata?.get("interactionStep") as? JsonObject
        assertEquals("gen_read_file_0", syncedStep?.get("id")?.jsonPrimitiveOrNull?.contentOrNull)
    }

    @Test
    fun `requiresLocalToolResult skips server side tool calls and keeps local function calls`() {
        val claudeModel = Model(
            modelId = "claude-sonnet-4",
            displayName = "Claude",
            tools = setOf(BuiltInTools.ClaudeWebSearch),
        )
        val geminiModel = Model(
            modelId = "gemini-2.5-pro",
            displayName = "Gemini",
            tools = setOf(BuiltInTools.Search),
        )

        assertFalse(
            UIMessagePart.ToolCall(
                toolCallId = "s1",
                toolName = "web_search",
                arguments = "{}",
                metadata = buildJsonObject { put("anthropic_type", "server_tool_use") },
            ).requiresLocalToolResult(geminiModel)
        )
        assertFalse(
            UIMessagePart.ToolCall(
                toolCallId = "s2",
                toolName = "google_search",
                arguments = "{}",
                metadata = buildJsonObject {
                    put("interactionStep", buildJsonObject { put("type", "google_search_call") })
                },
            ).requiresLocalToolResult(geminiModel)
        )
        assertFalse(
            UIMessagePart.ToolCall(
                toolCallId = "s3",
                toolName = "url_context",
                arguments = "{}",
                metadata = buildJsonObject {
                    put("serverToolProtocol", "google_generate_content")
                },
            ).requiresLocalToolResult(geminiModel)
        )
        assertFalse(
            UIMessagePart.ToolCall(
                toolCallId = "s3b",
                toolName = "url_context",
                arguments = "{}",
                metadata = buildJsonObject {
                    put("server_tool_protocol", "google_generate_content")
                },
            ).requiresLocalToolResult(geminiModel)
        )
        assertFalse(
            UIMessagePart.ToolCall(
                toolCallId = "s4",
                toolName = "web_search",
                arguments = "{}",
            ).requiresLocalToolResult(claudeModel)
        )
        assertTrue(
            UIMessagePart.ToolCall(
                toolCallId = "f1",
                toolName = "search_web",
                arguments = "{\"query\":\"test\"}",
                metadata = buildJsonObject {
                    put("interactionStep", buildJsonObject { put("type", "function_call") })
                },
            ).requiresLocalToolResult(geminiModel)
        )
    }
}
