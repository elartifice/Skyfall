package dev.skyfall.runtime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import dev.skyfall.access.SkyfallAccessibilityService
import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.AgentAction
import dev.skyfall.core.CommandRun
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.JsonSelfTest
import dev.skyfall.core.LogExport
import dev.skyfall.core.RouterPrompt
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.core.UiNode
import dev.skyfall.core.VisionAnswer
import dev.skyfall.core.VisionFallback
import dev.skyfall.model.HttpVisionFallback
import dev.skyfall.model.LiteRtLmBackend
import dev.skyfall.model.ModelDownloader
import dev.skyfall.model.ModelStatus
import dev.skyfall.model.ModelTransfer
import dev.skyfall.prefs.SkyfallPrefs
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class OverlayUi(
    val visible: Boolean = false,
    val title: String = "Idle",
    val subtitle: String = "",
    val countdownSec: Int? = null,
    val busy: Boolean = false,
)

class SkyfallRuntime(context: Context) {
    private val app = context.applicationContext
    val prefs = SkyfallPrefs(app)
    val backend = LiteRtLmBackend(app, prefs)
    val modelStatus: StateFlow<ModelStatus> = backend.status
    private val httpVision = HttpVisionFallback(prefs)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val downloader = ModelDownloader(app, prefs, scope, onInstalled = { backend.warm() })
    val modelTransfer: StateFlow<ModelTransfer> = downloader.transfer
    private val stop = AtomicBoolean(false)
    private val cancelTick = AtomicInteger(0)

    @Volatile
    var service: SkyfallAccessibilityService? = null
        private set

    private val _overlay = MutableStateFlow(OverlayUi(visible = false))
    val overlay: StateFlow<OverlayUi> = _overlay

    private val _runs = MutableStateFlow<List<CommandRun>>(emptyList())
    val runs: StateFlow<List<CommandRun>> = _runs

    private val _selfTest = MutableStateFlow<List<dev.skyfall.core.SelfTestResult>>(emptyList())
    val selfTest: StateFlow<List<dev.skyfall.core.SelfTestResult>> = _selfTest

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _note = MutableStateFlow("")
    val note: StateFlow<String> = _note

    private val agent = SkyfallAgent(
        port = DeviceBridge(),
        model = backend,
        vision = DeviceVision(),
        signals = Signals(),
        settle = true,
    )

    fun start() {
        scope.launch(Dispatchers.IO) { backend.warm() }
        downloader.resume()
    }

    fun downloadModel() = downloader.download()

    fun importModel(uri: Uri) = downloader.import(uri)

    fun attachService(connected: SkyfallAccessibilityService) {
        service = connected
        showIdle()
    }

    fun detachService(connected: SkyfallAccessibilityService) {
        if (service === connected) service = null
        _overlay.value = OverlayUi(visible = false)
    }

    fun accessibilityEnabled(): Boolean {
        val expected = ComponentName(app, SkyfallAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
        return enabled?.split(':')?.any { it.equals(expected, ignoreCase = true) } == true
    }

    fun openAccessibilitySettings() {
        app.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun setGpu(enabled: Boolean) {
        if (prefs.useGpu == enabled) return
        prefs.useGpu = enabled
        scope.launch(Dispatchers.IO) { backend.reload() }
    }

    fun requestStop() {
        stop.set(true)
        cancelTick.incrementAndGet()
        _overlay.value = _overlay.value.copy(title = "Stopping", countdownSec = null, subtitle = "Cancelled")
    }

    fun runUtterance(utterance: String, evalId: String? = null) {
        val text = utterance.trim()
        if (text.isEmpty() || _busy.value) return
        scope.launch {
            _busy.value = true
            stop.set(false)
            try {
                val steps = if (service == null) {
                    listOf(unavailable(text))
                } else {
                    agent.run(text)
                }
                val pass = evalId?.let { StandardEval.judge(it, steps) }
                _runs.value = listOf(
                    CommandRun(
                        id = evalId ?: "adhoc",
                        utterance = text,
                        steps = steps,
                        pass = pass,
                        atEpochMs = System.currentTimeMillis(),
                    ),
                ) + _runs.value
            } finally {
                _busy.value = false
                stop.set(false)
                showIdle()
            }
        }
    }

    fun runBenchmark() {
        if (_busy.value) return
        scope.launch {
            for (command in StandardEval.commands) {
                if (stop.get()) break
                runAndWait(command.utterance, command.id)
            }
        }
    }

    fun runSelfTest() {
        if (_busy.value) return
        scope.launch {
            _busy.value = true
            stop.set(false)
            val backendName = if (prefs.useGpu) "GPU" else "CPU"
            val results = ArrayList<dev.skyfall.core.SelfTestResult>()
            try {
                for ((index, probe) in JsonSelfTest.probes.withIndex()) {
                    if (stop.get()) break
                    _overlay.value = OverlayUi(true, "JSON self-test", "${index + 1}/${JsonSelfTest.probes.size} · $backendName", null, true)
                    val response = withContext(Dispatchers.IO) {
                        backend.complete(RouterPrompt.system, probe.prompt)
                    }
                    results += JsonSelfTest.grade(probe, response, backendName)
                    _selfTest.value = results.toList()
                }
            } finally {
                _busy.value = false
                stop.set(false)
                showIdle()
            }
        }
    }

    fun exportLog(): String {
        val json = LogExport.toJson(_runs.value.asReversed(), _selfTest.value, if (prefs.useGpu) "GPU" else "CPU")
        val file = File(app.getExternalFilesDir(null) ?: app.filesDir, "benchmark/last-run.json")
        file.parentFile?.mkdirs()
        file.writeText(json)
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("skyfall-benchmark", json))
        _note.value = "Copied. Wrote ${file.absolutePath}"
        return json
    }

    private suspend fun runAndWait(utterance: String, evalId: String) {
        _busy.value = true
        stop.set(false)
        try {
            val steps = if (service == null) listOf(unavailable(utterance)) else agent.run(utterance)
            _runs.value = listOf(
                CommandRun(evalId, utterance, steps, StandardEval.judge(evalId, steps), System.currentTimeMillis()),
            ) + _runs.value
        } finally {
            _busy.value = false
            showIdle()
        }
        delay(400)
    }

    private fun showIdle() {
        _overlay.value = OverlayUi(
            visible = service != null,
            title = "Idle",
            subtitle = if (prefs.useGpu) "GPU" else "CPU",
            countdownSec = null,
            busy = false,
        )
    }

    private fun unavailable(command: String) = StepLog(
        command = command,
        step = 1,
        path = "fast-path",
        action = "none",
        tool = "",
        args = emptyMap(),
        ttftMs = 0,
        totalMs = 0,
        executed = false,
        pass = false,
        detail = "Turn on the Skyfall accessibility service",
    )

    private inner class DeviceBridge : DevicePort {
        override fun captureTree(): List<UiNode> = service?.captureTree().orEmpty()

        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            val current = service ?: return ExecResult(false, "Turn on the Skyfall accessibility service")
            return current.perform(action, nodes)
        }
    }

    private inner class DeviceVision : VisionFallback {
        override val configured: Boolean
            get() = prefs.vlmApiKey.isNotBlank()

        override suspend fun ask(question: String, uiTree: String): VisionAnswer {
            val current = service ?: return VisionAnswer("", 0, "accessibility service is off")
            val started = System.nanoTime()
            val jpeg = current.captureJpeg()
            if (jpeg == null || jpeg.isEmpty()) {
                return VisionAnswer("", (System.nanoTime() - started) / 1_000_000L, "screenshot unavailable")
            }
            val answer = httpVision.ask(jpeg, question, uiTree)
            return answer.copy(totalMs = (System.nanoTime() - started) / 1_000_000L)
        }
    }

    private inner class Signals : dev.skyfall.core.RunSignals {
        override fun stopped(): Boolean = stop.get()

        override suspend fun confirm(action: AgentAction): Boolean {
            val token = cancelTick.get()
            val deadline = System.currentTimeMillis() + dev.skyfall.core.WriteActionSafeguard.HOLD_MS
            while (true) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                if (cancelTick.get() != token || stop.get()) return false
                _overlay.value = OverlayUi(
                    visible = true,
                    title = "Confirm",
                    subtitle = action.display(),
                    countdownSec = ((left + 999) / 1000).toInt(),
                    busy = true,
                )
                delay(100)
            }
            return cancelTick.get() == token && !stop.get()
        }

        override fun overlay(title: String, subtitle: String, countdownSec: Int?) {
            _overlay.value = OverlayUi(true, title, subtitle, countdownSec, busy = true)
        }
    }

}
