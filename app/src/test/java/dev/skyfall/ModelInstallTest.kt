package dev.skyfall

import android.app.DownloadManager
import dev.skyfall.core.RoutingConfig
import dev.skyfall.model.ModelInstall
import dev.skyfall.model.ModelLocator
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelInstallTest {
    @Test
    fun downloadUrlIsThePublicLitertFile() {
        assertEquals(
            "https://huggingface.co/corbanyax/andy-select-v2-2b-GGUF/resolve/main/andy-select-v2-2b-Q4_K_M.gguf",
            ModelInstall.DOWNLOAD_URL,
        )
        assertEquals("1.3 GB, use Wi-Fi", ModelInstall.WIFI_NOTE)
        assertEquals("andy-select-v2-2b-Q4_K_M.gguf.partial", ModelInstall.STAGING_FILE_NAME)
        assertEquals(RoutingConfig.MODEL_SHA256, "afb36dcb994073a2009763c6964f4055e7db576922f7e32249170cb106a6441a")
    }

    @Test
    fun statusCodesMatchDownloadManager() {
        assertEquals(DownloadManager.STATUS_SUCCESSFUL, ModelInstall.STATUS_SUCCESSFUL)
        assertEquals(DownloadManager.STATUS_FAILED, ModelInstall.STATUS_FAILED)
        assertEquals(DownloadManager.STATUS_PAUSED, ModelInstall.STATUS_PAUSED)
        assertEquals(DownloadManager.ERROR_INSUFFICIENT_SPACE, ModelInstall.REASON_INSUFFICIENT_SPACE)
        assertEquals(DownloadManager.ERROR_HTTP_DATA_ERROR, ModelInstall.REASON_HTTP_DATA_ERROR)
    }

    @Test
    fun sizeCheckMatchesTheLoader() {
        val dir = tempDir()
        val big = File(dir, "big.litertlm")
        RandomAccessFile(big, "rw").use { it.setLength(RoutingConfig.MIN_MODEL_BYTES) }
        val small = File(dir, "small.litertlm")
        RandomAccessFile(small, "rw").use { it.setLength(RoutingConfig.MIN_MODEL_BYTES - 1) }
        assertTrue(ModelInstall.acceptable(big.length()))
        assertTrue(ModelLocator.usable(big))
        assertFalse(ModelInstall.acceptable(small.length()))
        assertFalse(ModelLocator.usable(small))
    }

    @Test
    fun progressPercent() {
        assertNull(ModelInstall.progressPercent(10, 0))
        assertNull(ModelInstall.progressPercent(10, -1))
        assertEquals(0, ModelInstall.progressPercent(0, 100))
        assertEquals(42, ModelInstall.progressPercent(42, 100))
        assertEquals(100, ModelInstall.progressPercent(100, 100))
        assertEquals(100, ModelInstall.progressPercent(150, 100))
        assertEquals("Downloading 42%", ModelInstall.transferLabel("Downloading", 42, 100))
        assertEquals("Downloading", ModelInstall.transferLabel("Downloading", 0, -1))
        assertEquals("Downloading 42% · paused", ModelInstall.transferLabel("Downloading", 42, 100, paused = true))
    }

    @Test
    fun classifiesDownloadStatus() {
        assertEquals(ModelInstall.DownloadPhase.SUCCESS, ModelInstall.downloadPhase(ModelInstall.STATUS_SUCCESSFUL))
        assertEquals(ModelInstall.DownloadPhase.FAILED, ModelInstall.downloadPhase(ModelInstall.STATUS_FAILED))
        assertEquals(ModelInstall.DownloadPhase.ACTIVE, ModelInstall.downloadPhase(ModelInstall.STATUS_PAUSED))
        assertEquals(ModelInstall.DownloadPhase.ACTIVE, ModelInstall.downloadPhase(2))
    }

    @Test
    fun failureTextKeepsHttpStatus() {
        assertEquals("Download failed: not enough free space", ModelInstall.downloadFailureText(1006))
        assertEquals("Download failed: HTTP 401", ModelInstall.downloadFailureText(401))
        assertEquals("Download failed (0)", ModelInstall.downloadFailureText(0))
    }

    @Test
    fun rejectsASmallFileWithoutTouchingTheDestination() {
        val dir = tempDir()
        val source = File(dir, "fake.litertlm").apply { writeBytes(ByteArray(32) { 7 }) }
        val destination = File(dir, "models/gemma-4-E2B-it.litertlm").apply {
            parentFile?.mkdirs()
            writeText("keep")
        }
        val result = ModelInstall.place(source, destination, minBytes = 100)
        assertTrue(result is ModelInstall.Result.TooSmall)
        assertEquals(32L, (result as ModelInstall.Result.TooSmall).bytes)
        assertFalse(source.exists())
        assertEquals("keep", destination.readText())
        assertTrue(ModelInstall.rejectionMessage(32).contains("32"))
    }

    @Test
    fun movesALargeEnoughFileIntoTheModelPath() {
        val dir = tempDir()
        val source = File(dir, "in.litertlm").apply { writeText("weights") }
        val destination = File(dir, "models/gemma-4-E2B-it.litertlm")
        val result = ModelInstall.place(source, destination, minBytes = 4, expectedSha256 = ModelInstall.sha256(source))
        assertTrue(result is ModelInstall.Result.Installed)
        assertEquals("weights", destination.readText())
        assertFalse(source.exists())
        assertEquals(destination.parentFile, ModelInstall.stagingFile(destination).parentFile)
    }

    @Test
    fun checksumFailurePreservesTheCurrentModel() {
        val dir = tempDir()
        val destination = File(dir, "current").apply { writeText("valid model") }
        val source = File(dir, "new").apply { writeText("other model") }
        assertEquals(ModelInstall.Result.InvalidChecksum, ModelInstall.place(source, destination,
            minBytes = 4, expectedSha256 = ModelInstall.sha256(destination)))
        assertEquals("valid model", destination.readText())
        assertFalse(source.exists())
    }

    @Test
    fun copyStreamReportsProgress() {
        val input = ByteArrayInputStream(ByteArray(10) { it.toByte() })
        val output = ByteArrayOutputStream()
        val seen = ArrayList<Int>()
        val copied = ModelInstall.copyStream(input, output, totalBytes = 10, bufferSize = 4) { done, total ->
            seen += ModelInstall.progressPercent(done, total) ?: -1
        }
        assertEquals(10L, copied)
        assertEquals(10, output.size())
        assertEquals(listOf(40, 80, 100), seen)
    }

    private fun tempDir(): File = File(System.getProperty("java.io.tmpdir"), "skyfall-model-${System.nanoTime()}").apply {
        mkdirs()
        deleteOnExit()
    }
}
