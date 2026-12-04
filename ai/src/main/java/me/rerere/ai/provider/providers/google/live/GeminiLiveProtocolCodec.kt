package me.rerere.ai.provider.providers.google.live

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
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
import me.rerere.ai.util.removeElements
import java.util.Base64

/**
 * Codec for Gemini Live API (BidiGenerateContent) client/server JSON frames.
 *
 * Uses non-deprecated `realtimeInput` fields (`audio`, `video`, `text`, `audioStreamEnd`)
 * and strictly avoids non-null JSON assertions (`!!`).
 */
object GeminiLiveProtocolCodec {
    const val DEFAULT_INPUT_AUDIO_MIME_TYPE = "audio/pcm;rate=16000"
    const val DEFAULT_OUTPUT_AUDIO_MIME_TYPE = "audio/pcm;rate=24000"
    const val DEFAULT_VIDEO_MIME_TYPE = "image/jpeg"

    private val UNSUPPORTED_TOOL_SCHEMA_KEYS = listOf(
        "const",
        "exclusiveMaximum",
        "exclusiveMinimum",
        "format",
        "additionalProperties",
        "enum",
    )

    fun encodeSetup(
        config: GeminiLiveConfig,
        modelResourceName: String,
        resumptionHandle: String? = config.resumptionHandle,
    ): String {
        val payload = buildJsonObject {
            putJsonObject("setup") {
                put("model", modelResourceName)

                putJsonObject("generationConfig") {
                    val modalities = config.responseModalities
                        .map { it.trim().uppercase() }
                        .filter { it.isNotBlank() }
                        .ifEmpty { listOf("AUDIO") }
                    putJsonArray("responseModalities") {
                        modalities.forEach { add(JsonPrimitive(it)) }
                    }

                    config.temperature?.let { put("temperature", it) }

                    val voiceName = config.voiceName?.trim()?.takeIf { it.isNotBlank() }
                    if (voiceName != null) {
                        putJsonObject("speechConfig") {
                            putJsonObject("voiceConfig") {
                                putJsonObject("prebuiltVoiceConfig") {
                                    put("voiceName", voiceName)
                                }
                            }
                        }
                    }

                    val resolvedThinkingLevel = config.thinkingLevel?.let { level ->
                        googleThinkingLevel(config.modelId, level)
                    }
                    if (resolvedThinkingLevel != null || config.includeThoughts) {
                        putJsonObject("thinkingConfig") {
                            resolvedThinkingLevel?.let { put("thinkingLevel", it) }
                            if (config.includeThoughts) {
                                put("includeThoughts", true)
                            }
                        }
                    }
                }

                val systemText = config.systemInstruction?.trim()?.takeIf { it.isNotBlank() }
                if (systemText != null) {
                    putJsonObject("systemInstruction") {
                        putJsonArray("parts") {
                            add(
                                buildJsonObject {
                                    put("text", systemText)
                                }
                            )
                        }
                    }
                }

                if (config.enableInputTranscription) {
                    put("inputAudioTranscription", buildJsonObject {})
                }

                if (config.enableOutputTranscription) {
                    put("outputAudioTranscription", buildJsonObject {})
                }

                if (config.enableContextWindowCompression) {
                    putJsonObject("contextWindowCompression") {
                        put("slidingWindow", buildJsonObject {})
                    }
                }

                if (config.enableSessionResumption) {
                    val handle = resumptionHandle?.trim()?.takeIf { it.isNotBlank() }
                    putJsonObject("sessionResumption") {
                        if (handle != null) {
                            put("handle", handle)
                        }
                    }
                }

                val toolEntries = buildToolsArray(config)
                if (toolEntries.isNotEmpty()) {
                    put("tools", toolEntries)
                }
            }
        }
        return json.encodeToString(payload)
    }

    fun encodeRealtimeAudio(
        pcm16k: ByteArray,
        mimeType: String = DEFAULT_INPUT_AUDIO_MIME_TYPE,
    ): String {
        val base64 = Base64.getEncoder().encodeToString(pcm16k)
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("audio") {
                    put("mimeType", mimeType)
                    put("data", base64)
                }
            }
        }
        return json.encodeToString(payload)
    }

    fun encodeRealtimeVideo(
        frameBytes: ByteArray,
        mimeType: String = DEFAULT_VIDEO_MIME_TYPE,
    ): String {
        val base64 = Base64.getEncoder().encodeToString(frameBytes)
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                putJsonObject("video") {
                    put("mimeType", mimeType)
                    put("data", base64)
                }
            }
        }
        return json.encodeToString(payload)
    }

    fun encodeRealtimeText(text: String): String {
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                put("text", text)
            }
        }
        return json.encodeToString(payload)
    }

    fun encodeRealtimeAudioStreamEnd(): String {
        val payload = buildJsonObject {
            putJsonObject("realtimeInput") {
                put("audioStreamEnd", true)
            }
        }
        return json.encodeToString(payload)
    }

    fun encodeClientContent(
        messages: List<UIMessage>,
        turnComplete: Boolean = false,
    ): String? {
        val turns = buildJsonArray {
            messages.forEach { message ->
                val role = when (message.role) {
                    MessageRole.USER -> "user"
                    MessageRole.ASSISTANT -> "model"
                    MessageRole.SYSTEM, MessageRole.TOOL -> return@forEach
                }
                val text = message.parts
                    .filterIsInstance<UIMessagePart.Text>()
                    .map { it.text.trim() }
                    .filter { it.isNotBlank() }
                    .joinToString("\n")
                if (text.isBlank()) return@forEach

                add(
                    buildJsonObject {
                        put("role", role)
                        putJsonArray("parts") {
                            add(
                                buildJsonObject {
                                    put("text", text)
                                }
                            )
                        }
                    }
                )
            }
        }
        if (turns.isEmpty()) return null

        val payload = buildJsonObject {
            putJsonObject("clientContent") {
                put("turns", turns)
                put("turnComplete", turnComplete)
            }
        }
        return json.encodeToString(payload)
    }

    fun encodeClientTextTurn(
        text: String,
        turnComplete: Boolean = true,
    ): String {
        val payload = buildJsonObject {
            putJsonObject("clientContent") {
                putJsonArray("turns") {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            putJsonArray("parts") {
                                add(
                                    buildJsonObject {
                                        put("text", text)
                                    }
                                )
                            }
                        }
                    )
                }
                put("turnComplete", turnComplete)
            }
        }
        return json.encodeToString(payload)
    }

    fun encodeToolResponse(responses: List<GeminiLiveToolResponse>): String {
        val payload = buildJsonObject {
            putJsonObject("toolResponse") {
                putJsonArray("functionResponses") {
                    responses.forEach { response ->
                        add(
                            buildJsonObject {
                                if (response.id.isNotBlank()) {
                                    put("id", response.id)
                                }
                                put("name", response.name)
                                put("response", response.response)
                            }
                        )
                    }
                }
            }
        }
        return json.encodeToString(payload)
    }

    fun decodeServerMessage(rawJson: String): List<GeminiLiveEvent> {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }
            .getOrNull()
            ?: return emptyList()

        val events = mutableListOf<GeminiLiveEvent>()

        if (root.hasNonNullKey("setupComplete", "setup_complete")) {
            events += GeminiLiveEvent.SetupComplete
        }

        root.obj("serverContent", "server_content")?.let { serverContent ->
            parseServerContent(serverContent, events)
        }

        root.obj("sessionResumptionUpdate", "session_resumption_update")?.let { update ->
            val newHandle = update.str("newHandle", "new_handle")?.trim()?.takeIf { it.isNotBlank() }
            val resumable = update.bool("resumable") ?: false
            events += GeminiLiveEvent.SessionResumptionUpdate(
                newHandle = newHandle,
                resumable = resumable,
            )
        }

        root.obj("goAway", "go_away")?.let { goAway ->
            events += GeminiLiveEvent.GoAway(
                timeLeft = goAway.str("timeLeft", "time_left"),
            )
        }

        root.obj("toolCall", "tool_call")?.let { toolCall ->
            val calls = toolCall.arr("functionCalls", "function_calls")
                ?.mapNotNull { element ->
                    val callObj = element as? JsonObject ?: return@mapNotNull null
                    val name = callObj.str("name")?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    val id = callObj.str("id").orEmpty()
                    val args = callObj.obj("args") ?: JsonObject(emptyMap())
                    GeminiLiveToolCall(id = id, name = name, args = args)
                }
                .orEmpty()
            if (calls.isNotEmpty()) {
                events += GeminiLiveEvent.ToolCallRequested(calls)
            }
        }

        root.obj("toolCallCancellation", "tool_call_cancellation")?.let { cancellation ->
            val ids = cancellation.arr("ids")
                ?.mapNotNull { element ->
                    (element as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                }
                .orEmpty()
            if (ids.isNotEmpty()) {
                events += GeminiLiveEvent.ToolCallCancelled(ids)
            }
        }

        root.obj("usageMetadata", "usage_metadata")?.let { usageObj ->
            val promptTokens = usageObj.int("promptTokenCount", "prompt_token_count") ?: 0
            val completionTokens = usageObj.int(
                "responseTokenCount",
                "response_token_count",
                "candidatesTokenCount",
                "candidates_token_count",
            ) ?: 0
            val cachedTokens = usageObj.int("cachedContentTokenCount", "cached_content_token_count") ?: 0
            val totalTokens = usageObj.int("totalTokenCount", "total_token_count")
                ?: (promptTokens + completionTokens)
            events += GeminiLiveEvent.UsageMetadata(
                TokenUsage(
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    cachedTokens = cachedTokens,
                    totalTokens = totalTokens,
                )
            )
        }

        return events
    }

    private fun parseServerContent(
        serverContent: JsonObject,
        events: MutableList<GeminiLiveEvent>,
    ) {
        val modelTurn = serverContent.obj("modelTurn", "model_turn")
        modelTurn?.arr("parts")?.forEach { element ->
            val partObj = element as? JsonObject ?: return@forEach

            val inlineData = partObj.obj("inlineData", "inline_data")
            if (inlineData != null) {
                val mimeType = inlineData.str("mimeType", "mime_type") ?: DEFAULT_OUTPUT_AUDIO_MIME_TYPE
                val data = inlineData.str("data")
                if (mimeType.startsWith("audio/", ignoreCase = true) && !data.isNullOrBlank()) {
                    val decoded = runCatching { Base64.getDecoder().decode(data) }.getOrNull()
                    if (decoded != null && decoded.isNotEmpty()) {
                        events += GeminiLiveEvent.AudioChunk(
                            pcmData = decoded,
                            mimeType = mimeType,
                        )
                    }
                }
            }

            val text = partObj.str("text")
            if (!text.isNullOrEmpty()) {
                val isThought = partObj.bool("thought") ?: false
                events += GeminiLiveEvent.TextDelta(
                    text = text,
                    isThought = isThought,
                )
            }
        }

        serverContent.obj("inputTranscription", "input_transcription")?.let { transcription ->
            val text = transcription.str("text").orEmpty()
            val finished = transcription.bool("finished") ?: false
            if (text.isNotEmpty() || finished) {
                events += GeminiLiveEvent.InputTranscription(
                    text = text,
                    finished = finished,
                )
            }
        }

        serverContent.obj("outputTranscription", "output_transcription")?.let { transcription ->
            val text = transcription.str("text").orEmpty()
            val finished = transcription.bool("finished") ?: false
            if (text.isNotEmpty() || finished) {
                events += GeminiLiveEvent.OutputTranscription(
                    text = text,
                    finished = finished,
                )
            }
        }

        if (serverContent.bool("interrupted") == true) {
            events += GeminiLiveEvent.Interrupted
        }

        if (serverContent.bool("generationComplete", "generation_complete") == true) {
            events += GeminiLiveEvent.GenerationComplete
        }

        if (serverContent.bool("turnComplete", "turn_complete") == true) {
            events += GeminiLiveEvent.TurnComplete
        }
    }

    private fun buildToolsArray(config: GeminiLiveConfig): JsonArray = buildJsonArray {
        if (config.tools.isNotEmpty()) {
            add(
                buildJsonObject {
                    putJsonArray("functionDeclarations") {
                        config.tools.forEach { tool ->
                            add(
                                buildJsonObject {
                                    put("name", tool.name)
                                    put("description", tool.description)
                                    put(
                                        key = "parameters",
                                        element = json.encodeToJsonElement(tool.parametersOrEmptyObject())
                                            .removeElements(UNSUPPORTED_TOOL_SCHEMA_KEYS),
                                    )
                                }
                            )
                        }
                    }
                }
            )
        }

        config.builtInTools.forEach { builtInTool ->
            when (builtInTool) {
                BuiltInTools.Search -> add(
                    buildJsonObject {
                        put("googleSearch", buildJsonObject {})
                    }
                )

                BuiltInTools.UrlContext -> add(
                    buildJsonObject {
                        put("urlContext", buildJsonObject {})
                    }
                )

                BuiltInTools.ClaudeWebSearch,
                BuiltInTools.ClaudeWebSearchDisabled,
                BuiltInTools.GrokWebSearch,
                BuiltInTools.GrokXSearch,
                BuiltInTools.CodexWebSearch,
                BuiltInTools.CodexImageGeneration -> Unit
            }
        }
    }

    private fun JsonObject.firstElement(vararg keys: String): JsonElement? {
        for (key in keys) {
            val value = this[key]
            if (value != null && value !is JsonNull) return value
        }
        return null
    }

    private fun JsonObject.hasNonNullKey(vararg keys: String): Boolean =
        firstElement(*keys) != null

    private fun JsonObject.obj(vararg keys: String): JsonObject? =
        firstElement(*keys) as? JsonObject

    private fun JsonObject.arr(vararg keys: String): JsonArray? =
        firstElement(*keys) as? JsonArray

    private fun JsonObject.str(vararg keys: String): String? =
        (firstElement(*keys) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.bool(vararg keys: String): Boolean? =
        (firstElement(*keys) as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.int(vararg keys: String): Int? =
        (firstElement(*keys) as? JsonPrimitive)?.intOrNull
}
