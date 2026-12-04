package me.rerere.ai.provider.providers.openai

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.provider.ImageEditParams
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.OpenAIProvider
import me.rerere.ai.ui.ImageQuality
import me.rerere.ai.ui.ImageSizeOptions
import me.rerere.ai.ui.ResolutionTier
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
class OpenAIProviderImageGenTest {

    private fun testModel(id: String) = Model(
        modelId = id,
        displayName = id,
        type = ModelType.IMAGE,
    )

    private fun capturingClient(onRequest: (Request, String) -> Unit): OkHttpClient {
        val sampleResponse = buildJsonObject {
            put("data", buildJsonArray {
                add(buildJsonObject {
                    put("b64_json", Base64.encode(byteArrayOf(1, 2, 3, 4)))
                })
            })
        }.toString()
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val bodyText = req.body?.let { body ->
                    val buffer = Buffer()
                    body.writeTo(buffer)
                    buffer.readUtf8()
                }.orEmpty()
                onRequest(req, bodyText)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sampleResponse.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
    }

    @Test
    fun grokOmitsSizeWhileCustomSizeOverridesDefault() {
        val provider = OpenAIProvider(OkHttpClient())
        val openAi = ProviderSetting.OpenAI(apiKey = "k", baseUrl = "https://api.openai.com/v1")
        val grok = ProviderSetting.OpenAI(apiKey = "k", baseUrl = "https://api.x.ai/v1")

        val grokBody = provider.buildImageGenerationBody(
            grok,
            ImageGenerationParams(
                model = testModel("grok-2-image"),
                prompt = "cat",
                sizeOptions = ImageSizeOptions(customSize = "1536x1024"),
            ),
        )
        assertNull(grokBody["size"])

        val autoBody = provider.buildImageGenerationBody(
            openAi,
            ImageGenerationParams(
                model = testModel("gpt-image-2"),
                prompt = "cat",
                sizeOptions = ImageSizeOptions(customSize = "auto", quality = ImageQuality.HIGH),
            ),
        )
        assertNull(autoBody["size"])
        assertEquals("high", autoBody["quality"]?.jsonPrimitive?.content)

        val customBody = provider.buildImageGenerationBody(
            openAi,
            ImageGenerationParams(
                model = testModel("gpt-image-2"),
                prompt = "cat",
                numOfImages = 3,
                sizeOptions = ImageSizeOptions(customSize = "1536x1024"),
            ),
        )
        assertEquals("1536x1024", customBody["size"]?.jsonPrimitive?.content)
        assertEquals("3", customBody["n"]?.jsonPrimitive?.content)

        val mappedBody = provider.buildImageGenerationBody(
            openAi,
            ImageGenerationParams(
                model = testModel("gpt-image-2"),
                prompt = "cat",
                sizeOptions = ImageSizeOptions(aspectRatio = "16:9", resolutionTier = ResolutionTier.T2K),
            ),
        )
        assertEquals("2048x1152", mappedBody["size"]?.jsonPrimitive?.content)
    }

    @Test
    fun parseImageResponseDownloadsUrlWhenBase64BlankOrMissing() = runBlocking {
        val pngBytes = byteArrayOf(10, 20, 30, 40)
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(pngBytes.toResponseBody("image/webp".toMediaType()))
                    .build()
            })
            .build()

        val provider = OpenAIProvider(fakeClient)
        val body = buildJsonObject {
            put("data", buildJsonArray {
                add(buildJsonObject {
                    put("b64_json", "")
                    put("url", "https://example.com/result.webp")
                })
            })
        }.toString()

        val items = provider.parseImageResponse(body, fakeClient)
        assertEquals(1, items.size)
        assertEquals(Base64.encode(pngBytes), items[0].data)
        assertTrue(items[0].mimeType.startsWith("image/webp"))
    }

    @Test
    fun openRouterGenerateAndEditUseDedicatedImagesEndpoint() = runBlocking {
        val capturedUrls = mutableListOf<String>()
        val capturedBodies = mutableListOf<String>()
        val provider = OpenAIProvider(capturingClient { req, bodyText ->
            capturedUrls.add(req.url.toString())
            capturedBodies.add(bodyText)
        })
        val openRouter = ProviderSetting.OpenAI(apiKey = "k", baseUrl = "https://openrouter.ai/api/v1")

        provider.generateImage(
            openRouter,
            ImageGenerationParams(
                model = testModel("openai/gpt-image-2"),
                prompt = "a sunset",
                sizeOptions = ImageSizeOptions(customSize = "1024x1024"),
            ),
        )

        val tmp = File.createTempFile("edit_ref_", ".png")
        try {
            tmp.writeBytes(byteArrayOf(1, 2, 3))
            provider.editImage(
                openRouter,
                ImageEditParams(
                    model = testModel("openai/gpt-image-2"),
                    prompt = "make it sunny",
                    images = listOf(tmp.absolutePath),
                    numOfImages = 2,
                    sizeOptions = ImageSizeOptions(customSize = "1024x1024"),
                ),
            )
        } finally {
            tmp.delete()
        }

        assertEquals(
            listOf("https://openrouter.ai/api/v1/images", "https://openrouter.ai/api/v1/images"),
            capturedUrls,
        )
        val editJson = Json.parseToJsonElement(capturedBodies[1]).jsonObject
        assertEquals("2", editJson["n"]?.jsonPrimitive?.content)
        assertEquals("1024x1024", editJson["size"]?.jsonPrimitive?.content)
        val refs = editJson["input_references"] as JsonArray
        assertEquals(1, refs.size)
        val url = refs[0].jsonObject["image_url"]?.jsonObject?.get("url")?.jsonPrimitive?.content.orEmpty()
        assertTrue(url.startsWith("data:image/png;base64,"))
    }

    @Test
    fun xaiEditSendsJsonImageAndImagesPayloadToImagesEdits() = runBlocking {
        val captured = mutableListOf<Triple<String, String?, String>>()
        val provider = OpenAIProvider(capturingClient { req, bodyText ->
            captured.add(Triple(req.url.toString(), req.body?.contentType()?.toString(), bodyText))
        })
        val xai = ProviderSetting.OpenAI(apiKey = "k", baseUrl = "https://api.x.ai/v1")

        val tmp1 = File.createTempFile("xai_ref1_", ".png")
        val tmp2 = File.createTempFile("xai_ref2_", ".png")
        try {
            tmp1.writeBytes(byteArrayOf(1, 2, 3))
            tmp2.writeBytes(byteArrayOf(4, 5, 6))

            provider.editImage(
                xai,
                ImageEditParams(
                    model = testModel("grok-imagine-image"),
                    prompt = "pencil sketch",
                    images = listOf(tmp1.absolutePath),
                    sizeOptions = ImageSizeOptions(customSize = "1536x1024"),
                ),
            )

            provider.editImage(
                xai,
                ImageEditParams(
                    model = testModel("grok-imagine-image-2.0"),
                    prompt = "combine both",
                    images = listOf(tmp1.absolutePath, tmp2.absolutePath),
                    numOfImages = 2,
                ),
            )
        } finally {
            tmp1.delete()
            tmp2.delete()
        }

        assertEquals(2, captured.size)
        captured.forEach { (url, contentType, _) ->
            assertEquals("https://api.x.ai/v1/images/edits", url)
            assertTrue(contentType?.startsWith("application/json") == true)
        }

        val singleJson = Json.parseToJsonElement(captured[0].third).jsonObject
        assertNull(singleJson["size"])
        assertNull(singleJson["images"])
        val singleImage = singleJson["image"]?.jsonObject
        assertEquals("image_url", singleImage?.get("type")?.jsonPrimitive?.content)
        assertTrue(singleImage?.get("url")?.jsonPrimitive?.content?.startsWith("data:image/png;base64,") == true)

        val multiJson = Json.parseToJsonElement(captured[1].third).jsonObject
        assertNull(multiJson["size"])
        assertNull(multiJson["image"])
        val multiImages = multiJson["images"] as JsonArray
        assertEquals(2, multiImages.size)
        assertEquals("image_url", multiImages[0].jsonObject["type"]?.jsonPrimitive?.content)
        assertTrue(multiImages[1].jsonObject["url"]?.jsonPrimitive?.content?.startsWith("data:image/png;base64,") == true)
    }

    @Test
    fun openAiGenerateAndEditUseStandardEndpointsAndMultipart() = runBlocking {
        val captured = mutableListOf<Pair<String, String?>>()
        val provider = OpenAIProvider(capturingClient { req, _ ->
            captured.add(req.url.toString() to req.body?.contentType()?.toString())
        })
        val openAi = ProviderSetting.OpenAI(apiKey = "k", baseUrl = "https://api.openai.com/v1")

        provider.generateImage(
            openAi,
            ImageGenerationParams(
                model = testModel("gpt-image-2"),
                prompt = "a cat",
            ),
        )

        val tmp = File.createTempFile("openai_ref_", ".png")
        try {
            tmp.writeBytes(byteArrayOf(7, 8, 9))
            provider.editImage(
                openAi,
                ImageEditParams(
                    model = testModel("gpt-image-2"),
                    prompt = "add a hat",
                    images = listOf(tmp.absolutePath),
                ),
            )
        } finally {
            tmp.delete()
        }

        assertEquals("https://api.openai.com/v1/images/generations", captured[0].first)
        assertTrue(captured[0].second?.startsWith("application/json") == true)
        assertEquals("https://api.openai.com/v1/images/edits", captured[1].first)
        assertTrue(captured[1].second?.startsWith("multipart/form-data") == true)
    }
}
