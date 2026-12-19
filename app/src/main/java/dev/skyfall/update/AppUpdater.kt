package dev.skyfall.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data class Available(val release: GithubRelease, val note: String = "") : UpdateState()
    data class Downloading(val message: String) : UpdateState()
    data class Installing(val message: String) : UpdateState()
    data class Notice(val message: String, val error: Boolean) : UpdateState()
}

/**
 * Checks GitHub Releases and installs a newer APK from the app cache.
 * Nothing here reads or writes getExternalFilesDir(), where the Andy-Select file lives.
 */
class AppUpdater(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val generation = AtomicInteger(0)
    private var job: Job? = null
    private var offered: GithubRelease? = null

    val installedCode: Long
    val installedName: String

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    init {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        installedCode = info.longVersionCode
        installedName = info.versionName ?: installedCode.toString()
    }

    fun installedLabel(): String {
        val name = installedName.trim().removePrefix("v").removePrefix("V")
        return "Installed v$name ($installedCode)"
    }

    fun checkOnStart() = check(quiet = true)

    fun checkFromButton() = check(quiet = false)

    fun startUpdate() {
        val release = offered ?: ( _state.value as? UpdateState.Available)?.release ?: return
        if (_state.value is UpdateState.Downloading || _state.value is UpdateState.Installing) return
        if (!canInstallPackages()) {
            _state.value = UpdateState.Available(release, note = UpdateMessages.UNKNOWN_APPS)
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${app.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { app.startActivity(intent) }
            return
        }
        job?.cancel()
        val token = generation.incrementAndGet()
        // Reserve the shared cache path before dispatching to the worker.
        _state.value = UpdateState.Downloading(UpdateMessages.downloadProgress(0, release.size))
        job = scope.launch(Dispatchers.IO) {
            val apk = UpdatePaths.apkFile(app.cacheDir)
            try {
                download(release, apk) { message ->
                    if (generation.get() == token) _state.value = UpdateState.Downloading(message)
                }
                if (generation.get() != token) return@launch
                _state.value = UpdateState.Downloading(UpdateMessages.VERIFYING)
                UpdateVerification.verify(app.packageManager, app.packageName, apk, release)
                if (generation.get() != token) return@launch
                _state.value = UpdateState.Installing(UpdateMessages.INSTALLING)
                install(apk)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "update install failed: ${error.javaClass.simpleName}")
                if (generation.get() == token) {
                    _state.value = UpdateState.Notice(UpdateMessages.failureText(error), error = true)
                }
            } finally {
                if (apk.exists()) apk.delete()
            }
        }
    }

    fun onWaitingForUser() {
        _state.value = UpdateState.Installing(UpdateMessages.CONFIRM_INSTALL)
    }

    fun onSuccess() {
        generation.incrementAndGet()
        offered = null
        _state.value = UpdateState.Notice(UpdateMessages.INSTALLED, error = false)
    }

    fun onFailure(status: Int, raw: String?) {
        generation.incrementAndGet()
        _state.value = UpdateState.Notice(UpdateMessages.installFailure(status, raw), error = true)
    }

    private fun check(quiet: Boolean) {
        if (_state.value is UpdateState.Downloading || _state.value is UpdateState.Installing) return
        job?.cancel()
        val token = generation.incrementAndGet()
        if (!quiet) _state.value = UpdateState.Checking
        job = scope.launch(Dispatchers.IO) {
            val result = try {
                UpdateCheck.decide(installedCode, ReleaseClient.fetch(GithubReleaseParser.LATEST_URL))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.i(TAG, "update check failed: ${error.javaClass.simpleName}")
                CheckResult.Offline
            }
            if (generation.get() != token) return@launch
            publish(result, quiet)
        }
    }

    private fun publish(result: CheckResult, quiet: Boolean) {
        if (result is CheckResult.Update) {
            offered = result.release
            _state.value = UpdateState.Available(result.release)
            return
        }
        if (quiet) return
        offered = null
        val error = result !is CheckResult.Current
        _state.value = UpdateState.Notice(UpdateMessages.manualCheckMessage(result), error = error)
    }

    private fun canInstallPackages(): Boolean = try {
        app.packageManager.canRequestPackageInstalls()
    } catch (_: SecurityException) {
        false
    }

    private fun download(release: GithubRelease, destination: File, onProgress: (String) -> Unit) {
        destination.parentFile?.mkdirs()
        val partial = File(destination.parentFile, destination.name + ".partial")
        if (partial.exists()) partial.delete()
        val connection = ReleaseClient.open(release.apkUrl, "application/octet-stream")
        try {
            val status = connection.responseCode
            if (status !in 200..299) throw IOException("http $status")
            val total = release.size
            onProgress(UpdateMessages.downloadProgress(0, total))
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var readTotal = 0L
                    var lastLabel = ""
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        check(readTotal + count <= total) { UpdateMessages.DIGEST_MISMATCH }
                        output.write(buffer, 0, count)
                        readTotal += count
                        val label = UpdateMessages.downloadProgress(readTotal, total)
                        if (label != lastLabel) {
                            lastLabel = label
                            onProgress(label)
                        }
                    }
                }
            }
            if (partial.length() <= 0L) error(UpdateMessages.EMPTY_DOWNLOAD)
            if (!UpdatePaths.looksLikeApk(partial)) error(UpdateMessages.NOT_AN_APK)
            if (destination.exists()) destination.delete()
            if (!partial.renameTo(destination)) {
                partial.copyTo(destination, overwrite = true)
                partial.delete()
            }
        } finally {
            connection.disconnect()
            if (partial.exists()) partial.delete()
        }
    }

    private fun install(apk: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setSize(apk.length())
            setAppPackageName(app.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        var session: PackageInstaller.Session? = null
        try {
            session = installer.openSession(sessionId)
            session.openWrite("base.apk", 0, apk.length()).use { output ->
                apk.inputStream().use { input -> input.copyTo(output) }
                session.fsync(output)
            }
            val callback = Intent(app, UpdateInstallReceiver::class.java).setAction(UpdateInstallReceiver.ACTION)
            val flags = if (Build.VERSION.SDK_INT >= 31) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pending = PendingIntent.getBroadcast(app, sessionId, callback, flags)
            session.commit(pending.intentSender)
            session.close()
            session = null
        } catch (error: Exception) {
            runCatching { session?.abandon() }
            throw error
        } finally {
            if (session != null) {
                runCatching { session.abandon() }
                runCatching { session.close() }
            }
        }
    }

    private companion object {
        const val TAG = "Skyfall"
    }
}
