package me.rerere.ai.provider.providers.google

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.rerere.ai.BuildConfig
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.parametersOrEmptyObject
import me.rerere.ai.provider.AgentPlatformMode
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.GooglePlatform
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.providers.vertex.ServiceAccountTokenProvider
import me.rerere.ai.ui.GEMINI_BUILTIN_SIGNED_INTERACTION_STEP_TYPES
import me.rerere.ai.ui.GoogleThoughtMetadata
import me.rerere.ai.ui.MessageChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageChoice
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.contentForModelInput
import me.rerere.ai.ui.metadataAs
import me.rerere.ai.ui.toMetadata
import me.rerere.ai.util.HttpStatusException
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.RawResponseException
import me.rerere.ai.util.configureClientWithProxy
import me.rerere.ai.util.configureReferHeaders
import me.rerere.ai.util.encodeBase64
import me.rerere.ai.util.encodeBase64ForToolResult
import me.rerere.ai.util.json
import me.rerere.ai.util.mergeCustomBody
import me.rerere.ai.util.stringSafe
import me.rerere.ai.util.toHeaders
import me.rerere.common.http.await
import me.rerere.common.http.jsonPrimitiveOrNull
import me.rerere.common.http.sse.newEventSource
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import org.apache.commons.text.StringEscapeUtils
import kotlin.uuid.Uuid

private const val TAG = "InteractionsAPI"

// Vertex 上的 Interactions API 只开放 global 和 us/eu 多区域，不支持 us-central1 这类单区域
internal val VERTEX_INTERACTIONS_LOCATIONS = setOf("global", "us", "eu")


class InteractionsAPI(
    private val client: OkHttpClient,
    private val keyRoulette: KeyRoulette,
    private val serviceAccountTokenProvider: ServiceAccountTokenProvider,
) {

    internal fun buildUrl(providerSetting: ProviderSetting.Google): HttpUrl {
        return when {
            providerSetting.platform != GooglePlatform.AGENT_PLATFORM -> {
                "${providerSetting.baseUrl.trimEnd('/')}/interactions".toHttpUrl()
            }

            providerSetting.agentPlatformMode == AgentPlatformMode.EXPRESS -> {
                "https://aiplatform.googleapis.com/v1/interactions".toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("key", keyRoulette.next(providerSetting))
                    .build()
            }

            else -> {
                val location = providerSetting.location.trim().lowercase().ifBlank { "global" }
                val host = if (location == "global") {
                    "aiplatform.googleapis.com"
                } else {
                    "aiplatform.$location.rep.googleapis.com"
                }
                "https://$host/v1/projects/${providerSetting.projectId}/locations/$location/interactions".toHttpUrl()
            }
        }
    }

    internal suspend fun transformRequest(
        providerSetting: ProviderSetting.Google,
        request: Request
    ): Request {
        return when {
            providerSetting.platform != GooglePlatform.AGENT_PLATFORM -> {
                val key = keyRoulette.next(providerSetting)
                request.newBuilder()
                    .header("x-goog-api-key", key)
                    .build()
            }

            providerSetting.agentPlatformMode == AgentPlatformMode.STANDARD -> {
                val accessToken = serviceAccountTokenProvider.fetchAccessToken(
                    serviceAccountEmail = providerSetting.serviceAccountEmail.trim(),
                    privateKeyPem = StringEscapeUtils.unescapeJson(providerSetting.privateKey.trim()),
                )
                request.newBuilder()
                    .header("Authorization", "Bearer $accessToken")
                    .build()
            }

            else -> {
                request.newBuilder().build()
            }
        }
    }

    suspend fun generateText(
        providerSetting: ProviderSetting.Google,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): MessageChunk = withContext(Dispatchers.IO) {
        val requestBody = buildRequestBody(messages, params, stream = false)
        val requestBodyJson = json.encodeToString(requestBody)
        params.onRequestBody?.invoke(requestBodyJson)

        val url = buildUrl(providerSetting)
        val request = transformRequest(
            providerSetting = providerSetting,
            request = Request.Builder()
                .url(url)
                .headers(params.customHeaders.toHeaders())
                .post(requestBodyJson.toRequestBody("application/json".toMediaType()))
                .configureReferHeaders(providerSetting.baseUrl)
                .build()
        )

        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            val body = response.body?.string().orEmpty()
            val detail = body.ifBlank { response.message }
            throw HttpStatusException(
                statusCode = response.code,
                message = "Failed to get response: ${response.code} $detail",
            )
        }

        val bodyStr = response.body?.string() ?: ""
        val bodyJson = runCatching {
            json.parseToJsonElement(bodyStr) as? JsonObject
                ?: error("Interactions API response is not a JSON object")
        }.getOrElse { throwable ->
            throw RawResponseException(
                message = "Failed to parse response body: ${throwable.message}",
                rawResponse = bodyStr,
                cause = throwable,
            )
        }

        parseNonStreamResponse(bodyJson, params.model.modelId, bodyStr)
    }

    suspend fun streamText(
        providerSetting: ProviderSetting.Google,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<MessageChunk> = callbackFlow {
        val requestBody = buildRequestBody(messages, params, stream = true)
        val requestBodyJson = json.encodeToString(requestBody)
        params.onRequestBody?.invoke(requestBodyJson)

        val url = buildUrl(providerSetting)
        val request = transformRequest(
            providerSetting = providerSetting,
            request = Request.Builder()
                .url(url)
                .headers(params.customHeaders.toHeaders())
                .post(requestBodyJson.toRequestBody("application/json".toMediaType()))
                .configureReferHeaders(providerSetting.baseUrl)
                .build()
        )

        if (BuildConfig.DEBUG) Log.i(TAG, "streamText request body: ${requestBodyJson.length} chars")
        val rawEventBuffer = StringBuilder()
        val stepTracker = StepContextTracker()

        val listener = object : EventSourceListener() {
            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String
            ) {
                if (BuildConfig.DEBUG) Log.i(TAG, "onEvent [$type]: $data")
                if (rawEventBuffer.isNotEmpty()) rawEventBuffer.append("\n")
                rawEventBuffer.append(data)

                val jsonData = runCatching { parseStreamEventData(data) }
                    .getOrElse { throwable ->
                        sendSearchFinalization()
                        close(
                            RawResponseException(
                                message = "Failed to parse stream event: ${throwable.message}",
                                rawResponse = rawEventBuffer.toString(),
                                cause = throwable,
                            )
                        )
                        return
                    }
                if (jsonData == null) {
                    sendSearchFinalization()
                    close()
                    return
                }

                val messageChunk = runCatching {
                    parseStreamMessageChunk(
                        jsonData = jsonData,
                        eventType = type,
                        modelId = params.model.modelId,
                        rawResponse = data,
                        stepTracker = stepTracker,
                    )
                }.getOrElse { throwable ->
                    sendSearchFinalization()
                    close(
                        RawResponseException(
                            message = "Failed to parse stream payload: ${throwable.message}",
                            rawResponse = rawEventBuffer.toString(),
                            cause = throwable,
                        )
                    )
                    return
                }

                if (messageChunk != null) {
                    trySend(messageChunk)
                }
                if (type == "error" || jsonData["event_type"]?.jsonPrimitiveOrNull?.contentOrNull == "error") {
                    sendSearchFinalization()
                    close(RawResponseException(
                        message = (jsonData["error"] as? JsonObject)?.get("message")?.jsonPrimitiveOrNull?.contentOrNull ?: "Interactions stream failed",
                        rawResponse = rawEventBuffer.toString(),
                    ))
                }
            }

            private fun sendSearchFinalization() {
                val parts = stepTracker.finishSearches()
                if (parts.isNotEmpty()) trySend(MessageChunk(
                    id = Uuid.random().toString(),
                    model = params.model.modelId,
                    choices = listOf(UIMessageChoice(index = 0,
                        delta = UIMessage(role = MessageRole.ASSISTANT, parts = parts), message = null, finishReason = null)),
                ))
            }

            override fun onFailure(
                eventSource: EventSource,
                t: Throwable?,
                response: Response?
            ) {
                sendSearchFinalization()
                var exception = t
                var rawFailureResponse = ""
                t?.printStackTrace()
                if (BuildConfig.DEBUG) Log.e(TAG, "[onFailure] error: ${t?.message}")

                try {
                    if (t == null && response != null) {
                        val bodyStr = response.body.stringSafe()
                        rawFailureResponse = bodyStr.orEmpty()
                        if (!bodyStr.isNullOrEmpty()) {
                            val bodyElement = json.parseToJsonElement(bodyStr)
                            if (bodyElement is JsonObject) {
                                exception = Exception(
                                    (bodyElement["error"] as? JsonObject)
                                        ?.get("message")
                                        ?.jsonPrimitiveOrNull
                                        ?.contentOrNull
                                        ?: "unknown"
                                )
                            }
                        } else {
                            exception = Exception("Unknown error: ${response.code}")
                        }
                    }
                } catch (e: Throwable) {
                    e.printStackTrace()
                    exception = e
                } finally {
                    val exceptionWithStatus = response?.let { resp ->
                        HttpStatusException(
                            statusCode = resp.code,
                            message = exception?.message ?: "HTTP ${resp.code}",
                            cause = exception,
                        )
                    } ?: exception
                    val raw = rawFailureResponse.takeIf { it.isNotBlank() } ?: rawEventBuffer.toString()
                    close(
                        RawResponseException(
                            message = exceptionWithStatus?.message ?: "Stream failed",
                            rawResponse = raw,
                            cause = exceptionWithStatus,
                        )
                    )
                }
            }

            override fun onClosed(eventSource: EventSource) {
                if (BuildConfig.DEBUG) Log.i(TAG, "[onClosed] stream closed")
                sendSearchFinalization()
                close()
            }
        }

        val eventSource = client.configureClientWithProxy(providerSetting.proxy)
            .newEventSource(request, listener)

        awaitClose {
            if (BuildConfig.DEBUG) Log.i(TAG, "[awaitClose] cancel eventSource")
            eventSource.cancel()
        }
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO)

    internal fun parseStreamEventData(data: String): JsonObject? {
        if (data.trim() == "[DONE]") return null
        return json.parseToJsonElement(data) as? JsonObject
            ?: error("Interactions API stream event is not a JSON object")
    }

    internal fun buildRequestBody(
        messages: List<UIMessage>,
        params: TextGenerationParams,
        stream: Boolean,
    ): JsonObject = buildJsonObject {
        put("model", params.model.modelId)
        put("store", false)
        if (stream) {
            put("stream", true)
        }

        val outputsImage = Modality.IMAGE in params.model.outputModalities

        // System instruction (omitted for image-output models per upstream)
        val systemMessage = messages.firstOrNull { it.role == MessageRole.SYSTEM }
        val systemText = systemMessage?.parts
            ?.filterIsInstance<UIMessagePart.Text>()
            ?.joinToString("\n") { it.text }
            ?.takeIf { it.isNotBlank() }
        if (systemText != null && !outputsImage) {
            put("system_instruction", systemText)
        }

        // Multi-turn input steps
        put("input", buildInputSteps(messages, params.model))

        // Generation Config
        val generationConfig = buildJsonObject {
            if (params.temperature != null) put("temperature", params.temperature)
            if (params.topP != null) put("top_p", params.topP)
            if (params.maxTokens != null) put("max_output_tokens", params.maxTokens)

            if (params.model.abilities.contains(ModelAbility.REASONING)) {
                googleThinkingLevel(params.model.modelId, params.reasoningLevel)?.let {
                    put("thinking_level", it)
                }
                put("thinking_summaries", "auto")
            }
        }
        if (generationConfig.isNotEmpty()) {
            put("generation_config", generationConfig)
        }

        if (outputsImage) {
            putJsonArray("response_format") {
                add(buildJsonObject { put("type", "text") })
                add(buildJsonObject { put("type", "image") })
            }
        }

        // Flat tools array containing both built-in tools and custom functions
        val hasCustomTools = params.tools.isNotEmpty() && params.model.abilities.contains(ModelAbility.TOOL)
        val builtInTools = params.model.tools.mapNotNull { builtInTool ->
            when (builtInTool) {
                BuiltInTools.Search -> "google_search"
                BuiltInTools.UrlContext -> "url_context"
                else -> null
            }
        }
        if (hasCustomTools || builtInTools.isNotEmpty()) {
            putJsonArray("tools") {
                // Built-in tools: { "type": "google_search" }
                builtInTools.forEach { type ->
                    add(buildJsonObject {
                        put("type", type)
                    })
                }
                // Custom function tools: { "type": "function", "name": ..., "description": ..., "parameters": ... }
                if (hasCustomTools) {
                    params.tools.forEach { tool ->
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
    }.mergeCustomBody(params.customBody)

    private fun buildInputSteps(messages: List<UIMessage>, model: Model): JsonArray {
        return buildJsonArray {
            messages
                .filter { it.role != MessageRole.SYSTEM }
                .forEach { message ->
                    when (message.role) {
                        MessageRole.USER -> {
                            val contentList = buildJsonArray {
                                message.parts.forEach { part ->
                                    when (part) {
                                        is UIMessagePart.Text -> {
                                            if (part.text.isNotEmpty()) {
                                                add(buildJsonObject {
                                                    put("type", "text")
                                                    put("text", part.text)
                                                })
                                            }
                                        }
                                        is UIMessagePart.Image -> {
                                            part.toInteractionImageContent()?.let { add(it) }
                                        }
                                        is UIMessagePart.Video -> {
                                            part.encodeBase64(false).onSuccess { base64Data ->
                                                add(buildJsonObject {
                                                    put("type", "video")
                                                    put("data", base64Data.substringAfter("base64,"))
                                                    put("mime_type", "video/mp4")
                                                })
                                            }
                                        }
                                        is UIMessagePart.Audio -> {
                                            part.encodeBase64(false).onSuccess { base64Data ->
                                                add(buildJsonObject {
                                                    put("type", "audio")
                                                    put("data", base64Data.substringAfter("base64,"))
                                                    put("mime_type", "audio/mp3")
                                                })
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                            }
                            if (contentList.isNotEmpty()) {
                                add(buildJsonObject {
                                    put("type", "user_input")
                                    put("content", contentList)
                                })
                            }
                        }

                        MessageRole.ASSISTANT -> {
                            val hasClearedSignatures = message.parts.any {
                                it.metadataAs<GoogleThoughtMetadata>()?.thoughtSignatureCleared == true
                            }
                            val toolCallIdByStepKey = mutableMapOf<Pair<String, Int>, String>()
                            val toolCallArgsByStepKey = mutableMapOf<Pair<String, Int>, JsonObject>()
                            message.parts.filterIsInstance<UIMessagePart.ToolCall>().forEach { toolCall ->
                                val callId = toolCall.toolCallId.takeIf { it.isNotBlank() }
                                val parsedArgs = toolCall.arguments.takeIf { it.isNotBlank() }?.let { raw ->
                                    runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                                }
                                toolCall.metadataAs<GoogleThoughtMetadata>()?.interactionSteps.orEmpty()
                                    .filter { it.step["type"]?.jsonPrimitiveOrNull?.contentOrNull == "function_call" }
                                    .forEach { interactionStep ->
                                        val key = interactionStep.turnId to interactionStep.index
                                        if (callId != null) toolCallIdByStepKey[key] = callId
                                        if (parsedArgs != null) toolCallArgsByStepKey[key] = parsedArgs
                                    }
                            }

                            val indexedSteps = message.parts.flatMap {
                                it.metadataAs<GoogleThoughtMetadata>()?.interactionSteps.orEmpty()
                            }.groupBy { it.turnId to it.index }.values.map { snapshots ->
                                snapshots.maxBy { it.revision }
                            }
                            indexedSteps.groupBy { it.turnId }.values.forEach { turn ->
                                val skippedCallIds = mutableSetOf<String>()
                                val candidates = mutableListOf<JsonObject>()
                                turn.sortedBy { it.index }.forEach { indexedStep ->
                                    val key = indexedStep.turnId to indexedStep.index
                                    val step = reconcileFunctionCallStep(
                                        step = indexedStep.step,
                                        overrideId = toolCallIdByStepKey[key],
                                        fallbackArgs = toolCallArgsByStepKey[key],
                                    )
                                    if (shouldSkipInteractionStep(step, hasClearedSignatures, skippedCallIds)) {
                                        recordSkippedInteractionCallId(step, skippedCallIds)
                                    } else {
                                        candidates += step
                                    }
                                }
                                filterUnpairedServerToolSteps(candidates).forEach { add(it) }
                            }

                            val fallbackSkippedCallIds = mutableSetOf<String>()
                            val fallbackCandidates = mutableListOf<Pair<Int, JsonObject>>()
                            message.parts.forEachIndexed { partIndex, part ->
                                val googleMetadata = part.metadataAs<GoogleThoughtMetadata>()
                                if (!googleMetadata?.interactionSteps.isNullOrEmpty()) return@forEachIndexed
                                val interactionStep = googleMetadata?.interactionStep ?: return@forEachIndexed
                                val reconciled = if (part is UIMessagePart.ToolCall) {
                                    val parsedArgs = part.arguments.takeIf { it.isNotBlank() }?.let { raw ->
                                        runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                                    }
                                    reconcileFunctionCallStep(
                                        step = interactionStep,
                                        overrideId = part.toolCallId.takeIf { it.isNotBlank() },
                                        fallbackArgs = parsedArgs,
                                    )
                                } else {
                                    interactionStep
                                }
                                // Interactions 的 thought 与内置工具步骤带有服务端签名，
                                // 无状态续聊时必须逐字保留，不能按通用消息模型重新拼装；
                                // 手动清除思考签名后跳过无签名的 thought 与内置服务端工具步骤，避免换渠道校验失败。
                                if (shouldSkipInteractionStep(
                                        step = reconciled,
                                        hasClearedSignatures = hasClearedSignatures || googleMetadata.thoughtSignatureCleared == true,
                                        skippedCallIds = fallbackSkippedCallIds,
                                    )
                                ) {
                                    recordSkippedInteractionCallId(reconciled, fallbackSkippedCallIds)
                                } else {
                                    fallbackCandidates += partIndex to reconciled
                                }
                            }
                            val pairedFallbackByPartIndex = filterUnpairedServerToolEntries(fallbackCandidates).toMap()

                            message.parts.forEachIndexed messagePart@ { partIndex, part ->
                                val googleMetadata = part.metadataAs<GoogleThoughtMetadata>()
                                if (!googleMetadata?.interactionSteps.isNullOrEmpty()) return@messagePart
                                if (googleMetadata?.interactionStep != null) {
                                    pairedFallbackByPartIndex[partIndex]?.let { add(it) }
                                    return@messagePart
                                }

                                when (part) {
                                    is UIMessagePart.Reasoning -> {
                                        val signature = part.metadataAs<GoogleThoughtMetadata>()
                                            ?.thoughtSignature
                                            ?.takeIf { it.isNotBlank() }
                                            ?: return@messagePart
                                        add(buildJsonObject {
                                            put("type", "thought")
                                            put("signature", signature)
                                            if (part.reasoning.isNotBlank()) {
                                                putJsonArray("summary") {
                                                    add(buildJsonObject {
                                                        put("type", "text")
                                                        put("text", part.reasoning)
                                                    })
                                                }
                                            }
                                        })
                                    }

                                    is UIMessagePart.Text -> {
                                        if (part.text.isNotEmpty()) {
                                            addModelOutputStep(buildJsonObject {
                                                put("type", "text")
                                                put("text", part.text)
                                            })
                                        }
                                    }

                                    is UIMessagePart.Image -> {
                                        part.toInteractionImageContent()
                                            ?.let { content -> addModelOutputStep(content) }
                                    }

                                    is UIMessagePart.Audio -> {
                                        part.toInteractionMediaContent(type = "audio", fallbackMimeType = "audio/mp3")
                                            ?.let { content -> addModelOutputStep(content) }
                                    }

                                    is UIMessagePart.ToolCall -> {
                                        val signature = part.metadataAs<GoogleThoughtMetadata>()
                                            ?.thoughtSignature
                                            ?.takeIf { it.isNotBlank() }
                                        add(buildJsonObject {
                                            put("type", "function_call")
                                            put("name", part.toolName)
                                            put("id", part.toolCallId.ifBlank { "call_${Uuid.random()}" })
                                            val argsJson = runCatching {
                                                json.parseToJsonElement(part.arguments.ifBlank { "{}" }) as? JsonObject
                                            }.getOrNull() ?: buildJsonObject {}
                                            put("arguments", argsJson)
                                            if (signature != null) {
                                                put("signature", signature)
                                            }
                                        })
                                    }

                                    else -> Unit
                                }
                            }
                        }

                        MessageRole.TOOL -> {
                            message.parts.filterIsInstance<UIMessagePart.ToolResult>().forEach { result ->
                                add(buildJsonObject {
                                    put("type", "function_result")
                                    put("name", result.toolName)
                                    put("call_id", result.toolCallId.ifBlank { "call_default" })
                                    val contentList = buildJsonArray {
                                        val text = when (val res = result.contentForModelInput(model)) {
                                            is JsonPrimitive -> res.content
                                            else -> json.encodeToString(res)
                                        }
                                        add(buildJsonObject {
                                            put("type", "text")
                                            put("text", text)
                                        })
                                        result.images
                                            .filter { it.includeInModel && Modality.IMAGE in model.inputModalities }
                                            .forEach { img ->
                                                img.encodeBase64ForToolResult(withPrefix = false).onSuccess { data ->
                                                    add(buildJsonObject {
                                                        put("type", "image")
                                                        put("data", data)
                                                        put("mime_type", img.mimeType)
                                                    })
                                                }
                                            }
                                    }
                                    put("result", contentList)
                                })
                            }
                        }

                        else -> Unit
                    }
                }
        }
    }

    private fun kotlinx.serialization.json.JsonArrayBuilder.addModelOutputStep(content: JsonObject) {
        add(buildJsonObject {
            put("type", "model_output")
            putJsonArray("content") {
                add(content)
            }
        })
    }

    private fun UIMessagePart.Image.toInteractionImageContent(): JsonObject? {
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return buildJsonObject {
                put("type", "image")
                put("uri", url)
            }
        }
        val encoded = if (url.startsWith("data:")) {
            url
        } else {
            encodeBase64(withPrefix = true).getOrNull()
        } ?: return null

        if (encoded.startsWith("http://") || encoded.startsWith("https://")) {
            return buildJsonObject {
                put("type", "image")
                put("uri", encoded)
            }
        }

        val data = if (encoded.startsWith("data:")) {
            encoded.substringAfter("base64,", missingDelimiterValue = "")
        } else {
            encoded
        }
        if (data.isBlank()) return null

        val mimeType = if (encoded.startsWith("data:")) {
            encoded.substringAfter("data:")
                .substringBefore(";", missingDelimiterValue = "image/png")
                .ifBlank { "image/png" }
        } else {
            "image/png"
        }
        return buildJsonObject {
            put("type", "image")
            put("data", data)
            put("mime_type", mimeType)
        }
    }

    private fun UIMessagePart.Audio.toInteractionMediaContent(
        type: String,
        fallbackMimeType: String,
    ): JsonObject? = toInteractionMediaContent(url, type, fallbackMimeType) {
        encodeBase64(withPrefix = false).getOrNull()
    }

    private fun toInteractionMediaContent(
        url: String,
        type: String,
        fallbackMimeType: String,
        encodeFallback: () -> String?,
    ): JsonObject? {
        val data = if (url.startsWith("data:")) {
            url.substringAfter("base64,", missingDelimiterValue = "")
        } else {
            encodeFallback()
        }.orEmpty()
        if (data.isBlank()) return null

        val mimeType = if (url.startsWith("data:")) {
            url.substringAfter("data:").substringBefore(";", missingDelimiterValue = fallbackMimeType)
        } else {
            fallbackMimeType
        }
        return buildJsonObject {
            put("type", type)
            put("data", data)
            put("mime_type", mimeType)
        }
    }

    internal fun parseNonStreamResponse(
        bodyJson: JsonObject,
        modelId: String,
        rawResponse: String,
    ): MessageChunk {
        val tracker = StepContextTracker()
        var message = UIMessage(role = MessageRole.ASSISTANT, parts = emptyList())
        (bodyJson["steps"] as? JsonArray).orEmpty().forEachIndexed { index, element ->
            val step = element as? JsonObject ?: return@forEachIndexed
            listOf(
                buildJsonObject { put("index", index); put("step", step); put("event_type", "step.start") },
                buildJsonObject { put("index", index); put("event_type", "step.stop") },
            ).forEach { event ->
                parseStreamMessageChunk(event, null, modelId, rawResponse, tracker)?.let { message += it }
            }
        }
        val terminalEvent = buildJsonObject { put("interaction", bodyJson); put("event_type", "interaction.completed") }
        parseStreamMessageChunk(terminalEvent, null, modelId, rawResponse, tracker)?.let { message += it }
        val reason = bodyJson["status"]?.jsonPrimitiveOrNull?.contentOrNull
        return MessageChunk(
            id = bodyJson["id"]?.jsonPrimitiveOrNull?.contentOrNull ?: Uuid.random().toString(),
            model = modelId,
            choices = listOf(UIMessageChoice(index = 0, delta = null, message = message, finishReason = reason)),
            usage = parseUsage(bodyJson["usage"] as? JsonObject ?: bodyJson["usageMetadata"] as? JsonObject),
            finishReasons = reason?.let { setOf(it) } ?: emptySet(),
            rawResponse = rawResponse,
        )
    }

    internal fun parseStreamMessageChunk(
        jsonData: JsonObject,
        eventType: String?,
        modelId: String,
        rawResponse: String,
        stepTracker: StepContextTracker,
    ): MessageChunk? {
        val (parts, annotations) = stepTracker.consume(jsonData, eventType)
        val interaction = jsonData["interaction"] as? JsonObject
        val status = interaction?.get("status")?.jsonPrimitiveOrNull?.contentOrNull
            ?: jsonData["status"]?.jsonPrimitiveOrNull?.contentOrNull
        // 只有整个 interaction 的终态才结束回答，步骤结束不等于回答结束。
        val reason = status?.takeIf { it in setOf("completed", "incomplete", "failed", "cancelled", "requires_action") }
        val usage = parseUsage(jsonData["usage"] as? JsonObject
            ?: jsonData["usageMetadata"] as? JsonObject ?: interaction?.get("usage") as? JsonObject)
        if (parts.isEmpty() && annotations.isEmpty() && usage == null && reason == null) return null
        return MessageChunk(
            id = interaction?.get("id")?.jsonPrimitiveOrNull?.contentOrNull ?: Uuid.random().toString(),
            model = modelId,
            choices = if (parts.isNotEmpty() || annotations.isNotEmpty() || reason != null) {
                listOf(UIMessageChoice(
                    index = 0,
                    delta = UIMessage(role = MessageRole.ASSISTANT, parts = parts, annotations = annotations),
                    message = null,
                    finishReason = reason,
                ))
            } else emptyList(),
            usage = usage,
            finishReasons = reason?.let { setOf(it) } ?: emptySet(),
            rawResponse = rawResponse,
        )
    }

    private fun parseUsage(usageObj: JsonObject?): TokenUsage? {
        if (usageObj == null) return null
        val promptTokens = usageObj["total_input_tokens"]?.jsonPrimitiveOrNull?.intOrNull
            ?: usageObj["prompt_tokens"]?.jsonPrimitiveOrNull?.intOrNull
            ?: usageObj["promptTokenCount"]?.jsonPrimitiveOrNull?.intOrNull
            ?: 0
        val outputTokens = usageObj["total_output_tokens"]?.jsonPrimitiveOrNull?.intOrNull
            ?: usageObj["completion_tokens"]?.jsonPrimitiveOrNull?.intOrNull
            ?: usageObj["candidatesTokenCount"]?.jsonPrimitiveOrNull?.intOrNull
            ?: 0
        val thoughtTokens = usageObj["total_thought_tokens"]?.jsonPrimitiveOrNull?.intOrNull
            ?: usageObj["thoughtsTokenCount"]?.jsonPrimitiveOrNull?.intOrNull
            ?: 0
        val completionTokens = outputTokens + thoughtTokens
        val cachedTokens = usageObj["total_cached_tokens"]?.jsonPrimitiveOrNull?.intOrNull
            ?: usageObj["cached_tokens"]?.jsonPrimitiveOrNull?.intOrNull
            ?: usageObj["cachedContentTokenCount"]?.jsonPrimitiveOrNull?.intOrNull
            ?: 0
        val totalTokens = usageObj["total_tokens"]?.jsonPrimitiveOrNull?.intOrNull
            ?: usageObj["totalTokenCount"]?.jsonPrimitiveOrNull?.intOrNull
            ?: (promptTokens + completionTokens)

        return TokenUsage(
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            cachedTokens = cachedTokens,
            totalTokens = totalTokens
        )
    }

    private fun shouldSkipInteractionStep(
        step: JsonObject,
        hasClearedSignatures: Boolean,
        skippedCallIds: Set<String>,
    ): Boolean {
        val type = step["type"]?.jsonPrimitiveOrNull?.contentOrNull ?: return false
        val signature = step["signature"]?.jsonPrimitiveOrNull?.contentOrNull
            ?: step["thought_signature"]?.jsonPrimitiveOrNull?.contentOrNull
        val hasSignature = !signature.isNullOrBlank()
        if (type == "thought" && !hasSignature) return true
        if (type in GEMINI_BUILTIN_SIGNED_INTERACTION_STEP_TYPES) {
            if (hasClearedSignatures && !hasSignature) return true
            if (type.endsWith("_result")) {
                val callId = step["call_id"]?.jsonPrimitiveOrNull?.contentOrNull
                if (callId != null && callId in skippedCallIds) return true
            }
        }
        return false
    }

    private fun isServerToolCallType(type: String): Boolean =
        type.endsWith("_call") && type != "function_call"

    private fun isServerToolResultType(type: String): Boolean =
        type.endsWith("_result") && type != "function_result"

    private fun reconcileFunctionCallStep(
        step: JsonObject,
        overrideId: String?,
        fallbackArgs: JsonObject?,
    ): JsonObject {
        if (step["type"]?.jsonPrimitiveOrNull?.contentOrNull != "function_call") return step
        val existingId = step["id"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
        val existingCallId = step["call_id"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
        val updatedId = (overrideId ?: existingId ?: existingCallId)?.takeIf { it != existingId }
        val existingArgs = step["arguments"] as? JsonObject
        val updatedArgs = fallbackArgs?.takeIf { it.isNotEmpty() && (existingArgs == null || existingArgs.isEmpty()) }
        if (updatedId == null && updatedArgs == null) return step
        return JsonObject(step.toMutableMap().apply {
            updatedId?.let { put("id", JsonPrimitive(it)) }
            updatedArgs?.let { put("arguments", it) }
        })
    }

    private fun filterUnpairedServerToolSteps(steps: List<JsonObject>): List<JsonObject> =
        filterUnpairedServerToolEntries(steps.mapIndexed { idx, step -> idx to step }).map { it.second }

    private fun filterUnpairedServerToolEntries(
        entries: List<Pair<Int, JsonObject>>,
    ): List<Pair<Int, JsonObject>> {
        val callKeys = mutableSetOf<Pair<String, String>>()
        val resultKeys = mutableSetOf<Pair<String, String>>()
        entries.forEach { (_, step) ->
            val type = step["type"]?.jsonPrimitiveOrNull?.contentOrNull ?: return@forEach
            when {
                isServerToolCallType(type) -> {
                    val callId = step["id"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
                    if (callId != null) callKeys += (type.removeSuffix("_call") to callId)
                }

                isServerToolResultType(type) -> {
                    val callId = step["call_id"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
                    if (callId != null) resultKeys += (type.removeSuffix("_result") to callId)
                }
            }
        }
        val validPairs = callKeys intersect resultKeys
        return entries.filter { (_, step) ->
            val type = step["type"]?.jsonPrimitiveOrNull?.contentOrNull ?: return@filter true
            when {
                isServerToolCallType(type) -> {
                    val callId = step["id"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
                    callId != null && (type.removeSuffix("_call") to callId) in validPairs
                }

                isServerToolResultType(type) -> {
                    val callId = step["call_id"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
                    callId != null && (type.removeSuffix("_result") to callId) in validPairs
                }

                else -> true
            }
        }
    }

    private fun recordSkippedInteractionCallId(
        step: JsonObject,
        skippedCallIds: MutableSet<String>,
    ) {
        val type = step["type"]?.jsonPrimitiveOrNull?.contentOrNull ?: return
        if (type.endsWith("_call")) {
            step["id"]?.jsonPrimitiveOrNull?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?.let(skippedCallIds::add)
        }
    }

    internal class StepContextTracker : GoogleInteractionState()
}
