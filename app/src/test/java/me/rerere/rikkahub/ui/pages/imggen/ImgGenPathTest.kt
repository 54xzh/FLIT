package me.rerere.rikkahub.ui.pages.imggen

import me.rerere.rikkahub.data.db.entity.GenMediaEntity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ImgGenPathTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `toSafeImageFileNamePart replaces path separators and illegal characters`() {
        assertEquals(
            "openai_gpt-image-1",
            "openai/gpt-image-1".toSafeImageFileNamePart(),
        )
        assertEquals(
            "a_b_c_d_e_f_g_h_i",
            """a\b/c:d*e?f"g<h>i""".toSafeImageFileNamePart(),
        )
    }

    @Test
    fun `resolveGenMediaFilePath returns flat path when file exists or modelId has no slash`() {
        val imagesDir = tempFolder.newFolder("images")
        val entity = GenMediaEntity(
            id = 1,
            path = "images/1000_openai_gpt-image-1_0.png",
            modelId = "openai/gpt-image-1",
            prompt = "test",
            createAt = 1000L,
        )
        val flatFile = File(imagesDir, "1000_openai_gpt-image-1_0.png").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }

        assertEquals(flatFile.absolutePath, resolveGenMediaFilePath(imagesDir, entity))

        val plainEntity = GenMediaEntity(
            id = 2,
            path = "images/2000_dall-e-3_0.png",
            modelId = "dall-e-3",
            prompt = "test",
            createAt = 2000L,
        )
        assertEquals(
            File(imagesDir, "2000_dall-e-3_0.png").absolutePath,
            resolveGenMediaFilePath(imagesDir, plainEntity),
        )
    }

    @Test
    fun `resolveGenMediaFilePath falls back to legacy nested subdirectory for slash modelId`() {
        val imagesDir = tempFolder.newFolder("images")
        val entity = GenMediaEntity(
            id = 3,
            path = "images/gpt-image-1_0.png",
            modelId = "openai/gpt-image-1",
            prompt = "legacy",
            createAt = 3000L,
        )
        val expectedLegacyPath = File(imagesDir, "3000_openai/gpt-image-1_0.png").absolutePath

        assertEquals(expectedLegacyPath, resolveGenMediaFilePath(imagesDir, entity))
    }
}
