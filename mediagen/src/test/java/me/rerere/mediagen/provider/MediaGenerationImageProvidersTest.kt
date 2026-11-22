package me.rerere.mediagen.provider

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.mediagen.model.MediaGenerationInput
import me.rerere.mediagen.model.MediaGenerationModel
import me.rerere.mediagen.model.MediaGenerationRequest
import me.rerere.mediagen.model.MediaGenerationStatus
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.providers.aliyun.AliyunImageGeneration
import me.rerere.mediagen.provider.providers.aliyun.resolvedBaseUrl
import me.rerere.mediagen.provider.providers.openai.OpenAIMediaGenerationProvider
import me.rerere.mediagen.provider.providers.openrouter.OpenRouterImageGeneration
import me.rerere.mediagen.provider.providers.volcengine.VolcengineImageGeneration
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@OptIn(ExperimentalEncodingApi::class)
class MediaGenerationImageProvidersTest {
    private val client = OkHttpClient()

    @Test
    fun providerSettingSerializationRoundTrip() {
        val json = Json { ignoreUnknownKeys = true }
        val providers: List<MediaGenerationProviderSetting> = listOf(
            MediaGenerationProviderSetting.OpenAI(apiKey = "sk-test"),
            MediaGenerationProviderSetting.Aliyun(apiKey = "ak-test", workspaceId = "ws-1"),
            MediaGenerationProviderSetting.Volcengine(apiKey = "vk-test"),
            MediaGenerationProviderSetting.OpenRouter(apiKey = "or-test"),
        )
        val encoded = json.encodeToString(providers)
        val decoded = json.decodeFromString<List<MediaGenerationProviderSetting>>(encoded)
        assertEquals(providers, decoded)
    }

    @Test
    fun openAiGenerationBodySkipsAutoAndGrokSize() {
        val provider = OpenAIMediaGenerationProvider(client)
        val openAiSetting = MediaGenerationProviderSetting.OpenAI(apiKey = "k")
        val grokSetting = MediaGenerationProviderSetting.OpenAI(apiKey = "k", baseUrl = "https://api.x.ai/v1")
        val model = MediaGenerationModel(modelId = "gpt-image-2.5-sunburst", kind = MediaKind.IMAGE)

        val autoBody = provider.buildGenerationBody(
            openAiSetting,
            model,
            MediaGenerationRequest(prompt = "cat", resolution = "auto", count = 2),
        )
        assertNull(autoBody["size"])
        assertEquals("2", autoBody["n"]?.jsonPrimitive?.content)

        val sizedBody = provider.buildGenerationBody(
            openAiSetting,
            model,
            MediaGenerationRequest(prompt = "cat", resolution = "1536x1024"),
        )
        assertEquals("1536x1024", sizedBody["size"]?.jsonPrimitive?.content)

        val grokBody = provider.buildGenerationBody(
            grokSetting,
            model,
            MediaGenerationRequest(prompt = "cat", resolution = "1536x1024"),
        )
        assertNull(grokBody["size"])
    }

    @Test
    fun openAiEmptyBase64FallsBackToUrl() {
        val provider = OpenAIMediaGenerationProvider(client)
        val root = buildJsonObject {
            put("data", buildJsonArray {
                add(buildJsonObject {
                    put("b64_json", "")
                    put("url", "https://example.com/img.png")
                })
            })
        }
        val task = provider.parseTask(root, "gpt-image-2.5-sunburst")
        assertEquals(MediaGenerationStatus.SUCCEEDED, task.status)
        assertEquals(1, task.outputs.size)
        assertNull(task.outputs[0].data)
        assertEquals("https://example.com/img.png", task.outputs[0].url)
    }

    @Test
    fun aliyunConvertsPixelSizeAndResolvesWorkspace() {
        val aliyun = AliyunImageGeneration(client)
        val setting = MediaGenerationProviderSetting.Aliyun(apiKey = "k", workspaceId = "ws123")
        assertEquals("https://ws123.cn-beijing.maas.aliyuncs.com/api/v1", setting.resolvedBaseUrl())

        val body = aliyun.buildBody(
            MediaGenerationModel(modelId = "qwen-image-3.0", kind = MediaKind.IMAGE),
            MediaGenerationRequest(
                prompt = "mountain",
                resolution = "1536x1024",
                count = 2,
                watermark = false,
                seed = 42L,
                promptEnhancement = true,
            ),
        )
        val params = body["parameters"]!!.jsonObject
        assertEquals("1536*1024", params["size"]?.jsonPrimitive?.content)
        assertEquals("2", params["n"]?.jsonPrimitive?.content)
        assertEquals("false", params["watermark"]?.jsonPrimitive?.content)
        assertEquals("42", params["seed"]?.jsonPrimitive?.content)
        assertEquals("true", params["prompt_extend"]?.jsonPrimitive?.content)
    }

    @Test
    fun volcengineSerializesSingleAndMultipleImages() {
        val volc = VolcengineImageGeneration(client)
        val model = MediaGenerationModel(modelId = "doubao-seedream-5-0-pro-260628", kind = MediaKind.IMAGE)

        val single = volc.buildBody(
            model,
            MediaGenerationRequest(
                prompt = "edit",
                inputs = listOf(MediaGenerationInput.Image("https://example.com/a.png")),
                resolution = "2K",
                watermark = false,
            ),
        )
        assertEquals("https://example.com/a.png", single["image"]?.jsonPrimitive?.contentOrNull)
        assertEquals("2K", single["size"]?.jsonPrimitive?.content)

        val multi = volc.buildBody(
            model,
            MediaGenerationRequest(
                prompt = "merge",
                inputs = listOf(
                    MediaGenerationInput.Image("https://example.com/a.png"),
                    MediaGenerationInput.Image("https://example.com/b.png"),
                ),
            ),
        )
        val arr = multi["image"] as JsonArray
        assertEquals(2, arr.size)
    }

    @Test
    fun openRouterRoutesTierVsPixelResolutionAndParsesBase64() {
        val or = OpenRouterImageGeneration(client)
        val model = MediaGenerationModel(modelId = "openai/gpt-image-2.5-sunburst", kind = MediaKind.IMAGE)

        val tierBody = or.buildBody(
            model,
            MediaGenerationRequest(prompt = "sunset", resolution = "2K", aspectRatio = "16:9", seed = 7L),
        )
        assertEquals("2K", tierBody["resolution"]?.jsonPrimitive?.content)
        assertNull(tierBody["size"])
        assertEquals("16:9", tierBody["aspect_ratio"]?.jsonPrimitive?.content)

        val pixelBody = or.buildBody(
            model,
            MediaGenerationRequest(prompt = "sunset", resolution = "1024x1024"),
        )
        assertEquals("1024x1024", pixelBody["size"]?.jsonPrimitive?.content)
        assertNull(pixelBody["resolution"])

        val bytes = byteArrayOf(1, 2, 3, 4)
        val task = or.parseTask(
            buildJsonObject {
                put("data", buildJsonArray {
                    add(buildJsonObject {
                        put("b64_json", Base64.encode(bytes))
                        put("media_type", "image/webp")
                    })
                })
            },
            model.modelId,
        )
        assertEquals(MediaGenerationStatus.SUCCEEDED, task.status)
        assertEquals("image/webp", task.outputs[0].mimeType)
        assertArrayEquals(bytes, task.outputs[0].data)
    }

    @Test
    fun allConfiguredProvidersSupportImageOnlyInStage1() {
        val settings = listOf(
            MediaGenerationProviderSetting.OpenAI(),
            MediaGenerationProviderSetting.Aliyun(),
            MediaGenerationProviderSetting.Volcengine(),
            MediaGenerationProviderSetting.OpenRouter(),
        )
        settings.forEach { setting ->
            assertEquals(setOf(MediaKind.IMAGE), setting.supportedKinds)
            assertTrue(setting.capabilities(MediaKind.IMAGE) != null)
            assertNull(setting.capabilities(MediaKind.VIDEO))
        }
    }
}
