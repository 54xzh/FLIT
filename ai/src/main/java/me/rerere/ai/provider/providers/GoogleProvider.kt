package me.rerere.ai.provider.providers

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.BuildConfig
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.core.parametersOrEmptyObject
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.AgentPlatformMode
import me.rerere.ai.provider.GooglePlatform
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.isGeminiImageModel
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.providers.vertex.ServiceAccountTokenProvider
import me.rerere.ai.registry.ModelRegistry
import me.rerere.ai.ui.GOOGLE_SKIP_THOUGHT_SIGNATURE_VALIDATOR
import me.rerere.ai.ui.GoogleThoughtMetadata
import me.rerere.ai.ui.ImageGenerationItem
import me.rerere.ai.ui.ImageGenerationResult
import me.rerere.ai.ui.MessageChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessageChoice
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.contentForModelInput
import me.rerere.ai.ui.metadataAs
import me.rerere.ai.ui.toMetadata
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.configureClientWithProxy
import me.rerere.ai.util.configureReferHeaders
import me.rerere.ai.util.encodeBase64
import me.rerere.ai.util.encodeBase64ForToolResult
import me.rerere.ai.util.HttpStatusException
import me.rerere.ai.util.json
import me.rerere.ai.util.mergeCustomBody
import me.rerere.ai.util.RawResponseException
import me.rerere.ai.util.removeElements
import me.rerere.ai.util.stringSafe
import me.rerere.ai.util.toHeaders
import me.rerere.common.http.await
import me.rerere.common.http.jsonPrimitiveOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.apache.commons.text.StringEscapeUtils
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.uuid.Uuid

import me.rerere.ai.provider.providers.google.googleThinkingLevel
import me.rerere.ai.provider.providers.google.InteractionsAPI

private const val TAG = "GoogleProvider"

class GoogleProvider(private val client: OkHttpClient) : Provider<ProviderSetting.Google> {
    private val keyRoulette = KeyRoulette.default()
    private val serviceAccountTokenProvider by lazy {
        ServiceAccountTokenProvider(client)
    }
    private val interactionsAPI by lazy {
        InteractionsAPI(client, keyRoulette, serviceAccountTokenProvider)
    }

    private fun buildUrl(providerSetting: ProviderSetting.Google, path: String): HttpUrl {
        return when {
            providerSetting.platform != GooglePlatform.AGENT_PLATFORM -> {
                val key = keyRoulette.next(providerSetting)
                "${providerSetting.baseUrl}/$path".toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("key", key)
                    .build()
            }

            providerSetting.agentPlatformMode == AgentPlatformMode.EXPRESS -> {
                "https://aiplatform.googleapis.com/v1/$path".toHttpUrl()
                    .newBuilder()
                    .addQueryParameter("key", keyRoulette.next(providerSetting))
                    .build()
            }

            else -> {
                "https://aiplatform.googleapis.com/v1/projects/${providerSetting.projectId}/locations/${providerSetting.location}/$path".toHttpUrl()
            }
        }
    }

    private suspend fun transformRequest(
        providerSetting: ProviderSetting.Google,
        request: Request
    ): Request {
        return if (
            providerSetting.platform == GooglePlatform.AGENT_PLATFORM &&
            providerSetting.agentPlatformMode == AgentPlatformMode.STANDARD
        ) {
            val accessToken = serviceAccountTokenProvider.fetchAccessToken(
                serviceAccountEmail = providerSetting.serviceAccountEmail.trim(),
                privateKeyPem = StringEscapeUtils.unescapeJson(providerSetting.privateKey.trim()),
            )
            request.newBuilder()
                .addHeader("Authorization", "Bearer $accessToken")
                .build()
        } else {
            request.newBuilder().build()
        }
    }

    override suspend fun listModels(providerSetting: ProviderSetting.Google): List<Model> =
        withContext(Dispatchers.IO) {
            // Express 模式的公开 REST 接口没有模型列表端点，模型可在界面中手动添加。
            if (
                providerSetting.platform == GooglePlatform.AGENT_PLATFORM &&
                providerSetting.agentPlatformMode == AgentPlatformMode.EXPRESS
            ) {
                return@withContext emptyList()
            }
            val url = buildUrl(providerSetting = providerSetting, path = "models?pageSize=100")
            val request = transformRequest(
                providerSetting = providerSetting,
                request = Request.Builder()
                    .url(url)
                    .get()
                    .build()
            )
            val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
            if (response.isSuccessful) {
                val body = response.body?.string() ?: error("empty body")
                if (BuildConfig.DEBUG) Log.d(TAG, "listModels: $body")
                parseListModelsResponse(body)
            } else {
                emptyList()
            }
        }

    internal fun parseListModelsResponse(body: String): List<Model> {
        val bodyObject = runCatching { json.parseToJsonElement(body) as? JsonObject }
            .getOrNull()
            ?: return emptyList()
        val models = bodyObject["models"] as? JsonArray ?: return emptyList()

        return models.mapNotNull { element ->
            val modelObject = element as? JsonObject ?: return@mapNotNull null

            val supportedGenerationMethods = (modelObject["supportedGenerationMethods"] as? JsonArray)
                ?.mapNotNull { method -> (method as? JsonPrimitive)?.contentOrNull }
                .orEmpty()
            val hasGenerateContent = "generateContent" in supportedGenerationMethods
            val hasEmbedContent = "embedContent" in supportedGenerationMethods
            val hasBidiGenerateContent = "bidiGenerateContent" in supportedGenerationMethods
            if (!hasGenerateContent && !hasEmbedContent && !hasBidiGenerateContent) {
                return@mapNotNull null
            }

            val rawName = (modelObject["name"] as? JsonPrimitive)?.contentOrNull
                ?: return@mapNotNull null
            val modelId = rawName.substringAfter("/")
            if (modelId.isBlank()) return@mapNotNull null

            val displayName = (modelObject["displayName"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: modelId

            val isLiveModel = (hasBidiGenerateContent && !hasGenerateContent) ||
                ModelRegistry.IS_GEMINI_LIVE_MODEL.getData(modelId)
            val modelType = when {
                isLiveModel -> ModelType.LIVE
                hasGenerateContent -> ModelType.CHAT
                else -> ModelType.EMBEDDING
            }

            Model(
                modelId = modelId,
                displayName = displayName,
                type = modelType,
            )
        }
    }

    private fun canUseInteractions(providerSetting: ProviderSetting.Google): Boolean {
        return providerSetting.useInteractionsApi &&
            !(providerSetting.platform == GooglePlatform.AGENT_PLATFORM && providerSetting.agentPlatformMode == AgentPlatformMode.EXPRESS)
    }

    override suspend fun generateText(
        providerSetting: ProviderSetting.Google,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): MessageChunk {
        if (canUseInteractions(providerSetting)) {
            return interactionsAPI.generateText(providerSetting, messages, params)
        }
        return withContext(Dispatchers.IO) {
        val requestBody = buildCompletionRequestBody(messages, params)
        val requestBodyJson = json.encodeToString(requestBody)
        params.onRequestBody?.invoke(requestBodyJson)

        val url = buildUrl(
            providerSetting = providerSetting,
            path = if (providerSetting.platform == GooglePlatform.AGENT_PLATFORM) {
                "publishers/google/models/${params.model.modelId}:generateContent"
            } else {
                "models/${params.model.modelId}:generateContent"
            }
        )

        val request = transformRequest(
            providerSetting = providerSetting,
            request = Request.Builder()
                .url(url)
                .headers(params.customHeaders.toHeaders())
                .post(
                    requestBodyJson.toRequestBody("application/json".toMediaType())
                )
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
            json.parseToJsonElement(bodyStr).jsonObject
        }.getOrElse { throwable ->
            throw RawResponseException(
                message = "Failed to parse response body: ${throwable.message}",
                rawResponse = bodyStr,
                cause = throwable,
            )
        }

        runCatching {
            val candidates = bodyJson["candidates"]!!.jsonArray
            val usage = bodyJson["usageMetadata"]!!.jsonObject

            MessageChunk(
                id = Uuid.random().toString(),
                model = params.model.modelId,
                choices = candidates.map { candidate ->
                    val candidateObj = candidate.jsonObject
                    UIMessageChoice(
                        message = parseMessage(candidateObj),
                        index = 0,
                        finishReason = candidateObj["finishReason"]?.jsonPrimitive?.contentOrNull,
                        delta = null
                    )
                },
                usage = parseUsageMeta(usage),
                finishReasons = candidates
                    .mapNotNull { candidate ->
                        candidate.jsonObject["finishReason"]?.jsonPrimitive?.contentOrNull
                    }
                    .filter { reason -> reason.isNotBlank() && reason != "unknown" }
                    .toSet(),
                rawResponse = bodyStr,
            )
        }.getOrElse { throwable ->
            throw RawResponseException(
                message = "Failed to parse response payload: ${throwable.message}",
                rawResponse = bodyStr,
                cause = throwable,
            )
        }
    }
}

    override suspend fun streamText(
        providerSetting: ProviderSetting.Google,
        messages: List<UIMessage>,
        params: TextGenerationParams,
    ): Flow<MessageChunk> {
        if (canUseInteractions(providerSetting)) {
            return interactionsAPI.streamText(providerSetting, messages, params)
        }
        return callbackFlow {
        val requestBody = buildCompletionRequestBody(messages, params)
        val requestBodyJson = json.encodeToString(requestBody)
        params.onRequestBody?.invoke(requestBodyJson)

        val url = buildUrl(
            providerSetting = providerSetting,
            path = if (providerSetting.platform == GooglePlatform.AGENT_PLATFORM) {
                "publishers/google/models/${params.model.modelId}:streamGenerateContent"
            } else {
                "models/${params.model.modelId}:streamGenerateContent"
            }
        ).newBuilder().addQueryParameter("alt", "sse").build()

        val request = transformRequest(
            providerSetting = providerSetting,
            request = Request.Builder()
                .url(url)
                .headers(params.customHeaders.toHeaders())
                .post(
                    requestBodyJson.toRequestBody("application/json".toMediaType())
                )
                .configureReferHeaders(providerSetting.baseUrl)
                .build()
        )

        // 请求体可能含 base64 附件（数 MB），任何构建类型都不写入日志。
        if (BuildConfig.DEBUG) Log.i(TAG, "streamText request body: ${requestBodyJson.length} chars")
        val rawEventBuffer = StringBuilder()

        val listener = object : EventSourceListener() {
            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String
            ) {
                if (BuildConfig.DEBUG) Log.i(TAG, "onEvent: $data")
                if (rawEventBuffer.isNotEmpty()) rawEventBuffer.append("\n")
                rawEventBuffer.append(data)

                val jsonData = runCatching { json.parseToJsonElement(data).jsonObject }
                    .getOrElse { throwable ->
                        close(
                            RawResponseException(
                                message = "Failed to parse stream event: ${throwable.message}",
                                rawResponse = rawEventBuffer.toString(),
                                cause = throwable,
                            )
                        )
                        return
                    }
                val messageChunk = runCatching {
                    parseStreamMessageChunk(
                        jsonData = jsonData,
                        modelId = params.model.modelId,
                        rawResponse = data,
                    )
                }.getOrElse { throwable ->
                    close(
                        RawResponseException(
                            message = "Failed to parse stream payload: ${throwable.message}",
                            rawResponse = rawEventBuffer.toString(),
                            cause = throwable,
                        )
                    )
                    return
                }

                if (messageChunk == null) return
                trySend(messageChunk)
            }

            override fun onFailure(
                eventSource: EventSource,
                t: Throwable?,
                response: Response?
            ) {
                var exception = t
                var rawFailureResponse = ""

                t?.printStackTrace()
                if (BuildConfig.DEBUG) println("[onFailure] 发生错误: ${t?.message}")

                try {
                    if (t == null && response != null) {
                        val bodyStr = response.body.stringSafe()
                        rawFailureResponse = bodyStr.orEmpty()
                        if (!bodyStr.isNullOrEmpty()) {
                            val bodyElement = json.parseToJsonElement(bodyStr)
                            if (BuildConfig.DEBUG) println(bodyElement)
                            if (bodyElement is JsonObject) {
                                exception = Exception(
                                    bodyElement["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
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
                    val raw = rawFailureResponse
                        .takeIf { it.isNotBlank() }
                        ?: rawEventBuffer.toString()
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
                println("[onClosed] 连接已关闭")
                close()
            }
        }

        val eventSource =
            EventSources.createFactory(client.configureClientWithProxy(providerSetting.proxy))
                .newEventSource(request, listener)

        awaitClose {
            println("[awaitClose] 关闭eventSource")
            eventSource.cancel()
        }
        // SSE 回调线程用 trySend 推送且不检查结果，默认 64 容量在下游繁忙时会静默丢块，放开为无限缓冲
    }.buffer(Channel.UNLIMITED)
    }

    private fun buildCompletionRequestBody(
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): JsonObject = buildJsonObject {
        // System message if available
        val systemMessage = messages.firstOrNull { it.role == MessageRole.SYSTEM }
        if (systemMessage != null && !params.model.outputModalities.contains(Modality.IMAGE)) {
            put("systemInstruction", buildJsonObject {
                putJsonArray("parts") {
                    add(buildJsonObject {
                        put(
                            "text",
                            systemMessage.parts.filterIsInstance<UIMessagePart.Text>()
                                .joinToString { it.text })
                    })
                }
            })
        }

        // Generation config
        put("generationConfig", buildJsonObject {
            if (params.temperature != null) put("temperature", params.temperature)
            if (params.topP != null) put("topP", params.topP)
            if (params.maxTokens != null) put("maxOutputTokens", params.maxTokens)
            if (params.model.outputModalities.contains(Modality.IMAGE)) {
                put("responseModalities", buildJsonArray {
                    add(JsonPrimitive("TEXT"))
                    add(JsonPrimitive("IMAGE"))
                })
            }
            if (params.model.abilities.contains(ModelAbility.REASONING)) {
                put("thinkingConfig", buildJsonObject {
                    put("includeThoughts", true)

                    val modelId = params.model.modelId
                    val usesProBudget = ModelRegistry.GEMINI_2_5_PRO.match(modelId)

                    if (usesProBudget || ModelRegistry.GEMINI_2_5_FLASH.match(modelId)) {
                        when (params.reasoningLevel) {
                            ReasoningLevel.AUTO -> Unit
                            ReasoningLevel.OFF -> if (!usesProBudget) {
                                put("thinkingBudget", 0)
                                put("includeThoughts", false)
                            }
                            else -> put("thinkingBudget", params.reasoningLevel.budgetTokens)
                        }
                    } else {
                        googleThinkingLevel(modelId, params.reasoningLevel)?.let {
                            put("thinkingLevel", it)
                        }
                    }
                })
            }
        })

        // Contents (user messages)
        put(
            "contents",
            buildContents(messages, params.model)
        )

        // Tools
        if (params.tools.isNotEmpty() && params.model.abilities.contains(ModelAbility.TOOL)) {
            put("tools", buildJsonArray {
                add(buildJsonObject {
                    put("functionDeclarations", buildJsonArray {
                        params.tools.forEach { tool ->
                            add(buildJsonObject {
                                put("name", JsonPrimitive(tool.name))
                                put("description", JsonPrimitive(tool.description))
                                put(
                                    key = "parameters",
                                    element = json.encodeToJsonElement(tool.parametersOrEmptyObject())
                                        .removeElements(
                                            listOf(
                                                "const",
                                                "exclusiveMaximum",
                                                "exclusiveMinimum",
                                                "format",
                                                "additionalProperties",
                                                "enum",
                                            )
                                        )
                                )
                            })
                        }
                    })
                })
            })
        }
        // Model BuiltIn Tools
        // 目前不能和工具调用兼容
        if (params.model.tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                params.model.tools.forEach { builtInTool ->
                    when (builtInTool) {
                        BuiltInTools.Search -> {
                            add(buildJsonObject {
                                put("google_search", buildJsonObject {})
                            })
                        }

                        BuiltInTools.ClaudeWebSearch -> Unit
                        BuiltInTools.ClaudeWebSearchDisabled -> Unit
                        BuiltInTools.GrokWebSearch -> Unit
                        BuiltInTools.GrokXSearch -> Unit
                        BuiltInTools.CodexWebSearch -> Unit
                        BuiltInTools.CodexImageGeneration -> Unit

                        BuiltInTools.UrlContext -> {
                            add(buildJsonObject {
                                put("url_context", buildJsonObject {})
                            })
                        }
                    }
                }
            })
        }

        // Safety Settings
        putJsonArray("safetySettings") {
            add(buildJsonObject {
                put("category", "HARM_CATEGORY_HARASSMENT")
                put("threshold", "OFF")
            })
            add(buildJsonObject {
                put("category", "HARM_CATEGORY_HATE_SPEECH")
                put("threshold", "OFF")
            })
            add(buildJsonObject {
                put("category", "HARM_CATEGORY_SEXUALLY_EXPLICIT")
                put("threshold", "OFF")
            })
            add(buildJsonObject {
                put("category", "HARM_CATEGORY_DANGEROUS_CONTENT")
                put("threshold", "OFF")
            })
            add(buildJsonObject {
                put("category", "HARM_CATEGORY_CIVIC_INTEGRITY")
                put("threshold", "OFF")
            })
        }
    }.mergeCustomBody(params.customBody)

    private fun commonRoleToGoogleRole(role: MessageRole): String {
        return when (role) {
            MessageRole.USER -> "user"
            MessageRole.SYSTEM -> "system"
            MessageRole.ASSISTANT -> "model"
            MessageRole.TOOL -> "user" // google api中, tool结果是用户role发送的
        }
    }

    private fun googleRoleToCommonRole(role: String): MessageRole {
        return when (role) {
            "user" -> MessageRole.USER
            "system" -> MessageRole.SYSTEM
            "model" -> MessageRole.ASSISTANT
            else -> error("Unknown role $role")
        }
    }

    private fun parseMessage(message: JsonObject): UIMessage {
        val role = googleRoleToCommonRole(
            message["role"]?.jsonPrimitive?.contentOrNull ?: "model"
        )
        val content = message["content"]?.jsonObject ?: error("No content")
        val parts = content["parts"]?.jsonArray?.mapNotNull { part ->
            parseMessagePart(part.jsonObject)
        } ?: emptyList()

        val groundingMetadata = message["groundingMetadata"]?.jsonObject
        if (BuildConfig.DEBUG) Log.i(TAG, "parseMessage: $groundingMetadata")
        val annotations = parseSearchGroundingMetadata(groundingMetadata)

        return UIMessage(
            role = role,
            parts = parts,
            annotations = annotations
        )
    }

    private fun parseStreamMessageChunk(
        jsonData: JsonObject,
        modelId: String,
        rawResponse: String,
    ): MessageChunk? {
        val candidates = jsonData["candidates"]?.jsonArray ?: return null
        if (candidates.isEmpty()) return null

        val choices = candidates.mapIndexedNotNull { index, candidate ->
            val candidateObj = candidate.jsonObject
            val content = candidateObj["content"]?.jsonObject ?: return@mapIndexedNotNull null
            if (content["parts"]?.jsonArray.isNullOrEmpty()) return@mapIndexedNotNull null

            val groundingMetadata = candidateObj["groundingMetadata"]?.jsonObject
            val message = parseMessage(buildJsonObject {
                put("role", JsonPrimitive("model"))
                put("content", content)
                groundingMetadata?.let { metadata ->
                    put("groundingMetadata", metadata)
                }
            })
            if (message.parts.isEmpty()) return@mapIndexedNotNull null

            UIMessageChoice(
                index = index,
                delta = message,
                message = null,
                finishReason = candidateObj["finishReason"]?.jsonPrimitive?.contentOrNull,
            )
        }

        return MessageChunk(
            id = Uuid.random().toString(),
            model = modelId,
            choices = choices,
            usage = parseUsageMeta(jsonData["usageMetadata"] as? JsonObject),
            finishReasons = candidates.mapNotNull { candidate ->
                candidate.jsonObject["finishReason"]?.jsonPrimitive?.contentOrNull
            }
                .filter { reason -> reason.isNotBlank() && reason != "unknown" }
                .toSet(),
            rawResponse = rawResponse,
        )
    }

    private fun parseSearchGroundingMetadata(jsonObject: JsonObject?): List<UIMessageAnnotation> {
        if (jsonObject == null) return emptyList()
        val groundingChunks = jsonObject["groundingChunks"]?.jsonArray ?: emptyList()
        val chunks = groundingChunks.mapNotNull { chunk ->
            val web = chunk.jsonObject["web"]?.jsonObject ?: return@mapNotNull null
            val uri = web["uri"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val title = web["title"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            UIMessageAnnotation.UrlCitation(
                title = title,
                url = uri
            )
        }
        if (BuildConfig.DEBUG) Log.i(TAG, "parseSearchGroundingMetadata: $chunks")
        return chunks
    }

    private fun parseMessagePart(jsonObject: JsonObject): UIMessagePart? {
        val thoughtSignatureMetadata = parseThoughtSignatureMetadata(jsonObject)
        return when {
            jsonObject.containsKey("text") -> {
                val thought = jsonObject["thought"]?.jsonPrimitive?.booleanOrNull ?: false
                val text = jsonObject["text"]?.jsonPrimitive?.content ?: ""
                if (thought) UIMessagePart.Reasoning(
                    reasoning = text,
                    createdAt = Clock.System.now(),
                    finishedAt = null,
                    metadata = thoughtSignatureMetadata,
                ) else UIMessagePart.Text(
                    text = text,
                    metadata = thoughtSignatureMetadata,
                )
            }

            jsonObject.containsKey("functionCall") -> {
                UIMessagePart.ToolCall(
                    toolCallId = "",
                    toolName = jsonObject["functionCall"]!!.jsonObject["name"]!!.jsonPrimitive.content,
                    arguments = json.encodeToString(jsonObject["functionCall"]!!.jsonObject["args"]),
                    metadata = thoughtSignatureMetadata,
                )
            }

            jsonObject.containsKey("inlineData") -> {
                val inlineData = jsonObject["inlineData"]!!.jsonObject
                val mime = inlineData["mimeType"]?.jsonPrimitive?.content ?: "image/png"
                val data = inlineData["data"]?.jsonPrimitive?.content ?: ""
                require(mime.startsWith("image/")) {
                    "Only image mime type is supported"
                }
                UIMessagePart.Image(
                    url = data,
                    metadata = thoughtSignatureMetadata,
                )
            }

            thoughtSignatureMetadata != null -> UIMessagePart.Text(
                text = "",
                metadata = thoughtSignatureMetadata,
            )

            else -> null
        }
    }

    private fun parseThoughtSignatureMetadata(jsonObject: JsonObject): JsonObject? {
        val thoughtSignature = jsonObject["thoughtSignature"]?.jsonPrimitive?.contentOrNull
            ?: jsonObject["thought_signature"]?.jsonPrimitive?.contentOrNull
        return thoughtSignature?.let { signature ->
            GoogleThoughtMetadata(thoughtSignature = signature).toMetadata()
        }
    }

    private fun buildContents(messages: List<UIMessage>, model: Model): JsonArray {
        return buildJsonArray {
            messages
                .filter { it.role != MessageRole.SYSTEM && it.isValidToUpload() }
                .forEach { message ->
                    val parts = buildJsonArray {
                        for (part in message.parts) {
                            when (part) {
                                is UIMessagePart.Text -> {
                                    val thoughtSignature = part.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature
                                    if (part.text.isBlank() && thoughtSignature == null) continue
                                    add(buildJsonObject {
                                        if (part.text.isNotEmpty()) {
                                            put("text", part.text)
                                        }
                                        thoughtSignature?.let {
                                            put("thoughtSignature", it)
                                        }
                                    })
                                }

                                is UIMessagePart.Image -> {
                                    part.encodeBase64(false).onSuccess { base64Data ->
                                        add(buildJsonObject {
                                            put("inlineData", buildJsonObject {
                                                put("mimeType", "image/png")
                                                put("data", base64Data.toGoogleInlineDataPayload())
                                            })
                                            part.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature?.let {
                                                put("thoughtSignature", it)
                                            }
                                        })
                                    }
                                }

                                is UIMessagePart.Video -> {
                                    part.encodeBase64(false).onSuccess { base64Data ->
                                        add(buildJsonObject {
                                            put("inlineData", buildJsonObject {
                                                put("mimeType", "video/mp4")
                                                put("data", base64Data.toGoogleInlineDataPayload())
                                            })
                                            part.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature?.let {
                                                put("thoughtSignature", it)
                                            }
                                        })
                                    }
                                }

                                is UIMessagePart.Audio -> {
                                    part.encodeBase64(false).onSuccess { base64Data ->
                                        add(buildJsonObject {
                                            put("inlineData", buildJsonObject {
                                                put("mimeType", "audio/mp3")
                                                put("data", base64Data.toGoogleInlineDataPayload())
                                            })
                                            part.metadataAs<GoogleThoughtMetadata>()?.thoughtSignature?.let {
                                                put("thoughtSignature", it)
                                            }
                                        })
                                    }
                                }

                                is UIMessagePart.ToolCall -> {
                                    val googleMetadata = part.metadataAs<GoogleThoughtMetadata>()
                                    val thoughtSignature = googleMetadata?.thoughtSignature
                                        ?: GOOGLE_SKIP_THOUGHT_SIGNATURE_VALIDATOR.takeIf {
                                            googleMetadata?.thoughtSignatureCleared == true
                                        }
                                    add(buildJsonObject {
                                        put("functionCall", buildJsonObject {
                                            put("name", part.toolName)
                                            put("args", json.parseToJsonElement(part.arguments))
                                        })
                                        thoughtSignature?.let {
                                            put("thoughtSignature", it)
                                        }
                                    })
                                }

                                is UIMessagePart.ToolResult -> {
                                    add(buildJsonObject {
                                        put("functionResponse", buildJsonObject {
                                            put("name", part.toolName)
                                            put("response", buildJsonObject {
                                                put("result", part.contentForModelInput(model))
                                            })
                                        })
                                    })
                                    part.images
                                        .filter { it.includeInModel && Modality.IMAGE in model.inputModalities }
                                        .forEach { image ->
                                            image.encodeBase64ForToolResult(withPrefix = false).onSuccess { data ->
                                                add(buildJsonObject {
                                                    put("inlineData", buildJsonObject {
                                                        put("mimeType", image.mimeType)
                                                        put("data", data)
                                                    })
                                                })
                                            }.onFailure {
                                                add(buildJsonObject {
                                                    put("text", "An image returned by ${part.toolName} is no longer available.")
                                                })
                                            }
                                        }
                                }

                                else -> {
                                    // Unsupported part type
                                }
                            }
                        }
                    }
                    if (parts.isEmpty()) return@forEach
                    add(buildJsonObject {
                        put("role", commonRoleToGoogleRole(message.role))
                        put("parts", parts)
                    })
                }
        }
    }

    private fun String.toGoogleInlineDataPayload(): String {
        return substringAfter("base64,", this)
    }

    private fun parseUsageMeta(jsonObject: JsonObject?): TokenUsage? {
        if (jsonObject == null) {
            return null
        }
        val promptTokens = jsonObject["promptTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        val thoughtTokens = jsonObject["thoughtsTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        val cachedTokens = jsonObject["cachedContentTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        val candidatesTokens = jsonObject["candidatesTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        val totalTokens = jsonObject["totalTokenCount"]?.jsonPrimitiveOrNull?.intOrNull ?: 0
        return TokenUsage(
            promptTokens = promptTokens,
            completionTokens = candidatesTokens + thoughtTokens,
            totalTokens = totalTokens,
            cachedTokens = cachedTokens
        )
    }

    override suspend fun generateImage(
        providerSetting: ProviderSetting,
        params: ImageGenerationParams
    ): ImageGenerationResult = withContext(Dispatchers.IO) {
        require(providerSetting is ProviderSetting.Google) {
            "Expected Google provider setting"
        }

        // nano-banana / gemini-3 image 等走 generateContent + imageConfig
        // 这是唯一能传 imageSize(1K/2K/4K) 的路径; Imagen 系仍走 :predict
        // 识别规则与能力推断共用 ModelRegistry, 避免两边规则不一致导致走错路径
        if (params.model.isGeminiImageModel()) {
            generateImageViaGenerateContent(providerSetting, params)
        } else {
            generateImageViaPredict(providerSetting, params)
        }
    }

    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    override suspend fun editImage(
        providerSetting: ProviderSetting,
        params: me.rerere.ai.provider.ImageEditParams,
    ): ImageGenerationResult = withContext(Dispatchers.IO) {
        require(providerSetting is ProviderSetting.Google) {
            "Expected Google provider setting"
        }
        require(params.model.isGeminiImageModel()) {
            "Google Imagen models do not support reference image editing; use a Gemini image model instead"
        }
        require(params.images.isNotEmpty()) {
            "At least one reference image is required"
        }
        generateImageViaGenerateContent(
            providerSetting = providerSetting,
            params = ImageGenerationParams(
                model = params.model,
                prompt = params.prompt,
                numOfImages = params.numOfImages,
                sizeOptions = params.sizeOptions,
                customHeaders = params.customHeaders,
                customBody = params.customBody,
            ),
            referenceImagePaths = params.images,
        )
    }

    // Imagen 系: 走 :predict, 用 parameters.aspectRatio (比例字符串), 不支持分辨率档位
    private suspend fun generateImageViaPredict(
        providerSetting: ProviderSetting.Google,
        params: ImageGenerationParams
    ): ImageGenerationResult {
        val requestBody = buildJsonObject {
            putJsonArray("instances") {
                add(buildJsonObject {
                    put("prompt", params.prompt)
                })
            }
            putJsonObject("parameters") {
                put("sampleCount", params.numOfImages)
                put("aspectRatio", params.sizeOptions.aspectRatio)
            }
        }.mergeCustomBody(params.customBody)

        val url = buildUrl(
            providerSetting = providerSetting,
            path = if (providerSetting.platform == GooglePlatform.AGENT_PLATFORM) {
                "publishers/google/models/${params.model.modelId}:predict"
            } else {
                "models/${params.model.modelId}:predict"
            }
        )

        val request = transformRequest(
            providerSetting = providerSetting,
            request = Request.Builder()
                .url(url)
                .headers(params.customHeaders.toHeaders())
                .post(
                    json.encodeToString(requestBody).toRequestBody("application/json".toMediaType())
                )
                .configureReferHeaders(providerSetting.baseUrl)
                .build()
        )

        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to generate image: ${response.code} ${response.body.string()}")
        }

        val bodyStr = response.body.string()
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject

        val predictions = bodyJson["predictions"]?.jsonArray ?: error("No predictions in response")

        val items = predictions.mapNotNull { prediction ->
            val predictionObj = prediction.jsonObject
            val bytesBase64Encoded = predictionObj["bytesBase64Encoded"]?.jsonPrimitive?.contentOrNull

            if (bytesBase64Encoded != null) {
                ImageGenerationItem(
                    data = bytesBase64Encoded,
                    mimeType = "image/png"
                )
            } else null
        }

        return ImageGenerationResult(items = items)
    }

    // nano-banana 系 (Gemini 3 image): 走 :generateContent
    // 关键字段: generationConfig.responseModalities=[IMAGE], imageConfig.aspectRatio + imageConfig.imageSize(1K/2K/4K)
    // 响应: candidates[].content.parts[].inlineData.{mimeType,data}
    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    private suspend fun generateImageViaGenerateContent(
        providerSetting: ProviderSetting.Google,
        params: ImageGenerationParams,
        referenceImagePaths: List<String> = emptyList(),
    ): ImageGenerationResult {
        val requestBody = buildJsonObject {
            putJsonArray("contents") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        referenceImagePaths.forEach { path ->
                            val file = java.io.File(path.removePrefix("file://"))
                            require(file.exists()) { "Reference image file does not exist: $path" }
                            val mime = when (file.extension.lowercase()) {
                                "jpg", "jpeg" -> "image/jpeg"
                                "webp" -> "image/webp"
                                else -> "image/png"
                            }
                            add(buildJsonObject {
                                putJsonObject("inlineData") {
                                    put("mimeType", mime)
                                    put("data", kotlin.io.encoding.Base64.encode(file.readBytes()))
                                }
                            })
                        }
                        add(buildJsonObject {
                            put("text", params.prompt)
                        })
                    }
                })
            }
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") {
                    add(JsonPrimitive("IMAGE"))
                }
                putJsonObject("imageConfig") {
                    put("aspectRatio", params.sizeOptions.aspectRatio)
                    put("imageSize", params.sizeOptions.resolutionTier.toGoogleSize())
                }
            }
        }.mergeCustomBody(params.customBody)

        val url = buildUrl(
            providerSetting = providerSetting,
            path = if (providerSetting.platform == GooglePlatform.AGENT_PLATFORM) {
                "publishers/google/models/${params.model.modelId}:generateContent"
            } else {
                "models/${params.model.modelId}:generateContent"
            }
        )

        val request = transformRequest(
            providerSetting = providerSetting,
            request = Request.Builder()
                .url(url)
                .headers(params.customHeaders.toHeaders())
                .post(
                    json.encodeToString(requestBody).toRequestBody("application/json".toMediaType())
                )
                .configureReferHeaders(providerSetting.baseUrl)
                .build()
        )

        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to generate image: ${response.code} ${response.body.string()}")
        }

        val bodyStr = response.body.string()
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject

        val candidates = bodyJson["candidates"]?.jsonArray ?: error("No candidates in response")
        val items = mutableListOf<ImageGenerationItem>()
        candidates.forEach { candidate ->
            val parts = candidate.jsonObject["content"]?.jsonObject?.get("parts")?.jsonArray ?: return@forEach
            parts.forEach { partEl ->
                val part = partEl.jsonObject
                val inlineData = part["inlineData"]?.jsonObject
                val data = inlineData?.get("data")?.jsonPrimitiveOrNull?.contentOrNull
                val mimeType = inlineData?.get("mimeType")?.jsonPrimitiveOrNull?.contentOrNull ?: "image/png"
                if (data != null) {
                    items.add(ImageGenerationItem(data = data, mimeType = mimeType))
                }
            }
        }

        if (items.isEmpty()) {
            error("No image generated. The model may have rejected the prompt.")
        }

        return ImageGenerationResult(items = items)
    }

    override suspend fun createEmbedding(
        providerSetting: ProviderSetting.Google,
        input: List<String>,
        model: Model,
        callTimeoutMillis: Long?,
    ): List<List<Float>> = withContext(Dispatchers.IO) {
        if (input.isEmpty()) {
            return@withContext emptyList()
        }

        if (BuildConfig.DEBUG) Log.d(TAG, "createEmbedding: model=${model.modelId}, inputSize=${input.size}")

        // For single input, use embedContent endpoint
        // For multiple inputs, use batchEmbedContents endpoint
        if (input.size == 1) {
            val requestBody = buildEmbeddingRequestBody(input = input, model = model)

            val url = buildUrl(
                providerSetting = providerSetting,
                path = if (providerSetting.platform == GooglePlatform.AGENT_PLATFORM) {
                    "publishers/google/models/${model.modelId}:embedContent"
                } else {
                    "models/${model.modelId}:embedContent"
                }
            )

            // URL 上挂着 ?key=<API Key>，发布版绝不能写进日志
            if (BuildConfig.DEBUG) Log.d(TAG, "createEmbedding: url=$url")
            if (BuildConfig.DEBUG) Log.d(TAG, "createEmbedding: requestBody=${json.encodeToString(requestBody)}")

            val request = transformRequest(
                providerSetting = providerSetting,
                request = Request.Builder()
                    .url(url)
                    .addHeader("Content-Type", "application/json")
                    .post(json.encodeToString(requestBody).toRequestBody("application/json".toMediaType()))
                    .build()
            )

            val call = client.configureClientWithProxy(providerSetting.proxy).newCall(request)
            if (callTimeoutMillis != null && callTimeoutMillis > 0) {
                call.timeout().timeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
            }
            val response = call.await()
            val bodyStr = response.body?.string() ?: ""
            
            Log.d(TAG, "createEmbedding: responseCode=${response.code}")
            if (BuildConfig.DEBUG) Log.d(TAG, "createEmbedding: responseBody=$bodyStr")
            
            if (!response.isSuccessful) {
                error("Failed to create embedding: ${response.code} $bodyStr")
            }

            val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
            val embedding = bodyJson["embedding"]?.jsonObject
                ?: error("No embedding in response: $bodyStr")
            val values = embedding["values"]?.jsonArray
                ?: error("No values in embedding response: $bodyStr")

            listOf(values.map { it.jsonPrimitive.content.toFloat() })
        } else {
            // Batch embedding
            val requestBody = buildEmbeddingRequestBody(input = input, model = model)

            val url = buildUrl(
                providerSetting = providerSetting,
                path = if (providerSetting.platform == GooglePlatform.AGENT_PLATFORM) {
                    "publishers/google/models/${model.modelId}:batchEmbedContents"
                } else {
                    "models/${model.modelId}:batchEmbedContents"
                }
            )

            // URL 上挂着 ?key=<API Key>，发布版绝不能写进日志
            if (BuildConfig.DEBUG) Log.d(TAG, "createEmbedding batch: url=$url")

            val request = transformRequest(
                providerSetting = providerSetting,
                request = Request.Builder()
                    .url(url)
                    .addHeader("Content-Type", "application/json")
                    .post(json.encodeToString(requestBody).toRequestBody("application/json".toMediaType()))
                    .build()
            )

            val call = client.configureClientWithProxy(providerSetting.proxy).newCall(request)
            if (callTimeoutMillis != null && callTimeoutMillis > 0) {
                call.timeout().timeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
            }
            val response = call.await()
            val bodyStr = response.body?.string() ?: ""
            
            Log.d(TAG, "createEmbedding batch: responseCode=${response.code}")
            
            if (!response.isSuccessful) {
                error("Failed to create batch embedding: ${response.code} $bodyStr")
            }

            val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
            val embeddings = bodyJson["embeddings"]?.jsonArray
                ?: error("No embeddings in batch response: $bodyStr")

            embeddings.map { embeddingObj ->
                val values = embeddingObj.jsonObject["values"]?.jsonArray
                    ?: error("No values in embedding")
                values.map { it.jsonPrimitive.content.toFloat() }
            }
        }
    }

    override fun buildEmbeddingRequestBodyForLog(
        providerSetting: ProviderSetting.Google,
        input: List<String>,
        model: Model,
    ): String? {
        if (input.isEmpty()) return null
        return json.encodeToString(buildEmbeddingRequestBody(input = input, model = model))
    }

    private fun buildEmbeddingRequestBody(input: List<String>, model: Model): JsonObject {
        return if (input.size == 1) {
            buildJsonObject {
                put("model", "models/${model.modelId}")
                put("content", buildJsonObject {
                    putJsonArray("parts") {
                        add(buildJsonObject {
                            put("text", input.first())
                        })
                    }
                })
            }
        } else {
            buildJsonObject {
                putJsonArray("requests") {
                    input.forEach { text ->
                        add(buildJsonObject {
                            put("model", "models/${model.modelId}")
                            put("content", buildJsonObject {
                                putJsonArray("parts") {
                                    add(buildJsonObject {
                                        put("text", text)
                                    })
                                }
                            })
                        })
                    }
                }
            }
        }
    }
}
