package dev.skyfall.update

import android.content.pm.PackageInstaller
import java.io.File

object UpdatePaths {
    const val APK_FILE_NAME = "skyfall-update.apk"

    /** Cache file only. The Andy-Select file lives under getExternalFilesDir()/models and is not this path. */
    fun apkFile(cacheDir: File): File = File(cacheDir, APK_FILE_NAME)

    fun touchesModel(file: File, modelFile: File): Boolean {
        val target = file.canonicalFile
        val model = modelFile.canonicalFile
        if (target == model) return true
        val modelDir = model.parentFile?.canonicalFile ?: return false
        val dir = modelDir.path
        val path = target.path
        return path == dir || path.startsWith(dir + File.separator)
    }

    fun looksLikeApk(file: File): Boolean {
        if (!file.isFile || file.length() < 4L) return false
        val header = ByteArray(4)
        file.inputStream().use { input ->
            if (input.read(header) != 4) return false
        }
        return header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
    }
}

object UpdateMessages {
    const val EMPTY_DOWNLOAD = "The download was empty."
    const val NOT_AN_APK = "The downloaded file is not an APK."
    const val UNKNOWN_APPS = "Android requires permission for in-app updates."
    const val VERIFYING = "Verifying the Skyfall update."
    const val INSTALLING = "Waiting for Android to review the update."
    const val CONFIRM_INSTALL = "Review the update in Android’s install prompt."
    const val INSTALLED = "Update installed."
    const val DOWNLOAD_FAILED = "The download failed. Check the connection and try again."
    const val UPDATE_FAILED = "The update failed."
    const val DIGEST_MISMATCH = "The download doesn't match the published file. The update was stopped."
    const val IDENTITY_MISMATCH = "The app or version doesn't match this update. Keep your current installation."
    const val SIGNATURE_MISMATCH = "The signing certificate doesn't match Skyfall. Keep your current installation."
    const val BLOCKED = "Android blocked this update. Keep your current installation."
    const val UP_TO_DATE = "This is the latest version."
    const val NO_RELEASE = "No release has been published yet."
    const val RATE_LIMIT = "GitHub is limiting update checks. Try again later."
    const val OFFLINE = "No connection. Try again when you are online."

    fun updateButton(versionName: String): String {
        var shown = versionName.trim()
        if (shown.startsWith("Skyfall ")) shown = shown.removePrefix("Skyfall ").trim()
        if (shown.startsWith("v") || shown.startsWith("V")) shown = shown.drop(1)
        if (shown.isEmpty()) shown = versionName.trim()
        return "Update to v$shown"
    }

    fun downloadProgress(bytesRead: Long, totalBytes: Long): String {
        if (totalBytes > 0L) {
            val percent = ((bytesRead.coerceAtLeast(0) * 100) / totalBytes).toInt().coerceIn(0, 100)
            return "Downloading update $percent%."
        }
        val mb = (bytesRead.coerceAtLeast(0) / (1024 * 1024)).toInt()
        return if (mb <= 0) "Downloading update." else "Downloading update, $mb MB."
    }

    fun manualCheckMessage(result: CheckResult): String = when (result) {
        is CheckResult.Update -> updateButton(result.release.versionName)
        CheckResult.Current -> UP_TO_DATE
        CheckResult.NoRelease -> NO_RELEASE
        CheckResult.RateLimited -> RATE_LIMIT
        CheckResult.Offline -> OFFLINE
        is CheckResult.Failed -> result.message
    }

    fun failureText(error: Throwable): String {
        val message = error.message.orEmpty()
        if (message in setOf(EMPTY_DOWNLOAD, NOT_AN_APK, DIGEST_MISMATCH, IDENTITY_MISMATCH, SIGNATURE_MISMATCH)) return message
        if (message.startsWith("http ")) return DOWNLOAD_FAILED
        return UPDATE_FAILED
    }

    fun installFailure(status: Int, raw: String?): String {
        if (status == PackageInstaller.STATUS_FAILURE_BLOCKED) return BLOCKED
        val detail = raw.orEmpty().trim()
        if (
            detail.contains("UPDATE_INCOMPATIBLE", ignoreCase = true) ||
            detail.contains("signatures do not match", ignoreCase = true)
        ) {
            return SIGNATURE_MISMATCH
        }
        return when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Install cancelled."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough free space to install the update."
            PackageInstaller.STATUS_FAILURE_INVALID -> NOT_AN_APK
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE,
            -> IDENTITY_MISMATCH
            else -> UPDATE_FAILED
        }
    }
}
