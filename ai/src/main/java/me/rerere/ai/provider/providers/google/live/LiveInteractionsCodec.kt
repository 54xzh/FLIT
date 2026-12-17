package me.rerere.ai.provider.providers.google.live

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.parametersOrEmptyObject
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.providers.google.googleThinkingLevel
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.util.json
import java.util.Base64

/** WebSocket events for https://aistudio.google.com/docs/live-api/live-interactions */
internal object LiveInteractionsCodec {
    private fun frame(type: String, body: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("event_type", type)
        body()
    }.toString()

    val complete = frame("interaction.complete")
    val disconnect = frame("interaction.disconnect")
    val stopAudio = frame("input.audio.stop")

    fun connect(id: String) = frame("interaction.connect") { put("id", id) }

    fun create(config: GeminiLiveConfig, model: LiveInteractionModel, history: List<UIMessage>) =
        frame("interaction.create") {
            put("model", model.id)
            put("store", false)
            config.systemInstruction?.trim()?.takeIf { it.isNotEmpty() }?.let { put("system_instruction", it) }
            putJsonObject("generation_config") {
                putJsonObject("audio_config") {
                    put("input_stream", GeminiLiveProtocolCodec.DEFAULT_INPUT_AUDIO_MIME_TYPE)
                }
                config.temperature?.let { put("temperature", it) }
                config.thinkingLevel?.let { googleThinkingLevel(model.id, it) }?.let { put("thinking_level", it) }
                config.voiceName?.trim()?.takeIf { it.isNotEmpty() }?.let { voice ->
                    putJsonArray("speech_config") { add(buildJsonObject { put("voice", voice) }) }
                }
            }
            val steps = buildJsonArray {
                for (message in history) {
                    val type = when (message.role) {
                        MessageRole.USER -> "user_input"
                        MessageRole.ASSISTANT -> "model_output"
                        else -> continue
                    }
                    val text = message.parts.filterIsInstance<UIMessagePart.Text>()
                        .joinToString("\n") { it.text }.trim()
                    if (text.isEmpty()) continue
                    add(buildJsonObject {
                        put("type", type)
                        put("content", textContent(text))
                    })
                }
            }
            if (steps.isNotEmpty()) {
                put("input_mode", "silent")
                put("input", steps)
            }
            if (config.tools.isNotEmpty() || BuiltInTools.Search in config.builtInTools) {
                putJsonArray("tools") {
                    if (BuiltInTools.Search in config.builtInTools) {
                        add(buildJsonObject { put("type", "google_search") })
                    }
                    config.tools.forEach { tool ->
                        add(buildJsonObject {
                            put("type", "function")
                            put("name", tool.name)
                            put("description", tool.description)
                            put("parameters", json.encodeToJsonElement(tool.parametersOrEmptyObject()))
                        })
                    }
                }
            }
        }

    private fun textContent(text: String) = buildJsonArray {
        add(buildJsonObject {
            put("type", "text")
            put("text", text)
        })
    }

    fun text(text: String) = frame("input") { put("content", textContent(text)) }

    fun audio(pcm: ByteArray) = frame("input.audio.append") {
        put("data", Base64.getEncoder().encodeToString(pcm))
    }

    fun video(jpeg: ByteArray) = frame("input.video.append") {
        put("mime_type", "image/jpeg")
        put("data", Base64.getEncoder().encodeToString(jpeg))
    }

    fun toolResult(response: GeminiLiveToolResponse) = frame("function_result") {
        put("call_id", response.id)
        put("name", response.name)
        put("is_error", "error" in response.response)
        put("result", response.response)
    }

    private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String) = (this[key] as? JsonPrimitive)?.intOrNull

    fun decode(raw: String): List<GeminiLiveEvent> {
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return emptyList()
        val type = root.str("event_type") ?: return emptyList()
        return buildList {
            val usage = root["usage"] as? JsonObject
            if (usage != null) {
                val input = usage.int("total_input_tokens") ?: 0
                val output = (usage.int("total_output_tokens") ?: 0) + (usage.int("total_thought_tokens") ?: 0)
                add(GeminiLiveEvent.UsageMetadata(TokenUsage(
                    promptTokens = input,
                    completionTokens = output,
                    cachedTokens = usage.int("total_cached_tokens") ?: 0,
                    totalTokens = usage.int("total_tokens") ?: input + output,
                )))
            }
            when (type) {
                "interaction.created" -> {
                    root.str("interaction_id")?.takeIf { it.isNotBlank() }?.let {
                        add(GeminiLiveEvent.SessionResumptionUpdate(it, true))
                    }
                    add(GeminiLiveEvent.SetupComplete)
                }
                "interaction.connected" -> add(GeminiLiveEvent.SetupComplete)
                "interaction.requires_reconnection" -> add(GeminiLiveEvent.GoAway(null))
                "interaction.completed", "interaction.cancelled" -> add(GeminiLiveEvent.Completed)
                "interaction.status_update" -> when (root.str("status")) {
                    "idle" -> add(GeminiLiveEvent.TurnComplete)
                    "completed", "cancelled" -> add(GeminiLiveEvent.Completed)
                    "failed" -> add(protocolError(root))
                }
                "error" -> add(protocolError(root))
                "output.audio.append" -> {
                    val data = root.str("data") ?: return@buildList
                    val pcm = runCatching { Base64.getDecoder().decode(data) }.getOrNull() ?: return@buildList
                    if (pcm.isNotEmpty()) {
                        add(GeminiLiveEvent.AudioChunk(
                            pcm, root.str("mime_type") ?: GeminiLiveProtocolCodec.DEFAULT_OUTPUT_AUDIO_MIME_TYPE,
                        ))
                    }
                }
                "output.audio.stop" -> add(GeminiLiveEvent.GenerationComplete)
                "output.interrupted" -> add(GeminiLiveEvent.Interrupted)
                "output.transcript.start", "output.transcript.delta", "output.transcript.stop" -> {
                    val id = root.str("transcript_id")?.takeIf { it.isNotBlank() } ?: return@buildList
                    val role = when (root.str("source")) {
                        "user" -> MessageRole.USER
                        "model" -> MessageRole.ASSISTANT
                        else -> null
                    }
                    val delta = type == "output.transcript.delta"
                    add(GeminiLiveEvent.Transcript(
                        id = id,
                        role = role,
                        text = if (delta) root.str("text").orEmpty() else "",
                        finished = type == "output.transcript.stop",
                        interim = delta && root.str("transcription_type") == "interim",
                    ))
                }
                "function_call" -> {
                    val id = root.str("call_id")?.takeIf { it.isNotBlank() } ?: return@buildList
                    val name = root.str("name")?.takeIf { it.isNotBlank() } ?: return@buildList
                    val args = root["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                    add(GeminiLiveEvent.ToolCallRequested(listOf(GeminiLiveToolCall(id, name, args))))
                }
            }
        }
    }

    private fun protocolError(root: JsonObject): GeminiLiveEvent.Error {
        val error = root["error"] as? JsonObject
        val detail = listOfNotNull(error?.str("code"), error?.str("message")).joinToString(": ")
        return GeminiLiveEvent.Error(GeminiLiveException(
            GeminiLiveErrorCode.PROTOCOL_ERROR, detail.ifBlank { "Live Interactions error" },
        ))
    }
}
