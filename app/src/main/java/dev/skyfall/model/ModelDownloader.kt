package dev.skyfall.model

import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.util.Log
import dev.skyfall.prefs.SkyfallPrefs
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class ModelTransfer(
    val running: Boolean = false,
    val message: String = "",
)

/**
 * Downloads the Andy-Select GGUF with [DownloadManager], or copies a user-picked
 * file into [ModelLocator.external]. The installed file must match the published checksum.
 */
class ModelDownloader(
    context: Context,
    private val prefs: SkyfallPrefs,
    private val scope: CoroutineScope,
    private val onInstalled: suspend () -> Unit,
) {
    private val app = context.applicationContext
    private val manager: DownloadManager? = app.getSystemService(DownloadManager::class.java)
    private val _transfer = MutableStateFlow(ModelTransfer())
    val transfer: StateFlow<ModelTransfer> = _transfer
    private var watchJob: Job? = null

    fun resume() {
        val id = prefs.modelDownloadId
        if (id < 0L) return
        if (!_transfer.value.running) {
            _transfer.value = ModelTransfer(running = true, message = "Downloading")
        }
        watch(id)
    }

    fun download() {
        if (_transfer.value.running) return
        val downloads = manager
        if (downloads == null) {
            _transfer.value = ModelTransfer(message = "Download manager is unavailable")
            return
        }
        val root = app.getExternalFilesDir(null)
        if (root == null) {
            _transfer.value = ModelTransfer(message = "External storage is unavailable")
            return
        }
        _transfer.value = ModelTransfer(running = true, message = "Downloading")
        File(root, "models").mkdirs()
        val existing = prefs.modelDownloadId
        if (existing >= 0L && snapshot(downloads, existing).phase == ModelInstall.DownloadPhase.ACTIVE) {
            watch(existing)
            return
        }
        if (existing >= 0L) {
            runCatching { downloads.remove(existing) }
            prefs.modelDownloadId = -1L
        }
        val staging = ModelInstall.stagingFile(ModelLocator.external(app))
        if (staging.exists()) staging.delete()
        val request = DownloadManager.Request(Uri.parse(ModelInstall.DOWNLOAD_URL))
            .setTitle("Andy-Select v2 2B")
            .setDescription(ModelInstall.WIFI_NOTE)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(app, null, "models/${ModelInstall.STAGING_FILE_NAME}")
            .setAllowedOverMetered(true)
            .setMimeType("application/octet-stream")
        val id = try {
            downloads.enqueue(request)
        } catch (error: Exception) {
            Log.e(TAG, "enqueue failed", error)
            _transfer.value = ModelTransfer(message = error.message ?: "Could not start the download")
            return
        }
        Log.i(TAG, "enqueued model download id=$id")
        prefs.modelDownloadId = id
        watch(id)
    }

    fun import(uri: Uri) {
        if (_transfer.value.running) return
        _transfer.value = ModelTransfer(running = true, message = "Importing")
        scope.launch(Dispatchers.IO) {
            val staging = ModelInstall.stagingFile(ModelLocator.external(app))
            try {
                staging.parentFile?.mkdirs()
                if (staging.exists()) staging.delete()
                val total = app.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                val input = app.contentResolver.openInputStream(uri) ?: error("Could not open the file")
                input.use { source ->
                    staging.outputStream().use { output ->
                        ModelInstall.copyStream(source, output, total) { copied, size ->
                            val label = ModelInstall.transferLabel("Importing", copied, size)
                            if (_transfer.value.message != label) {
                                _transfer.value = ModelTransfer(running = true, message = label)
                            }
                        }
                    }
                }
                apply(ModelInstall.place(staging, ModelLocator.external(app)))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "import failed", error)
                if (staging.exists()) staging.delete()
                _transfer.value = ModelTransfer(message = error.message ?: "Import failed")
            }
        }
    }

    private fun watch(id: Long) {
        watchJob?.cancel()
        watchJob = scope.launch(Dispatchers.IO) {
            val downloads = manager
            if (downloads == null) {
                _transfer.value = ModelTransfer(message = "Download manager is unavailable")
                return@launch
            }
            try {
                while (isActive) {
                    val snap = snapshot(downloads, id)
                    if (snap.missing) {
                        forget(downloads, id)
                        _transfer.value = ModelTransfer(message = "Download is no longer in the queue")
                        return@launch
                    }
                    when (snap.phase) {
                        ModelInstall.DownloadPhase.ACTIVE -> {
                            _transfer.value = ModelTransfer(
                                running = true,
                                message = ModelInstall.transferLabel(
                                    "Downloading",
                                    snap.downloaded,
                                    snap.total,
                                    paused = snap.paused,
                                ),
                            )
                            delay(POLL_MS)
                        }
                        ModelInstall.DownloadPhase.SUCCESS -> {
                            val file = snap.file ?: copyFromManager(downloads, id, snap.total)
                            if (file == null || !file.isFile) {
                                forget(downloads, id)
                                _transfer.value = ModelTransfer(message = "Download finished but the file is missing")
                            } else {
                                val result = ModelInstall.place(file, ModelLocator.external(app))
                                // Remove the download record after the move so remove() cannot delete the model.
                                forget(downloads, id)
                                apply(result)
                            }
                            return@launch
                        }
                        ModelInstall.DownloadPhase.FAILED -> {
                            forget(downloads, id)
                            _transfer.value = ModelTransfer(message = ModelInstall.downloadFailureText(snap.reason))
                            return@launch
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "watch failed id=$id", error)
                _transfer.value = ModelTransfer(message = error.message ?: "Download failed")
            }
        }
    }

    private suspend fun apply(result: ModelInstall.Result) {
        when (result) {
            is ModelInstall.Result.Installed -> {
                val installed = ModelLocator.external(app)
                if (!ModelInstall.checksumMatches(installed)) {
                    installed.delete()
                    _transfer.value = ModelTransfer(message = "Checksum did not match the published Andy-Select file.")
                    return
                }
                _transfer.value = ModelTransfer(running = true, message = "Loading model")
                onInstalled()
                _transfer.value = ModelTransfer()
            }
            is ModelInstall.Result.TooSmall -> {
                _transfer.value = ModelTransfer(message = ModelInstall.rejectionMessage(result.bytes))
            }
        }
    }

    private fun copyFromManager(downloads: DownloadManager, id: Long, total: Long): File? {
        val uri = downloads.getUriForDownloadedFile(id) ?: return null
        if (uri.scheme == "file") return uri.path?.let(::File)?.takeIf { it.isFile }
        val staging = ModelInstall.stagingFile(ModelLocator.external(app))
        staging.parentFile?.mkdirs()
        val input = app.contentResolver.openInputStream(uri) ?: return null
        input.use { source ->
            staging.outputStream().use { output ->
                ModelInstall.copyStream(source, output, total) { copied, size ->
                    val label = ModelInstall.transferLabel("Installing", copied, size)
                    if (_transfer.value.message != label) {
                        _transfer.value = ModelTransfer(running = true, message = label)
                    }
                }
            }
        }
        return staging.takeIf { it.isFile }
    }

    private fun forget(downloads: DownloadManager, id: Long) {
        if (prefs.modelDownloadId == id) prefs.modelDownloadId = -1L
        runCatching { downloads.remove(id) }
    }

    private data class Snap(
        val phase: ModelInstall.DownloadPhase,
        val downloaded: Long = 0L,
        val total: Long = -1L,
        val reason: Int = 0,
        val paused: Boolean = false,
        val file: File? = null,
        val missing: Boolean = false,
    )

    private fun snapshot(downloads: DownloadManager, id: Long): Snap {
        val cursor = downloads.query(DownloadManager.Query().setFilterById(id)) ?: return Snap(
            phase = ModelInstall.DownloadPhase.FAILED,
            missing = true,
        )
        cursor.use {
            if (!it.moveToFirst()) {
                return Snap(phase = ModelInstall.DownloadPhase.FAILED, missing = true)
            }
            val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val downloaded = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            val reason = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
            return Snap(
                phase = ModelInstall.downloadPhase(status),
                downloaded = downloaded,
                total = total,
                reason = reason,
                paused = status == ModelInstall.STATUS_PAUSED,
                file = localFile(it),
            )
        }
    }

    private fun localFile(cursor: Cursor): File? {
        val uriIndex = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
        val raw = if (uriIndex >= 0) cursor.getString(uriIndex) else null
        if (raw.isNullOrBlank()) return null
        val uri = Uri.parse(raw)
        if (uri.scheme != "file") return null
        return uri.path?.let(::File)?.takeIf { it.isFile }
    }

    companion object {
        private const val TAG = "Skyfall"
        private const val POLL_MS = 500L
    }
}
