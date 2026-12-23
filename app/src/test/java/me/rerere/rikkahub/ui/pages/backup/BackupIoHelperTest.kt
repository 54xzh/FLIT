package me.rerere.rikkahub.ui.pages.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupIoHelperTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private class DeleteTrackingFile(
        parent: File,
        child: String,
        private val deleteThreadRef: AtomicReference<String?>,
    ) : File(parent, child) {
        override fun delete(): Boolean {
            deleteThreadRef.set(Thread.currentThread().name)
            return super.delete()
        }
    }

    private fun assertThreadPrefix(expectedPrefix: String, actualThreadName: String?) {
        assertTrue(
            "Expected thread starting with '$expectedPrefix' but was '$actualThreadName'",
            actualThreadName?.startsWith(expectedPrefix) == true,
        )
    }

    @Test
    fun copyExportFileToOutputStream_runsOnIoDispatcher_preservesBytes_andDeletesTempFile() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-export-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val payload = ByteArray(256 * 1024) { index -> (index * 31).toByte() }
            val deleteThread = AtomicReference<String?>()
            val exportFile = DeleteTrackingFile(temporaryFolder.root, "export.zip", deleteThread).apply {
                writeBytes(payload)
            }
            val openThread = AtomicReference<String?>()
            val writeThread = AtomicReference<String?>()
            val output = object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    writeThread.compareAndSet(null, Thread.currentThread().name)
                    super.write(b, off, len)
                }
            }

            copyExportFileToOutputStream(
                exportFile = exportFile,
                openOutputStream = {
                    openThread.set(Thread.currentThread().name)
                    output
                },
                ioDispatcher = ioDispatcher,
            )

            assertThreadPrefix("backup-io-export-test", openThread.get())
            assertThreadPrefix("backup-io-export-test", writeThread.get())
            assertThreadPrefix("backup-io-export-test", deleteThread.get())
            assertArrayEquals(payload, output.toByteArray())
            assertFalse("Export temp file should be deleted after copy", exportFile.exists())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun copyExportFileToOutputStream_deletesTempFileOnIoDispatcher_whenWriteFails() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-export-fail-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val deleteThread = AtomicReference<String?>()
            val exportFile = DeleteTrackingFile(temporaryFolder.root, "export_fail.zip", deleteThread).apply {
                writeBytes(ByteArray(32 * 1024) { 7 })
            }
            val failingOutput = object : OutputStream() {
                override fun write(b: Int) {
                    throw IOException("Disk full")
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    throw IOException("Disk full")
                }
            }

            try {
                copyExportFileToOutputStream(
                    exportFile = exportFile,
                    openOutputStream = { failingOutput },
                    ioDispatcher = ioDispatcher,
                )
                fail("Expected IOException")
            } catch (e: IOException) {
                assertEquals("Disk full", e.message)
            }

            assertThreadPrefix("backup-io-export-fail-test", deleteThread.get())
            assertFalse("Export temp file must be cleaned up on failure", exportFile.exists())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun copyExportFileToOutputStream_deletesTempFileOnIoDispatcher_whenCancelled() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-export-cancel-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val deleteThread = AtomicReference<String?>()
            val exportFile = DeleteTrackingFile(temporaryFolder.root, "export_cancel.zip", deleteThread).apply {
                writeBytes(ByteArray(64 * 1024) { 3 })
            }
            val copyStarted = CountDownLatch(1)
            val allowContinue = CountDownLatch(1)
            val slowOutput = object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) {
                    copyStarted.countDown()
                    allowContinue.await(5, TimeUnit.SECONDS)
                }
            }

            val job = launch(Dispatchers.Default) {
                copyExportFileToOutputStream(
                    exportFile = exportFile,
                    openOutputStream = { slowOutput },
                    ioDispatcher = ioDispatcher,
                )
            }

            assertTrue("Copy should start on IO dispatcher", copyStarted.await(5, TimeUnit.SECONDS))
            job.cancel()
            allowContinue.countDown()
            job.join()

            assertThreadPrefix("backup-io-export-cancel-test", deleteThread.get())
            assertFalse("Export temp file must be cleaned up when cancelled", exportFile.exists())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun copyExportFileToOutputStream_handlesNullStreamAndDeletesTempFile() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-export-null-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val deleteThread = AtomicReference<String?>()
            val exportFile = DeleteTrackingFile(temporaryFolder.root, "export_null.zip", deleteThread).apply {
                writeBytes("zip-data".toByteArray())
            }

            copyExportFileToOutputStream(
                exportFile = exportFile,
                openOutputStream = { null },
                ioDispatcher = ioDispatcher,
            )

            assertThreadPrefix("backup-io-export-null-test", deleteThread.get())
            assertFalse("Export temp file should be deleted even when output stream is null", exportFile.exists())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun copyInputStreamToTempFile_runsOnIoDispatcher_andPreservesBytes() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-restore-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val payload = ByteArray(256 * 1024) { index -> (index * 17).toByte() }
            val createThread = AtomicReference<String?>()
            val openThread = AtomicReference<String?>()
            val readThread = AtomicReference<String?>()

            val resultFile = copyInputStreamToTempFile(
                openInputStream = {
                    openThread.set(Thread.currentThread().name)
                    object : ByteArrayInputStream(payload) {
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            readThread.compareAndSet(null, Thread.currentThread().name)
                            return super.read(b, off, len)
                        }
                    }
                },
                createTempFile = {
                    createThread.set(Thread.currentThread().name)
                    File(temporaryFolder.root, "temp_restore.zip")
                },
                ioDispatcher = ioDispatcher,
            )

            assertThreadPrefix("backup-io-restore-test", createThread.get())
            assertThreadPrefix("backup-io-restore-test", openThread.get())
            assertThreadPrefix("backup-io-restore-test", readThread.get())
            assertTrue("Restore temp file should remain for BackupVM", resultFile.exists())
            assertArrayEquals(payload, resultFile.readBytes())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun copyInputStreamToTempFile_deletesTempFileOnIoDispatcher_whenReadFails() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-restore-fail-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val deleteThread = AtomicReference<String?>()
            val tempFile = DeleteTrackingFile(temporaryFolder.root, "temp_restore_fail.zip", deleteThread)
            val failingInput = object : InputStream() {
                private var chunks = 0
                override fun read(): Int = throw IOException("Stream truncated")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (chunks++ == 0) {
                        val size = minOf(len, 1024)
                        b.fill(1, off, off + size)
                        return size
                    }
                    throw IOException("Stream truncated")
                }
            }

            var restoreOwnsTempFile = false
            try {
                copyInputStreamToTempFile(
                    openInputStream = { failingInput },
                    createTempFile = { tempFile },
                    ioDispatcher = ioDispatcher,
                )
                restoreOwnsTempFile = true
                fail("Expected IOException")
            } catch (e: IOException) {
                assertEquals("Stream truncated", e.message)
            }

            assertFalse("restoreOwnsTempFile must stay false when copy fails", restoreOwnsTempFile)
            assertThreadPrefix("backup-io-restore-fail-test", deleteThread.get())
            assertFalse("Partial restore temp file must be deleted on failure", tempFile.exists())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun copyInputStreamToTempFile_deletesTempFileOnIoDispatcher_whenCancelled() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-restore-cancel-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val deleteThread = AtomicReference<String?>()
            val tempFile = DeleteTrackingFile(temporaryFolder.root, "temp_restore_cancel.zip", deleteThread)
            val copyStarted = CountDownLatch(1)
            val allowContinue = CountDownLatch(1)
            val slowInput = object : InputStream() {
                private var calls = 0
                override fun read(): Int = -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (calls++ == 0) {
                        val size = minOf(len, 1024)
                        b.fill(5, off, off + size)
                        copyStarted.countDown()
                        allowContinue.await(5, TimeUnit.SECONDS)
                        return size
                    }
                    return -1
                }
            }

            val job = launch(Dispatchers.Default) {
                copyInputStreamToTempFile(
                    openInputStream = { slowInput },
                    createTempFile = { tempFile },
                    ioDispatcher = ioDispatcher,
                )
            }

            assertTrue("Restore copy should start on IO dispatcher", copyStarted.await(5, TimeUnit.SECONDS))
            job.cancel()
            allowContinue.countDown()
            job.join()

            assertThreadPrefix("backup-io-restore-cancel-test", deleteThread.get())
            assertFalse("Partial restore temp file must be deleted on cancellation", tempFile.exists())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun copyInputStreamToTempFile_handlesNullStreamGracefully() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-restore-null-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val expectedFile = File(temporaryFolder.root, "temp_restore_null.zip")
            val result = copyInputStreamToTempFile(
                openInputStream = { null },
                createTempFile = { expectedFile },
                ioDispatcher = ioDispatcher,
            )

            assertEquals(expectedFile, result)
            assertFalse("File should not be created when input stream is null", result.exists())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun deleteTempFileOnIo_runsOnIoDispatcher() = runBlocking {
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "backup-io-delete-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val deleteThread = AtomicReference<String?>()
            val file = DeleteTrackingFile(temporaryFolder.root, "temp_delete.zip", deleteThread).apply {
                writeBytes("cleanup".toByteArray())
            }

            deleteTempFileOnIo(file, ioDispatcher = ioDispatcher)

            assertThreadPrefix("backup-io-delete-test", deleteThread.get())
            assertFalse("Temp file should be deleted", file.exists())
        } finally {
            ioDispatcher.close()
        }
    }

    @Test
    fun twentyMbZipOffload_avoidsBlockingMainDispatcherThread() = runBlocking {
        val mainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "simulated-main-thread")
        }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        try {
            // Warm up Dispatchers.IO thread pool before measuring main-thread latency.
            withContext(Dispatchers.IO) {}

            val sourceZip = createTestZipFile(
                target = File(temporaryFolder.root, "backup_20mb.zip"),
                payloadBytes = 20 * 1024 * 1024,
            )
            val syncDestination = File(temporaryFolder.root, "sync_dest.zip")
            val asyncDestination = File(temporaryFolder.root, "async_dest.zip")

            // Baseline: synchronous copy on the main thread stalls a queued main-thread task for the full copy duration.
            val syncCopyStarted = CountDownLatch(1)
            val syncJob = launch(mainDispatcher) {
                syncCopyStarted.countDown()
                FileOutputStream(syncDestination).use { out ->
                    FileInputStream(sourceZip).use { input ->
                        input.copyTo(out)
                    }
                }
            }
            assertTrue(syncCopyStarted.await(5, TimeUnit.SECONDS))
            val syncProbeStartNs = System.nanoTime()
            val syncMainStallMs = async(mainDispatcher) {
                (System.nanoTime() - syncProbeStartNs) / 1_000_000.0
            }.await()
            syncJob.join()

            // Fixed: offloaded copy on Dispatchers.IO frees the main thread immediately.
            val exportCopySource = File(temporaryFolder.root, "export_20mb.zip").apply {
                sourceZip.copyTo(this, overwrite = true)
            }
            val ioThreadName = AtomicReference<String?>()
            val asyncJob = launch(mainDispatcher) {
                copyExportFileToOutputStream(
                    exportFile = exportCopySource,
                    openOutputStream = {
                        ioThreadName.set(Thread.currentThread().name)
                        FileOutputStream(asyncDestination)
                    },
                    ioDispatcher = Dispatchers.IO,
                )
            }
            val asyncProbeStartNs = System.nanoTime()
            val asyncMainStallMs = async(mainDispatcher) {
                (System.nanoTime() - asyncProbeStartNs) / 1_000_000.0
            }.await()
            asyncJob.join()

            println(
                "20 MB ZIP main-thread stall: before(sync)=${"%.2f".format(syncMainStallMs)}ms, " +
                    "after(Dispatchers.IO)=${"%.2f".format(asyncMainStallMs)}ms"
            )

            assertFalse(
                "Stream copy must not execute on main thread, was ${ioThreadName.get()}",
                ioThreadName.get()?.startsWith("simulated-main-thread") == true,
            )
            assertEquals(sourceZip.length(), asyncDestination.length())
            assertFalse("Export temp file should be deleted after offloaded copy", exportCopySource.exists())
            assertTrue(
                "Expected offloaded copy not to block main thread (sync=${syncMainStallMs}ms, async=${asyncMainStallMs}ms)",
                asyncMainStallMs < 100.0,
            )
        } finally {
            mainDispatcher.close()
        }
    }

    private fun createTestZipFile(target: File, payloadBytes: Int): File {
        ZipOutputStream(FileOutputStream(target)).use { zipOut ->
            zipOut.setLevel(0)
            zipOut.putNextEntry(ZipEntry("database.bin"))
            val chunk = ByteArray(64 * 1024) { index -> (index and 0xFF).toByte() }
            var remaining = payloadBytes
            while (remaining > 0) {
                val toWrite = minOf(chunk.size, remaining)
                zipOut.write(chunk, 0, toWrite)
                remaining -= toWrite
            }
            zipOut.closeEntry()
        }
        return target
    }
}
