package dev.skyfall.runtime

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import dev.skyfall.access.SkyfallAccessibilityService
import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.AgentAction
import dev.skyfall.core.CommandRun
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.JsonSelfTest
import dev.skyfall.core.LogExport
import dev.skyfall.core.RouterPrompt
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.ScreenSnap
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.core.TranscriptHold
import dev.skyfall.core.VoiceLevel
import dev.skyfall.core.UiNode
import dev.skyfall.core.VisionAnswer
import dev.skyfall.core.VisionFallback
import dev.skyfall.model.HttpVisionFallback
import dev.skyfall.model.LiteRtLmBackend
import dev.skyfall.model.ModelDownloader
import dev.skyfall.model.ModelStatus
import dev.skyfall.R
import dev.skyfall.model.ModelTransfer
import dev.skyfall.prefs.SkyfallPrefs
import dev.skyfall.ui.MainActivity
import dev.skyfall.ui.MicTrampolineActivity
import dev.skyfall.voice.ListeningService
import dev.skyfall.voice.SkyfallVoice
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    /** Exact recognizer text. Empty collapses the pill back to the chip. */
    val transcript: String = "",
    val listening: Boolean = false,
    val level: Float = 0f,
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

    private val _listening = MutableStateFlow(false)
    val listening: StateFlow<Boolean> = _listening

    private val _heard = MutableStateFlow("")
    val heard: StateFlow<String> = _heard

    private val _micPrompt = MutableStateFlow(0)
    val micPrompt: StateFlow<Int> = _micPrompt

    private val _level = MutableStateFlow(0f)
    val voiceLevel: StateFlow<Float> = _level

    /** Latest recognizer string, untrimmed. [transcriptFinalAt] is set only for a final result. */
    private var transcript = ""
    private var transcriptFinalAt: Long? = null
    private var collapseTranscript: Job? = null

    private val main = Handler(Looper.getMainLooper())
    private var resumed = false
    private var micHeld = false
    private var micRequested = false
    private var pendingCommand = false
    private var pendingReturn = false
    private var voiceCommand = false
    private var armActivity: Activity? = null
    private var trampoline: Activity? = null
    private var pillDismissed = false

    private val voice = SkyfallVoice(
        context = app,
        main = main,
        onListening = { active, text -> onRecognizer(active, text) },
        onNotice = { text ->
            _note.value = text
            showOverlay(if (_listening.value) "Listening" else "Speech", text)
        },
        onDictated = { text -> _heard.value = text },
        onCommand = { text ->
            voiceCommand = true
            _heard.value = text
            runUtterance(text, fromVoice = true)
        },
        onIdle = {
            // Keep the microphone service. Stopping it makes the next accessibility
            // button tap bring an activity forward, which flashes the whole screen.
            showIdle()
        },
        onMicDenied = { noteMic() },
        onLevel = { rms ->
            val level = VoiceLevel.fromRms(rms)
            _level.value = level
            if (_listening.value) _overlay.value = _overlay.value.copy(level = level, listening = true)
        },
    )

    private val agent = SkyfallAgent(
        port = DeviceBridge(),
        model = backend,
        vision = DeviceVision(),
        signals = Signals(),
        settle = true,
        maxModelSteps = RoutingConfig.MAX_MODEL_STEPS,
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
        pillDismissed = false
        _overlay.value = OverlayUi(visible = false)
        forceReleaseMic()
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
        pendingCommand = false
        voice.stop()
        if (_busy.value) {
            showOverlay("Stopping", "Cancelled")
        } else {
            stop.set(false)
            showIdle()
        }
    }

    /** Accessibility button. Tap starts continuous listening, and taps again to stop. */
    fun onAccessibilityButton() {
        val wasHidden = pillDismissed
        if (pillDismissed) pillDismissed = false
        if (voice.active || pendingCommand) {
            stopVoice()
            showIdle()
            return
        }
        if (wasHidden) showIdle()
        startCommandVoice()
    }

    /** Hides the pill until the accessibility button is pressed again. */
    fun dismissPill() {
        pillDismissed = true
        requestStop()
        _overlay.value = _overlay.value.copy(visible = false)
    }

    fun stopVoice() {
        pendingCommand = false
        pendingReturn = false
        voice.stop()
    }

    fun startDictation() {
        if (_busy.value) return
        if (voice.active) {
            voice.stop()
            return
        }
        if (!micGranted()) {
            requestMicPrompt()
            return
        }
        if (!holdMic()) return
        voice.startDictation()
    }

    /** Accessibility button, shortcut, or a tap on the status pill. */
    fun startCommandVoice() {
        if (_busy.value || voice.active || pendingCommand) return
        if (!micGranted()) {
            pendingCommand = true
            pendingReturn = !resumed
            requestMicPrompt()
            if (!resumed) launchSelf()
            return
        }
        if (!micHeld) {
            pendingCommand = true
            launchTrampoline()
            return
        }
        voice.startCommand()
    }

    fun onActivityResume(activity: Activity) {
        resumed = true
        if (micGranted()) holdMic()
        if (!pendingCommand || !micGranted()) return
        armActivity = activity
        if (micHeld) {
            finishArm()
            return
        }
        holdMic()
    }

    fun onTrampolineResume(activity: Activity) {
        trampoline = activity
        resumed = true
        if (!micGranted()) {
            finishTrampoline()
            launchSelf()
            return
        }
        if (micHeld) {
            if (pendingCommand) finishArm()
            finishTrampoline()
            return
        }
        if (!holdMic()) finishTrampoline()
    }

    /** ListeningService calls this after startForeground, while the activity is still visible. */
    fun onMicServiceReady() {
        micHeld = true
        micRequested = true
        finishTrampoline()
        if (pendingCommand) finishArm()
    }

    fun onActivityPause() {
        resumed = false
    }

    fun onMicResult(granted: Boolean, activity: Activity?) {
        if (!granted) {
            pendingCommand = false
            pendingReturn = false
            _note.value = app.getString(R.string.mic_required)
            return
        }
        if (pendingCommand) onActivityResume(activity ?: return)
    }

    fun runUtterance(utterance: String, evalId: String? = null, fromVoice: Boolean = false) {
        val text = utterance.trim()
        if (text.isEmpty() || _busy.value) {
            if (fromVoice) finishVoiceCommand()
            return
        }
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
                if (fromVoice) finishVoiceCommand() else showIdle()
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
                    showOverlay("JSON self-test", "${index + 1}/${JsonSelfTest.probes.size} · $backendName", busy = true)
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
        if (voice.active || _listening.value) return
        showOverlay("Idle", if (prefs.useGpu) "GPU" else "CPU")
    }

    private fun onRecognizer(active: Boolean, text: String) {
        _listening.value = active
        if (!active) _level.value = 0f
        val now = System.currentTimeMillis()
        if (active && text.isEmpty()) {
            val stillHeld = transcriptFinalAt != null &&
                TranscriptHold.display(transcript, listening = false, transcriptFinalAt, now).isNotEmpty()
            if (!stillHeld) {
                collapseTranscript?.cancel()
                transcript = ""
                transcriptFinalAt = null
                _heard.value = ""
            }
            showOverlay("Listening", listenHint())
            return
        }
        if (active) {
            collapseTranscript?.cancel()
            transcript = text
            transcriptFinalAt = null
            _heard.value = text
            showOverlay("Listening", listenHint())
            return
        }
        if (text.isEmpty()) return
        transcript = text
        transcriptFinalAt = now
        _heard.value = text
        scheduleTranscriptCollapse(now)
        _overlay.value = _overlay.value.copy(transcript = text, listening = false, level = 0f)
    }

    private fun scheduleTranscriptCollapse(finalAt: Long) {
        collapseTranscript?.cancel()
        collapseTranscript = scope.launch {
            val wait = (finalAt + TranscriptHold.HOLD_MS) - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            if (transcriptFinalAt != finalAt) return@launch
            _overlay.value = _overlay.value.copy(transcript = "")
        }
    }

    private fun shownTranscript(now: Long = System.currentTimeMillis()): String =
        TranscriptHold.display(transcript, _listening.value, transcriptFinalAt, now)

    private fun showOverlay(
        title: String,
        subtitle: String,
        countdownSec: Int? = null,
        busy: Boolean = false,
    ) {
        _overlay.value = OverlayUi(
            visible = service != null && !pillDismissed,
            title = title,
            subtitle = subtitle,
            countdownSec = countdownSec,
            busy = busy,
            transcript = shownTranscript(),
            listening = _listening.value,
            level = if (_listening.value) _level.value else 0f,
        )
    }

    private fun finishVoiceCommand() {
        voiceCommand = false
        if (stop.get()) {
            voice.stop()
            showIdle()
            return
        }
        voice.onCommandFinished()
        if (!voice.active) showIdle()
    }

    private fun listenHint(): String = app.getString(R.string.listen_hint)

    private fun micGranted(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestMicPrompt() {
        _micPrompt.value += 1
    }

    private fun holdMic(): Boolean {
        if (micHeld) return true
        return try {
            ListeningService.start(app)
            micRequested = true
            true
        } catch (error: Throwable) {
            Log.w(TAG, "could not start microphone service", error)
            false
        }
    }

    private fun finishArm() {
        if (!pendingCommand) return
        pendingCommand = false
        voice.startCommand()
        if (pendingReturn && trampoline == null) {
            pendingReturn = false
            armActivity?.moveTaskToBack(true)
        }
        pendingReturn = false
    }

    private fun finishTrampoline() {
        val activity = trampoline ?: return
        trampoline = null
        activity.finish()
        activity.overridePendingTransition(0, 0)
    }

    private fun launchTrampoline() {
        val options = android.app.ActivityOptions.makeCustomAnimation(app, 0, 0)
        app.startActivity(
            Intent(app, MicTrampolineActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
            ),
            options.toBundle(),
        )
    }

    private fun releaseMic() {
        if (voice.active || voiceCommand) return
        if (!micHeld && !micRequested) return
        micHeld = false
        micRequested = false
        runCatching { ListeningService.stop(app) }
    }

    private fun forceReleaseMic() {
        micHeld = false
        micRequested = false
        runCatching { ListeningService.stop(app) }
    }

    private fun launchSelf() {
        app.startActivity(
            Intent(app, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            ),
        )
    }

    private fun noteMic() {
        _note.value = app.getString(R.string.mic_then_pill)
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

        override fun captureScreen(): ScreenSnap = service?.captureScreen() ?: ScreenSnap(emptyList())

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
                showOverlay(
                    "Confirm",
                    action.display(),
                    countdownSec = ((left + 999) / 1000).toInt(),
                    busy = true,
                )
                delay(100)
            }
            return cancelTick.get() == token && !stop.get()
        }

        override fun overlay(title: String, subtitle: String, countdownSec: Int?) {
            showOverlay(title, subtitle, countdownSec, busy = true)
        }
    }

    private companion object {
        const val TAG = "Skyfall"
    }
}
