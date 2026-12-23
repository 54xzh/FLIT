package me.rerere.rikkahub.data.sync

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.datastore.WebDavConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class WebdavSyncRestorePathSafetyTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `displayName validator rejects traversal and separators while preserving valid zip names`() {
        assertTrue(isSafeWebDavBackupDisplayName("FLIT_backup_20260101_120000_000.zip"))
        assertTrue(isSafeWebDavBackupDisplayName("LastChat_backup_20250101_120000.zip"))
        assertTrue(isSafeWebDavBackupDisplayName("backup.zip"))

        assertFalse(isSafeWebDavBackupDisplayName("../canary_webdav_escape.zip"))
        assertFalse(isSafeWebDavBackupDisplayName("..\\canary_webdav_escape.zip"))
        assertFalse(isSafeWebDavBackupDisplayName("nested/backup.zip"))
        assertFalse(isSafeWebDavBackupDisplayName("nested\\backup.zip"))
        assertFalse(isSafeWebDavBackupDisplayName("/etc/passwd.zip"))
        assertFalse(isSafeWebDavBackupDisplayName("a..b.zip"))
        assertFalse(isSafeWebDavBackupDisplayName(".zip"))
        assertFalse(isSafeWebDavBackupDisplayName("   .zip"))
        assertFalse(isSafeWebDavBackupDisplayName("backup.zip\u0000.zip"))
        assertFalse(isSafeWebDavBackupDisplayName("not_a_zip.txt"))
        assertFalse(isSafeWebDavBackupDisplayName(""))
    }

    @Test
    fun `listBackupFiles rejects traversal displayNames from PROPFIND response`() = runBlocking {
        val appDataDir = temporaryFolder.newFolder("app_data_list")
        val cacheDir = File(appDataDir, "cache").apply { mkdirs() }
        val sync = createWebdavSync(cacheDir = cacheDir, filesDir = File(appDataDir, "files"))

        MockWebDavServer().use { server ->
            val config = WebDavConfig(
                url = server.baseUrl,
                username = "",
                password = "",
                path = "dav",
            )

            val items = sync.listBackupFiles(config)

            assertEquals(1, items.size)
            assertEquals("FLIT_backup_20260101_120000_000.zip", items.single().displayName)
            assertTrue(items.single().href.endsWith("/dav/valid.zip"))
        }
    }

    @Test
    fun `restoreFromWebDav does not create or delete files outside cacheDir and cleans up temp file on aborted download`() =
        runBlocking {
            val appDataDir = temporaryFolder.newFolder("app_data_restore")
            val cacheDir = File(appDataDir, "cache").apply { mkdirs() }
            val filesDir = File(appDataDir, "files").apply { mkdirs() }
            val sync = createWebdavSync(cacheDir = cacheDir, filesDir = filesDir)

            val outsideCanary = File(appDataDir, "canary_webdav_escape.zip")
            assertFalse(outsideCanary.exists())

            MockWebDavServer().use { server ->
                val config = WebDavConfig(
                    url = server.baseUrl,
                    username = "",
                    password = "",
                    path = "dav",
                )
                val maliciousItem = WebDavBackupItem(
                    href = "${server.baseUrl}/dav/backup.zip",
                    displayName = "../canary_webdav_escape.zip",
                    size = 4096L,
                    lastModified = Instant.EPOCH,
                )

                // 1. No pre-existing canary file: must fail download, not create file outside cacheDir, and leave no temp file.
                try {
                    sync.restoreFromWebDav(config, maliciousItem)
                    fail("Expected restoreFromWebDav to fail on truncated download")
                } catch (_: Throwable) {
                    // Expected
                }

                assertFalse(
                    "restoreFromWebDav must never write files outside cacheDir",
                    outsideCanary.exists(),
                )
                assertEquals(
                    "No temporary restore file should remain in cacheDir after failed download",
                    emptyList<String>(),
                    cacheDir.list().orEmpty().toList(),
                )

                // 2. Pre-existing canary file outside cacheDir: must not be deleted or overwritten.
                outsideCanary.writeText("PRESERVED_OUTSIDE_CONTENT")
                try {
                    sync.restoreFromWebDav(config, maliciousItem)
                    fail("Expected restoreFromWebDav to fail on truncated download")
                } catch (_: Throwable) {
                    // Expected
                }

                assertTrue(
                    "Pre-existing file outside cacheDir must not be deleted",
                    outsideCanary.exists(),
                )
                assertEquals(
                    "Pre-existing file outside cacheDir must not be overwritten",
                    "PRESERVED_OUTSIDE_CONTENT",
                    outsideCanary.readText(),
                )
                assertEquals(
                    "No temporary restore file should remain in cacheDir after second failed download",
                    emptyList<String>(),
                    cacheDir.list().orEmpty().toList(),
                )
            }
        }

    @Test
    fun `restoreFromWebDav creates missing cacheDir and cleans up temp file on error`() = runBlocking {
        val appDataDir = temporaryFolder.newFolder("app_data_missing_cache")
        val cacheDir = File(appDataDir, "cache")
        val filesDir = File(appDataDir, "files")
        assertFalse(cacheDir.exists())
        val sync = createWebdavSync(cacheDir = cacheDir, filesDir = filesDir)

        MockWebDavServer().use { server ->
            val config = WebDavConfig(
                url = server.baseUrl,
                username = "",
                password = "",
                path = "dav",
            )
            val item = WebDavBackupItem(
                href = "${server.baseUrl}/dav/backup.zip",
                displayName = "FLIT_backup_20260101_120000_000.zip",
                size = 4096L,
                lastModified = Instant.EPOCH,
            )

            try {
                sync.restoreFromWebDav(config, item)
                fail("Expected restoreFromWebDav to fail on truncated download")
            } catch (_: Throwable) {
                // Expected
            }

            assertTrue("cacheDir should be created if missing", cacheDir.isDirectory)
            assertEquals(
                "No temporary restore file should remain in cacheDir",
                emptyList<String>(),
                cacheDir.list().orEmpty().toList(),
            )
        }
    }

    private fun createWebdavSync(cacheDir: File, filesDir: File): WebdavSync {
        val fakeContext: Context = object : ContextWrapper(null) {
            override fun getCacheDir(): File = cacheDir
            override fun getFilesDir(): File = filesDir
        }
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val instance = allocateInstance.invoke(unsafe, WebdavSync::class.java) as WebdavSync
        val contextField = WebdavSync::class.java.getDeclaredField("context").apply { isAccessible = true }
        contextField.set(instance, fakeContext)
        return instance
    }

    private class MockWebDavServer : AutoCloseable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val running = AtomicBoolean(true)
        private val executor = Executors.newCachedThreadPool()

        val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}"

        init {
            executor.execute {
                while (running.get()) {
                    val socket = try {
                        serverSocket.accept()
                    } catch (_: SocketException) {
                        break
                    }
                    executor.execute {
                        socket.use { client ->
                            handleClient(client)
                        }
                    }
                }
            }
        }

        private fun handleClient(client: java.net.Socket) {
            val input = BufferedInputStream(client.getInputStream())
            val output = client.getOutputStream()

            val headerBytes = ByteArrayOutputStream()
            var prev3 = -1
            var prev2 = -1
            var prev1 = -1
            while (true) {
                val b = input.read()
                if (b == -1) return
                headerBytes.write(b)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                    break
                }
                prev3 = prev2
                prev2 = prev1
                prev1 = b
            }

            val headerText = headerBytes.toString(StandardCharsets.US_ASCII)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty()
            val contentLength = lines
                .drop(1)
                .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.toIntOrNull()
                ?: 0

            var remaining = contentLength
            val discardBuf = ByteArray(1024)
            while (remaining > 0) {
                val read = input.read(discardBuf, 0, minOf(remaining, discardBuf.size))
                if (read == -1) break
                remaining -= read
            }

            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty()

            when {
                method.equals("PROPFIND", ignoreCase = true) && path.startsWith("/dav") -> {
                    val xml = """
                        <?xml version="1.0" encoding="utf-8"?>
                        <D:multistatus xmlns:D="DAV:">
                          <D:response>
                            <D:href>/dav/</D:href>
                            <D:propstat>
                              <D:prop>
                                <D:resourcetype><D:collection/></D:resourcetype>
                                <D:displayname>dav</D:displayname>
                              </D:prop>
                              <D:status>HTTP/1.1 200 OK</D:status>
                            </D:propstat>
                          </D:response>
                          <D:response>
                            <D:href>/dav/escape.zip</D:href>
                            <D:propstat>
                              <D:prop>
                                <D:displayname>../canary_webdav_escape.zip</D:displayname>
                                <D:getcontentlength>4096</D:getcontentlength>
                              </D:prop>
                              <D:status>HTTP/1.1 200 OK</D:status>
                            </D:propstat>
                          </D:response>
                          <D:response>
                            <D:href>/dav/nested.zip</D:href>
                            <D:propstat>
                              <D:prop>
                                <D:displayname>nested/backup.zip</D:displayname>
                                <D:getcontentlength>1024</D:getcontentlength>
                              </D:prop>
                              <D:status>HTTP/1.1 200 OK</D:status>
                            </D:propstat>
                          </D:response>
                          <D:response>
                            <D:href>/dav/backslash.zip</D:href>
                            <D:propstat>
                              <D:prop>
                                <D:displayname>nested\backup.zip</D:displayname>
                                <D:getcontentlength>1024</D:getcontentlength>
                              </D:prop>
                              <D:status>HTTP/1.1 200 OK</D:status>
                            </D:propstat>
                          </D:response>
                          <D:response>
                            <D:href>/dav/valid.zip</D:href>
                            <D:propstat>
                              <D:prop>
                                <D:displayname>FLIT_backup_20260101_120000_000.zip</D:displayname>
                                <D:getcontentlength>2048</D:getcontentlength>
                              </D:prop>
                              <D:status>HTTP/1.1 200 OK</D:status>
                            </D:propstat>
                          </D:response>
                        </D:multistatus>
                    """.trimIndent().toByteArray(StandardCharsets.UTF_8)

                    val responseHeaders = (
                        "HTTP/1.1 207 Multi-Status\r\n" +
                            "Content-Type: application/xml; charset=utf-8\r\n" +
                            "Content-Length: ${xml.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    output.write(responseHeaders)
                    output.write(xml)
                    output.flush()
                }

                method.equals("GET", ignoreCase = true) && path == "/dav/backup.zip" -> {
                    val responseHeaders = (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/zip\r\n" +
                            "Content-Length: 4096\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    output.write(responseHeaders)
                    output.write("WEBDAV_PATH_TRAVERSAL_CANARY".toByteArray(StandardCharsets.UTF_8))
                    output.flush()
                }

                else -> {
                    val responseHeaders = (
                        "HTTP/1.1 404 Not Found\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    output.write(responseHeaders)
                    output.flush()
                }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            executor.shutdownNow()
        }
    }
}
