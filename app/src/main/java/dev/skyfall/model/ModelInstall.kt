package dev.skyfall.model

import dev.skyfall.core.RoutingConfig
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Pure checks for putting the Andy-Select GGUF where [ModelLocator] loads it.
 * DownloadManager and the document picker stay outside this object.
 */
object ModelInstall {
    const val DOWNLOAD_URL =
        "https://huggingface.co/corbanyax/andy-select-v2-2b-GGUF/resolve/main/andy-select-v2-2b-Q4_K_M.gguf"

    /** Staging name so a partial download is not treated as the model. */
    const val STAGING_FILE_NAME = "${RoutingConfig.MODEL_FILE_NAME}.partial"

    const val WIFI_NOTE = "1.3 GB, use Wi-Fi"

    const val BUFFER_BYTES = 256 * 1024

    // Match android.app.DownloadManager status and error codes.
    const val STATUS_SUCCESSFUL = 8
    const val STATUS_FAILED = 16
    const val STATUS_PAUSED = 4
    const val REASON_HTTP_DATA_ERROR = 1004
    const val REASON_TOO_MANY_REDIRECTS = 1005
    const val REASON_INSUFFICIENT_SPACE = 1006
    const val REASON_CANNOT_RESUME = 1008
    const val REASON_FILE_ALREADY_EXISTS = 1009

    enum class DownloadPhase { ACTIVE, SUCCESS, FAILED }

    sealed class Result {
        data object Installed : Result()
        data class TooSmall(val bytes: Long) : Result()
    }

    fun stagingFile(modelFile: File): File = File(modelFile.parentFile, STAGING_FILE_NAME)

    fun acceptable(bytes: Long, minBytes: Long = RoutingConfig.MIN_MODEL_BYTES): Boolean =
        bytes >= minBytes

    /** Null when the server has not reported a total size yet. */
    fun progressPercent(copied: Long, total: Long): Int? {
        if (total <= 0L) return null
        val percent = (copied.coerceAtLeast(0L) * 100L) / total
        return percent.toInt().coerceIn(0, 100)
    }

    fun transferLabel(action: String, copied: Long, total: Long, paused: Boolean = false): String {
        val percent = progressPercent(copied, total)
        val base = if (percent == null) action else "$action $percent%"
        return if (paused) "$base · paused" else base
    }

    fun downloadPhase(status: Int): DownloadPhase = when (status) {
        STATUS_SUCCESSFUL -> DownloadPhase.SUCCESS
        STATUS_FAILED -> DownloadPhase.FAILED
        else -> DownloadPhase.ACTIVE
    }

    fun downloadFailureText(reason: Int): String = when (reason) {
        REASON_INSUFFICIENT_SPACE -> "Download failed: not enough free space"
        REASON_TOO_MANY_REDIRECTS -> "Download failed: too many redirects"
        REASON_CANNOT_RESUME -> "Download failed: cannot resume"
        REASON_HTTP_DATA_ERROR -> "Download failed: network error"
        REASON_FILE_ALREADY_EXISTS -> "Download failed: file already exists"
        in 400..599 -> "Download failed: HTTP $reason"
        else -> "Download failed ($reason)"
    }

    fun rejectionMessage(bytes: Long): String =
        "File is under 1 GB ($bytes bytes) and was not installed."

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    fun checksumMatches(file: File, expected: String = RoutingConfig.MODEL_SHA256): Boolean =
        file.isFile && sha256(file).equals(expected, ignoreCase = true)

    /**
     * Move [source] onto [destination] when it passes the size check.
     * A rejected file is deleted. [destination] is left as it was.
     */
    fun place(source: File, destination: File, minBytes: Long = RoutingConfig.MIN_MODEL_BYTES): Result {
        val bytes = if (source.isFile) source.length() else 0L
        if (!acceptable(bytes, minBytes)) {
            if (source.absolutePath != destination.absolutePath) source.delete()
            return Result.TooSmall(bytes)
        }
        if (source.absolutePath == destination.absolutePath) return Result.Installed
        destination.parentFile?.mkdirs()
        if (destination.exists() && !destination.delete()) {
            error("Could not replace ${destination.name}")
        }
        val moved = source.renameTo(destination)
        if (!moved) {
            source.copyTo(destination, overwrite = true)
            source.delete()
        }
        val installed = if (destination.isFile) destination.length() else 0L
        return if (acceptable(installed, minBytes)) {
            Result.Installed
        } else {
            destination.delete()
            Result.TooSmall(installed)
        }
    }

    fun copyStream(
        input: InputStream,
        output: OutputStream,
        totalBytes: Long,
        bufferSize: Int = BUFFER_BYTES,
        onProgress: (copied: Long, total: Long) -> Unit = { _, _ -> },
    ): Long {
        val buffer = ByteArray(bufferSize.coerceAtLeast(1))
        var copied = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            output.write(buffer, 0, read)
            copied += read
            onProgress(copied, totalBytes)
        }
        output.flush()
        return copied
    }
}
