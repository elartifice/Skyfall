package dev.skyfall.runtime

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.skyfall.core.CommandRun
import dev.skyfall.core.LogExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class ReportStatus { OFF, WRITING, SAVED, ERROR, EXPIRED, SETUP_FAILED }
data class ReportState(val status: ReportStatus, val count: Int = 0, val until: Long = 0) {
    val active: Boolean get() = until != 0L
}

/** Append only newly completed, already redacted commands. Never read a provider's file. */
internal class ReportHistory private constructor(private val data: JsonObject) {
    private val commands get() = data.getAsJsonArray("commands")
    val count get() = commands.size()

    fun add(run: CommandRun) {
        val safe = JsonParser.parseString(LogExport.toJson(listOf(run), emptyList(), "CPU"))
            .asJsonObject.getAsJsonArray("commands").single().asJsonObject
        val sequence = commands.lastOrNull()?.asJsonObject?.get("run")?.asInt ?: 0
        safe.addProperty("run", sequence + 1)
        commands.add(safe)
        if (count > LIMIT) commands.remove(0)
    }

    override fun toString(): String = data.toString()

    companion object {
        const val LIMIT = 100
        fun open(previous: String? = null): ReportHistory {
            val empty = LogExport.toJson(emptyList(), emptyList(), "CPU")
            val root = JsonParser.parseString(previous ?: empty).asJsonObject
            require(root["schema"] == JsonParser.parseString(empty).asJsonObject["schema"])
            return ReportHistory(root)
        }
    }
}

/**
 * Opt-in, one newly created document. The provider owns any network sync.
 * Main-thread state with a single ordered writer. No broad storage permissions,
 * account credentials, background service or backfill of earlier commands.
 */
class TestReports(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store = app.getSharedPreferences("test-report", Context.MODE_PRIVATE)
    private val access = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private val writeLock = Mutex()
    private val _state = MutableStateFlow(ReportState(ReportStatus.OFF))
    val state = _state.asStateFlow()
    private var target: Uri? = null
    private var history: ReportHistory? = null
    private var expiration: Job? = null
    private var writer: Job? = null
    private var revision = 0L

    init {
        store.getString("file", null)?.let { path ->
            target = Uri.parse(path)
            val until = store.getLong("until", 0L)
            if (!valid(until)) stop(ReportStatus.EXPIRED)
            else {
                val restored = runCatching { ReportHistory.open(store.getString("data", null)) }.getOrNull()
                if (restored == null) stop(ReportStatus.SETUP_FAILED)
                else activate(restored, until)
            }
        }
    }

    /** Only the system CreateDocument result is accepted here. */
    fun start(uri: Uri) {
        if (target != null) return
        if (uri.scheme != "content" || runCatching {
                app.contentResolver.takePersistableUriPermission(uri, access)
            }.isFailure) {
            _state.value = ReportState(ReportStatus.SETUP_FAILED)
            return
        }
        target = uri
        activate(ReportHistory.open(), System.currentTimeMillis() + DAY)
    }

    private fun activate(log: ReportHistory, until: Long) {
        history = log
        _state.value = ReportState(ReportStatus.WRITING, log.count, until)
        expiration = scope.launch {
            delay((until - System.currentTimeMillis()).coerceAtLeast(1))
            stop(ReportStatus.EXPIRED)
        }
        queue()
    }

    fun record(run: CommandRun) {
        val log = history ?: return
        if (!valid(state.value.until)) return stop(ReportStatus.EXPIRED)
        log.add(run)
        queue()
    }

    fun retry() {
        if (target != null) queue()
    }

    private fun queue() {
        val log = history ?: return
        val destination = target ?: return
        val until = state.value.until
        if (!valid(until)) return stop(ReportStatus.EXPIRED)
        val version = ++revision
        val snapshot = log.toString()
        store.edit().putString("file", destination.toString()).putLong("until", until)
            .putString("data", snapshot).apply()
        _state.value = ReportState(ReportStatus.WRITING, log.count, until)
        writer?.cancel()
        writer = scope.launch {
            // Coalesce bursts. If an earlier provider write is already underway,
            // wait for its close before opening the same document again.
            delay(250)
            val ok = try {
                withContext(Dispatchers.IO) {
                    writeLock.withLock {
                        if (!valid(until)) return@withLock false
                        checkNotNull(app.contentResolver.openOutputStream(destination, "wt")).use {
                            it.write(snapshot.toByteArray(Charsets.UTF_8))
                        }
                        true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false // A provider exception can include a private path.
            }
            if (version == revision) {
                if (!valid(until)) stop(ReportStatus.EXPIRED)
                else _state.value = ReportState(if (ok) ReportStatus.SAVED else ReportStatus.ERROR, log.count, until)
            }
        }
    }

    fun stop() = stop(ReportStatus.OFF)

    private fun stop(status: ReportStatus) {
        revision++
        writer?.cancel()
        expiration?.cancel()
        history = null
        store.edit().clear().apply()
        target?.let { runCatching { app.contentResolver.releasePersistableUriPermission(it, access) } }
        target = null
        _state.value = ReportState(status)
    }

    private fun valid(until: Long) = until - System.currentTimeMillis() in 1..DAY

    private companion object {
        const val DAY = 24 * 60 * 60 * 1_000L
    }
}
