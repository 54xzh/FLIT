package me.rerere.rikkahub.data.model

import me.rerere.mediagen.model.ImageRole
import me.rerere.mediagen.model.MediaKind
import me.rerere.mediagen.provider.MediaGenerationProviderSetting
import me.rerere.mediagen.provider.capabilities
import me.rerere.rikkahub.data.sync.DatabaseSanitizer
import me.rerere.rikkahub.service.PendingDownloadOutput
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class MediaCreationTest {
    @Test
    fun supportedByFiltersUnsupportedParamsForOpenAi() {
        val caps = MediaGenerationProviderSetting.OpenAI().capabilities(MediaKind.IMAGE)!!
        val params = MediaCreationParams(
            count = 2,
            resolution = "1024x1024",
            aspectRatio = "16:9",
            watermark = false,
            seed = 99L,
            promptEnhancement = true,
        )
        val filtered = params.supportedBy(caps)
        assertEquals(2, filtered.count)
        assertEquals("1024x1024", filtered.resolution)
        assertNull(filtered.aspectRatio)
        assertNull(filtered.watermark)
        assertNull(filtered.seed)
        assertNull(filtered.promptEnhancement)
    }

    @Test
    fun canSubmitRequiresNonBlankPrompt() {
        val caps = MediaGenerationProviderSetting.OpenAI().capabilities(MediaKind.IMAGE)!!
        assertFalse(MediaCreationDraft(prompt = "   ").canSubmit(caps))
        assertTrue(MediaCreationDraft(prompt = "a cat").canSubmit(caps))
    }

    @Test
    fun deriveTitleTakesFirstNonBlankLineCappedAt24() {
        assertEquals(
            "Hello world",
            deriveMediaCreationTitle("\n   \n  Hello world  \nsecond line"),
        )
        assertEquals(
            "123456789012345678901234",
            deriveMediaCreationTitle("123456789012345678901234567890"),
        )
    }

    @Test
    fun buildRequestMapsLocalPathsAndSupportedParams() {
        val caps = MediaGenerationProviderSetting.OpenRouter().capabilities(MediaKind.IMAGE)!!
        val assets = listOf(MediaCreationAsset("media_creation/s/r/in_0.png", MediaCreationAssetType.IMAGE, ImageRole.REFERENCE))
        val request = buildMediaGenerationRequest(
            prompt = "sunset",
            params = MediaCreationParams(resolution = "2K", aspectRatio = "16:9", watermark = true),
            assets = assets,
            inputPaths = listOf("/tmp/in_0.png"),
            capabilities = caps,
        )
        assertEquals("sunset", request.prompt)
        assertEquals("2K", request.resolution)
        assertEquals("16:9", request.aspectRatio)
        assertNull(request.watermark)
        assertEquals(1, request.inputs.size)
    }

    @Test
    fun backupRestorableTablesIncludeMediaCreationInParentToChildOrder() {
        val tables = DatabaseSanitizer.restorableTables
        val sessionIdx = tables.indexOf("media_creation_session")
        val nodeIdx = tables.indexOf("media_creation_node")
        val recordIdx = tables.indexOf("media_creation_record")
        assertTrue("media_creation_session missing", sessionIdx >= 0)
        assertTrue("media_creation_node missing", nodeIdx > sessionIdx)
        assertTrue("media_creation_record missing", recordIdx > nodeIdx)
    }

    @Test
    fun pendingDownloadOutputSerializationRoundTrip() {
        val pending = listOf(
            PendingDownloadOutput(
                fileName = "out_0.png",
                url = "https://example.com/signed.png",
                mimeType = "image/png",
            )
        )
        val encoded = JsonInstant.encodeToString(pending)
        val decoded = JsonInstant.decodeFromString<List<PendingDownloadOutput>>(encoded)
        assertEquals(pending, decoded)
    }

    @Test
    fun safeUuidParsingRejectsMalformedExternalSessionId() {
        assertNull(runCatching { Uuid.parse("not-a-valid-uuid") }.getOrNull())
        assertNull(runCatching { Uuid.parse("") }.getOrNull())
        val valid = Uuid.random()
        assertEquals(valid, runCatching { Uuid.parse(valid.toString()) }.getOrNull())
    }
}
