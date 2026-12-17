package me.rerere.ai.provider.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.provider.DecisionParams
import me.rerere.ai.provider.DecisionResult
import me.rerere.ai.provider.ImageEditParams
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.withAutomaticCapabilities
import me.rerere.ai.provider.providers.openai.gatewayCapabilities
import me.rerere.ai.provider.providers.openai.modelListRequest
import me.rerere.ai.provider.providers.openai.channelLabel
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.withDetectedDecisionType
import me.rerere.ai.provider.providers.openai.ChatCompletionsAPI
import me.rerere.ai.provider.providers.openai.OpenRouterModelCapabilityProvider
import me.rerere.ai.provider.providers.openai.ResponseAPI
import me.rerere.ai.ui.ImageGenerationItem
import me.rerere.ai.ui.ImageGenerationResult
import me.rerere.ai.ui.ImageQuality
import me.rerere.ai.ui.MessageChunk
import me.rerere.ai.ui.ResolutionTier
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.util.KeyRoulette
import me.rerere.ai.util.HttpStatusException
import me.rerere.ai.util.RawResponseException
import me.rerere.ai.util.configureClientWithProxy
import me.rerere.ai.util.configureReferHeaders
import me.rerere.ai.util.json
import me.rerere.ai.util.mergeCustomBody
import me.rerere.ai.util.toHeaders
import me.rerere.common.http.await
import me.rerere.common.http.getByKey
import me.rerere.common.http.jsonPrimitiveOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class OpenAIProvider(
    private val client: OkHttpClient,
    private val openRouterModelCapabilityProvider: OpenRouterModelCapabilityProvider? = null,
) : Provider<ProviderSetting.OpenAI> {
    private val keyRoulette = KeyRoulette.default()

    private val chatCompletionsAPI = ChatCompletionsAPI(client = client, keyRoulette = keyRoulette)
    private val responseAPI = ResponseAPI(client = client, keyRoulette = keyRoulette)


    override suspend fun listModels(providerSetting: ProviderSetting.OpenAI): List<Model> =
        withContext(Dispatchers.IO) {
            val key = keyRoulette.next(providerSetting)
            
            // Fetch regular models
            val regularModels = fetchModelsFromUrl(
                url = providerSetting.resolveModelsEndpoint(),
                key = key,
                providerSetting = providerSetting
            )
            
            // For OpenRouter, also fetch embedding models using output_modalities filter
            // OpenRouter's /models endpoint doesn't return embedding models by default
            val isOpenRouter = providerSetting.baseUrl.contains("openrouter.ai", ignoreCase = true)
            val embeddingModels = if (isOpenRouter) {
                fetchModelsFromUrl(
                    url = "${providerSetting.baseUrl}/models?output_modalities=embeddings",
                    key = key,
                    providerSetting = providerSetting,
                    forceEmbeddingType = true
                )
            } else {
                emptyList()
            }
            
            // Combine and deduplicate by model ID
            val allModels = (regularModels + embeddingModels)
                .distinctBy { it.modelId }
            
            allModels
        }
    
    private suspend fun fetchModelsFromUrl(
        url: String,
        key: String,
        providerSetting: ProviderSetting.OpenAI,
        forceEmbeddingType: Boolean = false
    ): List<Model> {
        val request = modelListRequest(url, key)
        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            // Don't fail completely if embedding endpoint fails, just return empty
            if (forceEmbeddingType) {
                return emptyList()
            }
            error("Failed to get models: ${response.code} ${response.body?.string()}")
        }

        val bodyStr = response.body?.string() ?: ""
        val bodyJson = json.parseToJsonElement(bodyStr) as? JsonObject ?: return emptyList()
        val data = (bodyJson["data"] as? JsonArray)
            ?: (bodyJson["models"] as? JsonArray)
            ?: return emptyList()

        return data.mapNotNull { modelJson ->
            val modelObj = modelJson as? JsonObject ?: return@mapNotNull null
            val id = modelObj["id"]?.jsonPrimitiveOrNull?.contentOrNull
                ?: modelObj["name"]?.jsonPrimitiveOrNull?.contentOrNull
                ?: return@mapNotNull null

            // Check if model is embedding type via:
            // 1. Model ID contains "embed"
            // 2. architecture.modality contains "embedding" (OpenRouter format)
            // 3. architecture.output_modalities contains "embedding" (OpenRouter array format)
            // 4. Forced by forceEmbeddingType parameter (for OpenRouter embedding endpoint)
            val architecture = modelObj["architecture"] as? JsonObject
            val modality = architecture?.get("modality")?.jsonPrimitiveOrNull?.contentOrNull
            val outputModalities = (architecture?.get("output_modalities") as? JsonArray)
                ?.mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull }
                ?: emptyList()
            
            val isEmbedding = forceEmbeddingType ||
                id.contains("embed", ignoreCase = true) ||
                modality?.contains("embedding", ignoreCase = true) == true ||
                outputModalities.any { it.contains("embedding", ignoreCase = true) }
            
            // Extract icon URL if available (some APIs provide this)
            val iconUrl = modelObj["icon"]?.jsonPrimitiveOrNull?.contentOrNull
                ?: architecture?.get("icon")?.jsonPrimitiveOrNull?.contentOrNull
            
            // Extract provider slug from model ID (e.g., "anthropic/claude-3.5" -> "anthropic")
            // Used for LobeHub CDN icon lookup
            val providerSlug = if (id.contains("/")) id.substringBefore("/") else null
            
            val baseModel = Model(
                modelId = id,
                displayName = modelObj["display_name"]?.jsonPrimitiveOrNull?.contentOrNull
                    ?: modelObj["name"]?.jsonPrimitiveOrNull?.contentOrNull
                    ?: id,
                type = if (isEmbedding) me.rerere.ai.provider.ModelType.EMBEDDING else me.rerere.ai.provider.ModelType.CHAT,
                outputModalities = listOf(me.rerere.ai.provider.Modality.TEXT),
                iconUrl = iconUrl,
                channelLabel = modelObj.channelLabel(),
                ownedBy = (modelObj["owned_by"] as? JsonPrimitive)
                    ?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() },
                providerSlug = providerSlug
            ).withDetectedDecisionType()

            if (forceEmbeddingType) {
                baseModel
            } else {
                val capability = openRouterModelCapabilityProvider?.resolve(id)
                val gateway = if (isEmbedding) null else modelObj.gatewayCapabilities()
                if (capability == null && gateway == null) baseModel
                else baseModel.copy(gatewayCapabilities = gateway).withAutomaticCapabilities(capability)
            }
        }
    }

    override suspend fun getBalance(providerSetting: ProviderSetting.OpenAI): String = withContext(Dispatchers.IO) {
        val key = keyRoulette.next(providerSetting)
        val url = if (providerSetting.balanceOption.apiPath.startsWith("http")) {
            providerSetting.balanceOption.apiPath
        } else {
            "${providerSetting.baseUrl}${providerSetting.balanceOption.apiPath}"
        }
        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $key")
            .get()
            .build()
        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to get balance: ${response.code} ${response.body?.string()}")
        }

        val bodyStr = response.body.string()
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
        val value = bodyJson.getByKey(providerSetting.balanceOption.resultPath)
        val digitalValue = value.toFloatOrNull()
        if(digitalValue != null) {
            "%.2f".format(digitalValue)
        } else {
            value
        }
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): Flow<MessageChunk> = if (providerSetting.useResponseApi) {
        responseAPI.streamText(
            providerSetting = providerSetting,
            messages = messages,
            params = params
        )
    } else {
        chatCompletionsAPI.streamText(
            providerSetting = providerSetting,
            messages = messages,
            params = params
        )
    }

    override suspend fun generateText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): MessageChunk = if (providerSetting.useResponseApi) {
        responseAPI.generateText(
            providerSetting = providerSetting,
            messages = messages,
            params = params
        )
    } else {
        chatCompletionsAPI.generateText(
            providerSetting = providerSetting,
            messages = messages,
            params = params
        )
    }

    override suspend fun generateImage(
        providerSetting: ProviderSetting,
        params: ImageGenerationParams
    ): ImageGenerationResult = withContext(Dispatchers.IO) {
        require(providerSetting is ProviderSetting.OpenAI) {
            "Expected OpenAI provider setting"
        }

        val key = keyRoulette.next(providerSetting)
        val requestBody = json.encodeToString(buildImageGenerationBody(providerSetting, params))

        val request = Request.Builder()
            .url(resolveImageGenerationUrl(providerSetting))
            .headers(params.customHeaders.toHeaders())
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .configureReferHeaders(providerSetting.baseUrl)
            .post(requestBody.toRequestBody("application/json".toMediaType()))
            .build()

        val proxyClient = client.configureClientWithProxy(providerSetting.proxy)
        val response = proxyClient.newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to generate image: ${response.code} ${response.body?.string()}")
        }

        val bodyStr = response.body?.string() ?: ""
        ImageGenerationResult(items = parseImageResponse(bodyStr, proxyClient))
    }

    override suspend fun editImage(
        providerSetting: ProviderSetting,
        params: ImageEditParams
    ): ImageGenerationResult = withContext(Dispatchers.IO) {
        require(providerSetting is ProviderSetting.OpenAI) {
            "Expected OpenAI provider setting"
        }
        require(params.images.isNotEmpty()) {
            "At least one image is required"
        }

        val key = keyRoulette.next(providerSetting)
        val proxyClient = client.configureClientWithProxy(providerSetting.proxy)

        // OpenRouter 专用图像接口为 POST /images，参考图通过 JSON 的 input_references 传入
        if (isOpenRouter(providerSetting)) {
            return@withContext ImageGenerationResult(
                items = editImageWithInputReferences(providerSetting, params, key, proxyClient)
            )
        }

        // xAI 的 /images/edits 要求 application/json，并用 image/images 字段传 data URI
        if (isXai(providerSetting, params.model)) {
            return@withContext ImageGenerationResult(
                items = editImageWithXaiJson(providerSetting, params, key, proxyClient)
            )
        }

        val modelId = params.model.modelId
        val isGptImage2 = modelId.contains("gpt-image-2", ignoreCase = true)
        val isDalle3 = modelId.contains("dall-e-3", ignoreCase = true)
        val resolvedSize = resolveImageSize(providerSetting, params.model, params.sizeOptions)

        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", modelId)
            .addFormDataPart("prompt", params.prompt)
            .addFormDataPart("n", (if (isDalle3) 1 else params.numOfImages.coerceIn(1, 10)).toString())
        if (!resolvedSize.isNullOrBlank()) {
            bodyBuilder.addFormDataPart("size", resolvedSize)
        }
        if (isGptImage2) {
            bodyBuilder.addFormDataPart("quality", params.sizeOptions.quality.toOpenAIQuality())
        }

        val imageFieldName = if (params.images.size == 1) "image" else "image[]"
        params.images.forEach { path ->
            val imageFile = File(path.removePrefix("file://"))
            require(imageFile.exists()) {
                "Image file does not exist: $path"
            }
            require(imageFile.extension.lowercase() in SUPPORTED_EDIT_IMAGE_EXTENSIONS) {
                "Unsupported image file type for OpenAI edit: ${imageFile.extension}"
            }
            bodyBuilder.addFormDataPart(
                imageFieldName,
                imageFile.name,
                imageFile.asRequestBody(imageFile.imageMediaType().toMediaType())
            )
        }

        params.customBody.forEach { customBody ->
            if (customBody.key.isNotBlank()) {
                val value = (customBody.value as? JsonPrimitive)?.contentOrNull ?: customBody.value.toString()
                bodyBuilder.addFormDataPart(customBody.key, value)
            }
        }

        val request = Request.Builder()
            .url(resolveImageEditUrl(providerSetting))
            .headers(params.customHeaders.toHeaders())
            .addHeader("Authorization", "Bearer $key")
            .configureReferHeaders(providerSetting.baseUrl)
            .post(bodyBuilder.build())
            .build()

        val response = proxyClient.newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to edit image: ${response.code} ${response.body?.string()}")
        }
        val bodyStr = response.body?.string() ?: ""
        ImageGenerationResult(items = parseImageResponse(bodyStr, proxyClient))
    }

    internal fun isOpenRouter(providerSetting: ProviderSetting.OpenAI): Boolean {
        val host = providerSetting.baseUrl.toHttpUrlOrNull()?.host?.lowercase()
        return host == "openrouter.ai" || host?.endsWith(".openrouter.ai") == true
    }

    internal fun isXai(providerSetting: ProviderSetting.OpenAI, model: Model): Boolean {
        // 只匹配 x.ai 本身及其子域名，避免 "xxx-max.ai" 之类的中转域名被误判
        val host = providerSetting.baseUrl.toHttpUrlOrNull()?.host?.lowercase()
        return host == "x.ai" || host?.endsWith(".x.ai") == true ||
            model.modelId.contains("grok", ignoreCase = true)
    }

    internal fun resolveImageGenerationUrl(providerSetting: ProviderSetting.OpenAI): String {
        val base = providerSetting.baseUrl.trimEnd('/')
        return if (isOpenRouter(providerSetting)) "$base/images" else "$base/images/generations"
    }

    internal fun resolveImageEditUrl(providerSetting: ProviderSetting.OpenAI): String {
        val base = providerSetting.baseUrl.trimEnd('/')
        return if (isOpenRouter(providerSetting)) "$base/images" else "$base/images/edits"
    }

    @OptIn(ExperimentalEncodingApi::class)
    internal fun buildOpenRouterEditBody(
        providerSetting: ProviderSetting.OpenAI,
        params: ImageEditParams,
    ): JsonObject = buildJsonObject {
        put("model", params.model.modelId)
        put("prompt", params.prompt)
        put("n", params.numOfImages.coerceIn(1, 10))
        resolveImageSize(providerSetting, params.model, params.sizeOptions)?.let {
            put("size", it)
        }
        putJsonArray("input_references") {
            params.images.forEach { path ->
                val dataUri = encodeImageFileAsDataUri(path)
                addJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") {
                        put("url", dataUri)
                    }
                }
            }
        }
    }.mergeCustomBody(params.customBody)

    @OptIn(ExperimentalEncodingApi::class)
    internal fun buildXaiEditBody(
        params: ImageEditParams,
    ): JsonObject = buildJsonObject {
        put("model", params.model.modelId)
        put("prompt", params.prompt)
        put("n", params.numOfImages.coerceIn(1, 10))
        if (params.images.size == 1) {
            putJsonObject("image") {
                put("url", encodeImageFileAsDataUri(params.images.first()))
                put("type", "image_url")
            }
        } else {
            putJsonArray("images") {
                params.images.forEach { path ->
                    addJsonObject {
                        put("url", encodeImageFileAsDataUri(path))
                        put("type", "image_url")
                    }
                }
            }
        }
    }.mergeCustomBody(params.customBody)

    @OptIn(ExperimentalEncodingApi::class)
    private fun encodeImageFileAsDataUri(path: String): String {
        val imageFile = File(path.removePrefix("file://"))
        require(imageFile.exists()) {
            "Image file does not exist: $path"
        }
        return "data:${imageFile.imageMediaType()};base64,${Base64.encode(imageFile.readBytes())}"
    }

    private suspend fun editImageWithInputReferences(
        providerSetting: ProviderSetting.OpenAI,
        params: ImageEditParams,
        key: String,
        proxyClient: OkHttpClient,
    ): List<ImageGenerationItem> {
        val requestBody = json.encodeToString(buildOpenRouterEditBody(providerSetting, params))
        val request = Request.Builder()
            .url(resolveImageEditUrl(providerSetting))
            .headers(params.customHeaders.toHeaders())
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .configureReferHeaders(providerSetting.baseUrl)
            .post(requestBody.toRequestBody("application/json".toMediaType()))
            .build()

        val response = proxyClient.newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to edit image: ${response.code} ${response.body?.string()}")
        }
        val bodyStr = response.body?.string() ?: ""
        return parseImageResponse(bodyStr, proxyClient)
    }

    private suspend fun editImageWithXaiJson(
        providerSetting: ProviderSetting.OpenAI,
        params: ImageEditParams,
        key: String,
        proxyClient: OkHttpClient,
    ): List<ImageGenerationItem> {
        val requestBody = json.encodeToString(buildXaiEditBody(params))
        val request = Request.Builder()
            .url(resolveImageEditUrl(providerSetting))
            .headers(params.customHeaders.toHeaders())
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .configureReferHeaders(providerSetting.baseUrl)
            .post(requestBody.toRequestBody("application/json".toMediaType()))
            .build()

        val response = proxyClient.newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to edit image: ${response.code} ${response.body?.string()}")
        }
        val bodyStr = response.body?.string() ?: ""
        return parseImageResponse(bodyStr, proxyClient)
    }

    internal fun buildImageGenerationBody(
        providerSetting: ProviderSetting.OpenAI,
        params: ImageGenerationParams,
    ): JsonObject = buildJsonObject {
        val modelId = params.model.modelId
        val isGptImage2 = modelId.contains("gpt-image-2", ignoreCase = true)
        val isDalle3 = modelId.contains("dall-e-3", ignoreCase = true)

        put("model", modelId)
        put("prompt", params.prompt)
        // DALL-E 3 only supports n=1, 其它模型上限 10
        put("n", if (isDalle3) 1 else params.numOfImages.coerceIn(1, 10))
        resolveImageSize(providerSetting, params.model, params.sizeOptions)?.let {
            put("size", it)
        }
        // quality 仅 gpt-image-2 等支持的模型才传
        if (isGptImage2) {
            put("quality", params.sizeOptions.quality.toOpenAIQuality())
        }
    }.mergeCustomBody(params.customBody)

    internal fun resolveImageSize(
        providerSetting: ProviderSetting.OpenAI,
        model: Model,
        sizeOptions: me.rerere.ai.ui.ImageSizeOptions,
    ): String? {
        if (!isOpenRouter(providerSetting) && isXai(providerSetting, model)) return null

        val custom = sizeOptions.customSize.trim()
        if (custom.isNotEmpty()) {
            return if (custom.equals("auto", ignoreCase = true)) null else custom
        }

        val modelId = model.modelId
        val isGptImage2 = modelId.contains("gpt-image-2", ignoreCase = true)
        val isDalle3 = modelId.contains("dall-e-3", ignoreCase = true)
        return when {
            isGptImage2 -> resolveGptImage2Size(sizeOptions.aspectRatio, sizeOptions.resolutionTier)
            isDalle3 -> when (sizeOptions.aspectRatio) {
                "1:1" -> "1024x1024"
                "16:9" -> "1792x1024"
                "9:16" -> "1024x1792"
                else -> "1024x1024"
            }
            else -> "1024x1024"
        }
    }

    internal suspend fun parseImageResponse(
        bodyStr: String,
        proxyClient: OkHttpClient = client,
    ): List<ImageGenerationItem> {
        val bodyJson = json.parseToJsonElement(bodyStr) as? JsonObject
            ?: error("Invalid image response")
        val defaultFormat = bodyJson["output_format"]?.jsonPrimitiveOrNull?.contentOrNull ?: "png"
        val data = bodyJson["data"] as? JsonArray ?: error("No data in response")

        return data.map { element ->
            val imageObj = element as? JsonObject ?: error("Invalid image item in response")
            val b64Json = imageObj["b64_json"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
            if (b64Json != null) {
                val outputFormat = imageObj["output_format"]?.jsonPrimitiveOrNull?.contentOrNull ?: defaultFormat
                val mediaType = imageObj["media_type"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
                ImageGenerationItem(
                    data = b64Json.substringAfter("base64,"),
                    mimeType = mediaType ?: outputFormat.toImageMimeType()
                )
            } else {
                val url = imageObj["url"]?.jsonPrimitiveOrNull?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: error("No b64_json or url in response")
                downloadImageAsBase64(url, proxyClient)
            }
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private suspend fun downloadImageAsBase64(
        url: String,
        proxyClient: OkHttpClient,
    ): ImageGenerationItem {
        val request = Request.Builder()
            .url(url)
            .get()
            .build()

        val response = proxyClient.newCall(request).await()
        if (!response.isSuccessful) {
            error("Failed to download generated image: ${response.code} ${response.body?.string()}")
        }

        val body = response.body ?: error("Empty response body when downloading image")
        val mimeType = body.contentType()?.toString() ?: "image/png"
        val base64 = Base64.encode(body.bytes())

        return ImageGenerationItem(
            data = base64,
            mimeType = mimeType
        )
    }

    private fun File.imageMediaType(): String = when (extension.lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "image/png"
    }

    private fun String.toImageMimeType(): String = when (lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "image/png"
    }
    override suspend fun createEmbedding(
        providerSetting: ProviderSetting.OpenAI,
        input: List<String>,
        model: Model,
        callTimeoutMillis: Long?,
    ): List<List<Float>> = withContext(Dispatchers.IO) {
        val key = keyRoulette.next(providerSetting)
        val requestBody = json.encodeToString(buildEmbeddingRequestBody(input = input, model = model))

        val request = Request.Builder()
            .url("${providerSetting.baseUrl}/embeddings")
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .post(requestBody.toRequestBody("application/json".toMediaType()))
            .build()

        val call = client.configureClientWithProxy(providerSetting.proxy).newCall(request)
        if (callTimeoutMillis != null && callTimeoutMillis > 0) {
            call.timeout().timeout(callTimeoutMillis, TimeUnit.MILLISECONDS)
        }
        val response = call.await()
        if (!response.isSuccessful) {
            error("Failed to create embedding: ${response.code} ${response.body?.string()}")
        }

        val bodyStr = response.body?.string() ?: ""
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
        val data = bodyJson["data"]?.jsonArray ?: error("No data in response")

        data.map { item ->
            item.jsonObject["embedding"]?.jsonArray?.map { it.jsonPrimitive.content.toFloat() }
                ?: error("No embedding in response")
        }
    }

    override fun buildEmbeddingRequestBodyForLog(
        providerSetting: ProviderSetting.OpenAI,
        input: List<String>,
        model: Model,
    ): String {
        return json.encodeToString(buildEmbeddingRequestBody(input = input, model = model))
    }

    override suspend fun evaluateDecision(
        providerSetting: ProviderSetting.OpenAI,
        params: DecisionParams,
    ): DecisionResult = withContext(Dispatchers.IO) {
        val key = keyRoulette.next(providerSetting)
        val endpoint = providerSetting.resolveDecisionEndpoint()
        val requestBodyJson = json.encodeToString(
            buildJsonObject {
                put("model", params.model.modelId)
                put("state", params.state)
                put("questions", params.questions)
            }
                .mergeCustomBody(params.customBody)
                .adaptDecisionRequestBody(endpoint.protocol)
        )
        params.onRequestBody?.invoke(requestBodyJson)

        val request = Request.Builder()
            .url(endpoint.url)
            .headers(params.customHeaders.toHeaders())
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Content-Type", "application/json")
            .configureReferHeaders(providerSetting.baseUrl)
            .post(requestBodyJson.toRequestBody("application/json".toMediaType()))
            .build()

        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            val body = response.body?.string().orEmpty()
            val detail = body.ifBlank { response.message }
            throw HttpStatusException(
                statusCode = response.code,
                message = "Failed to evaluate decision: ${response.code} $detail",
                cause = body.takeIf { it.isNotBlank() }?.let {
                    RawResponseException(
                        message = "Decision request failed",
                        rawResponse = it,
                    )
                },
            )
        }

        val bodyStr = response.body?.string().orEmpty()
        val bodyJson = runCatching { json.parseToJsonElement(bodyStr) as? JsonObject }
            .getOrNull()
            ?: throw RawResponseException(
                message = "Invalid decision response",
                rawResponse = bodyStr,
            )
        val answers = (bodyJson["answers"] as? JsonObject)
            ?: throw RawResponseException(
                message = "No answers in decision response",
                rawResponse = bodyStr,
            )
        val usage = bodyJson["usage"] as? JsonObject

        DecisionResult(
            model = bodyJson["model"]?.jsonPrimitiveOrNull?.contentOrNull.orEmpty(),
            answers = answers.normalizeDecisionAnswers(endpoint.protocol),
            inputTokens = usage?.get("input_tokens")?.jsonPrimitiveOrNull?.longOrNull
                ?: usage?.get("inputTokens")?.jsonPrimitiveOrNull?.longOrNull,
            outputTokens = usage?.get("output_tokens")?.jsonPrimitiveOrNull?.longOrNull
                ?: usage?.get("outputTokens")?.jsonPrimitiveOrNull?.longOrNull,
            rawResponse = bodyStr,
        )
    }

    // gpt-image-2 支持任意满足约束的分辨率: 两边都是 16 的倍数、长边 < 3840、长宽比 ≤ 3:1、
    // 总像素在 655,360 ~ 8,294,400 之间。这里用「宽高比 × 分辨率档」查表给出常用合法像素。
    // > 2560×1440 (2K) 官方标注为实验性, 4K 档可能结果不太稳定。
    private fun resolveGptImage2Size(
        aspectRatio: String,
        tier: ResolutionTier,
    ): String {
        // 表内值均满足 gpt-image-2 的硬性约束
        val table = mapOf(
            "1:1" to mapOf(
                ResolutionTier.T1K to "1024x1024",
                ResolutionTier.T2K to "2048x2048",
                ResolutionTier.T4K to "2880x2880",
            ),
            "16:9" to mapOf(
                ResolutionTier.T1K to "1536x864",
                ResolutionTier.T2K to "2048x1152",
                // 长边必须严格 < 3840, 3840 不合法, 向下取最近的 16 倍数
                ResolutionTier.T4K to "3824x2144",
            ),
            "9:16" to mapOf(
                ResolutionTier.T1K to "864x1536",
                ResolutionTier.T2K to "1152x2048",
                ResolutionTier.T4K to "2144x3824",
            ),
            "4:3" to mapOf(
                ResolutionTier.T1K to "1280x960",
                ResolutionTier.T2K to "2048x1536",
                // 4K 档受总像素 ≤ 8,294,400 约束, 取 16 倍数且不超限
                ResolutionTier.T4K to "3264x2448",
            ),
            "3:4" to mapOf(
                ResolutionTier.T1K to "960x1280",
                ResolutionTier.T2K to "1536x2048",
                ResolutionTier.T4K to "2448x3264",
            ),
            "3:2" to mapOf(
                ResolutionTier.T1K to "1536x1024",
                ResolutionTier.T2K to "2048x1360",
                ResolutionTier.T4K to "3520x2336",
            ),
            "2:3" to mapOf(
                ResolutionTier.T1K to "1024x1536",
                ResolutionTier.T2K to "1360x2048",
                ResolutionTier.T4K to "2336x3520",
            ),
            "21:9" to mapOf(
                ResolutionTier.T1K to "2016x864",
                ResolutionTier.T2K to "2688x1152",
                // 长边必须严格 < 3840, 3840 不合法, 向下取最近的 16 倍数
                ResolutionTier.T4K to "3824x1648",
            ),
        )
        return table[aspectRatio]?.get(tier) ?: "1024x1024"
    }

    private fun buildEmbeddingRequestBody(input: List<String>, model: Model) = buildJsonObject {
        put("model", model.modelId)
        put(
            "input",
            kotlinx.serialization.json.JsonArray(input.map { kotlinx.serialization.json.JsonPrimitive(it) })
        )
    }

    companion object {
        private val SUPPORTED_EDIT_IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp")
    }
}
