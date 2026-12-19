package dev.skyfall.runtime

import dev.skyfall.access.react
import dev.skyfall.core.MessageReaction
import dev.skyfall.access.DeviceContacts
import dev.skyfall.core.SpokenContacts
import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import dev.skyfall.access.OverlayPill
import dev.skyfall.access.SkyfallAccessibilityService
import dev.skyfall.access.WifiStatus
import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.AdviceDecision
import dev.skyfall.core.CommandKind
import dev.skyfall.core.Engine
import dev.skyfall.core.RunRecorder
import dev.skyfall.core.StopCause
import dev.skyfall.core.AgentAction
import dev.skyfall.core.CancelWindow
import dev.skyfall.core.CommandRun
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.Failure
import dev.skyfall.core.LogExport
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.ScreenSnap
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.core.StepPhrase
import dev.skyfall.core.TranscriptHold
import dev.skyfall.core.VoiceLevel
import dev.skyfall.core.UiNode
import dev.skyfall.core.VisionAnswer
import dev.skyfall.core.VisionFallback
import dev.skyfall.model.HttpVisionFallback
import dev.skyfall.model.AndyBackend
import dev.skyfall.model.ModelDownloader
import dev.skyfall.model.ModelStatus
import dev.skyfall.R
import dev.skyfall.model.ModelTransfer
import dev.skyfall.prefs.SkyfallPrefs
import dev.skyfall.ui.MainActivity
import dev.skyfall.ui.MicTrampolineActivity
import dev.skyfall.voice.ListeningService
import dev.skyfall.voice.SkyfallVoice
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
data class OverlayUi(
    val visible: Boolean = false,
    val title: String = "Idle",
    val subtitle: String = "",
    val countdownSec: Int? = null,
    val voiceCancel: Boolean = false,
    val busy: Boolean = false,
    /** Exact recognizer text. Empty collapses the pill back to the chip. */
    val transcript: String = "",
    val listening: Boolean = false,
    val level: Float = 0f,
    val route: String? = null,
)

class SkyfallRuntime(context: Context) {
    private val app = context.applicationContext
    private val power = app.getSystemService(PowerManager::class.java)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    val prefs = SkyfallPrefs(app)
    val backend = AndyBackend(app)
    val modelStatus: StateFlow<ModelStatus> = backend.status
    private val httpVision = HttpVisionFallback(app, prefs)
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

    private val buildNumber by lazy { app.packageManager.getPackageInfo(app.packageName, 0).longVersionCode }
    private var recorder: RunRecorder? = null
    val reports = TestReports(app)
    private val _runs = MutableStateFlow<List<CommandRun>>(emptyList())
    val runs: StateFlow<List<CommandRun>> = _runs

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
    private var feedback: Job? = null

    private val main = Handler(Looper.getMainLooper())
    private var resumed = false
    private var micHeld = false
    private var micRequested = false
    private var pendingCommand = false
    private var pendingDictation = false
    private var pendingReturn = false
    private var voiceCommand = false
    private var armActivity: Activity? = null
    private var trampoline: Activity? = null
    private var pillDismissed = false

    private val voice = SkyfallVoice(
        context = app,
        main = main,
        allowSystemSpeech = { prefs.allowSystemSpeech },
        onListening = { active, text -> onRecognizer(active, text) },
        onNotice = { text ->
            _note.value = text
            if (!_busy.value && feedback == null) {
                showOverlay(if (_listening.value) "Listening" else "Speech", text)
            }
        },
        onDictated = { text -> _heard.value = text },
        onCommand = { text ->
            voiceCommand = true
            _heard.value = text
            runUtterance(text, fromVoice = true)
        },
        onStop = { stopBecause(StopCause.SPOKEN_CANCEL) },
        onUnresolved = { stopBecause(StopCause.UNCLEAR_SPEECH) },
        onIdle = {
            forceReleaseMic()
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

    init {
        // SkyfallApp owns one runtime for the process. A quick unlock must never resume a session.
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) stopForLock()
            }
        }, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    private fun stopForLock() {
        collapseTranscript?.cancel()
        transcript = ""
        transcriptFinalAt = null
        _heard.value = ""
        voiceCommand = false
        stopBecause(StopCause.SCREEN_LOCKED)
    }

    // Permission and recognizer callbacks can arrive before the screen-off broadcast.
    private fun requireUnlocked(): Boolean {
        if (power.isInteractive && !keyguard.isKeyguardLocked && !keyguard.isDeviceLocked) return true
        stopForLock()
        return false
    }

    private fun commandStopped() = stop.get() || !requireUnlocked()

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
        if (service !== connected) return
        service = null
        stopBecause(StopCause.DISCONNECTED)
        pillDismissed = false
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

    fun requestStop() = stopBecause(StopCause.BUTTON)

    private fun stopBecause(cause: StopCause) {
        recorder?.let { if (it.stopCause == null) it.stopCause = cause }
        stop.set(true)
        if (_busy.value) {
            backend.cancel()
            httpVision.cancel()
        }
        clearFeedback()
        cancelTick.incrementAndGet()
        pendingCommand = false
        pendingDictation = false
        pendingReturn = false
        armActivity = null
        voice.stop()
        finishTrampoline()
        forceReleaseMic()
        if (_busy.value) {
            showOverlay("Stopping", app.getString(R.string.step_cancelled))
        } else {
            stop.set(false)
            showIdle()
        }
    }

    /** Accessibility button. Tap starts continuous listening, and taps again to stop. */
    fun onAccessibilityButton() {
        val wasHidden = pillDismissed
        if (pillDismissed) pillDismissed = false
        if (_busy.value || voice.active || pendingCommand || pendingDictation) {
            requestStop()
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

    fun stopVoice() = requestStop()

    fun setSystemSpeechAllowed(allowed: Boolean) {
        if (voice.active || pendingCommand || pendingDictation) requestStop()
        prefs.allowSystemSpeech = allowed
    }

    fun startDictation() {
        if (!requireUnlocked() || _busy.value) return
        clearFeedback()
        if (voice.active || pendingCommand || pendingDictation) {
            requestStop()
            return
        }
        if (!micGranted()) {
            requestMicPrompt()
            return
        }
        pendingDictation = true
        holdMic()
    }

    /** Accessibility button, shortcut, or a tap on the status pill. */
    fun startCommandVoice() {
        if (!requireUnlocked() || _busy.value || voice.active || pendingCommand || pendingDictation) return
        clearFeedback()
        if (!micGranted()) {
            pendingCommand = true
            pendingReturn = !resumed
            requestMicPrompt()
            if (!resumed) launchSelf()
            return
        }
        pendingCommand = true
        if (resumed) holdMic() else launchTrampoline()
    }

    fun onActivityResume(activity: Activity) {
        resumed = true
        if (!pendingCommand || !requireUnlocked() || !micGranted()) return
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
        if (!requireUnlocked()) return
        if (!pendingCommand) {
            finishTrampoline()
            return
        }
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
        micRequested = false
        if (!requireUnlocked()) return
        finishTrampoline()
        when {
            pendingCommand -> finishArm()
            pendingDictation -> {
                pendingDictation = false
                voice.startDictation()
            }
            !voice.active -> forceReleaseMic() // Stop raced foreground-service startup.
        }
    }

    fun onMicServiceFailed() {
        micHeld = false
        micRequested = false
        finishTrampoline()
        if (pendingCommand || pendingDictation || voice.active) {
            requestStop()
            _note.value = app.getString(R.string.mic_start_failed)
            if (!_busy.value) showOverlay("Speech", _note.value)
        }
    }

    fun onActivityPause() {
        resumed = false
    }

    fun onMicResult(granted: Boolean, activity: Activity?) {
        if (!requireUnlocked()) return
        if (!granted) {
            pendingCommand = false
            pendingReturn = false
            _note.value = app.getString(R.string.mic_required)
            return
        }
        if (pendingCommand) onActivityResume(activity ?: return)
    }

    fun runUtterance(utterance: String, evalId: String? = null, fromVoice: Boolean = false) {
        val token = cancelTick.get()
        val text = utterance.trim()
        if (text.isEmpty() || _busy.value) {
            if (fromVoice) finishVoiceCommand()
            return
        }
        scope.launch {
            if (token != cancelTick.get() || !requireUnlocked()) return@launch
            clearFeedback()
            if (!fromVoice && (voice.active || pendingCommand || pendingDictation)) requestStop()
            _busy.value = true
            stop.set(false)
            val started = SystemClock.elapsedRealtime()
            val trace = RunRecorder(buildNumber, android.os.Build.VERSION.SDK_INT, fromVoice)
            recorder = trace
            showOverlay("Fast path", "", busy = true)
            var result: StepLog? = null
            try {
                val steps = try {
                    if (service == null) {
                        listOf(failure(text, app.getString(R.string.command_needs_access), Failure.ACCESSIBILITY_OFF))
                    } else {
                        agent.run(utterance).map(::explainModelStatus).ifEmpty {
                            if (commandStopped()) listOf(failure(text, "cancelled", Failure.CANCELLED))
                            else listOf(failure(text, app.getString(R.string.command_interrupted)))
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Platform failures can include private screen text. Show only a safe explanation.
                    listOf(failure(text, app.getString(R.string.command_interrupted)))
                }
                val pass = evalId?.let { StandardEval.judge(it, steps) }
                result = steps.lastOrNull()
                if (trace.kind == CommandKind.OTHER) {
                    trace.kind = when (result?.tool) {
                        "openApp" -> CommandKind.OPEN_APP
                        "tap" -> CommandKind.TAP
                        "type" -> CommandKind.TYPE
                        else -> CommandKind.OTHER
                    }
                }
                val run = CommandRun(
                    id = evalId ?: "adhoc", utterance = text, steps = steps, pass = pass,
                    atEpochMs = System.currentTimeMillis(),
                    trace = trace.finish(SystemClock.elapsedRealtime() - started),
                )
                _runs.value = listOf(run) + _runs.value.take(MAX_RUNS - 1)
                reports.record(run)
            } finally {
                val cancelled = commandStopped()
                _busy.value = false
                if (fromVoice) finishVoiceCommand() else showIdle()
                stop.set(false)
                if (result != null && (!cancelled || result.detail == "cancelled" && requireUnlocked())) {
                    showFeedback(result, SystemClock.elapsedRealtime() - started)
                }
                recorder = null
            }
        }
    }

    fun exportLog(): String {
        val json = LogExport.toJson(_runs.value.asReversed(), emptyList(), "CPU")
        val clip = ClipData.newPlainText("Skyfall diagnostics", json)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(clip)
        _note.value = app.getString(R.string.diagnostics_copied)
        return json
    }

    private fun showIdle() {
        if (_busy.value || voice.active || _listening.value) return
        clearFeedback()
        showOverlay("Idle", "CPU")
    }

    private fun clearFeedback() {
        feedback?.cancel()
        feedback = null
    }

    private fun explainModelStatus(step: StepLog): StepLog {
        if (step.executed || !step.detail.equals("model not ready", ignoreCase = true)) return step
        val message = when (modelStatus.value.phase) {
            ModelStatus.Phase.MISSING -> R.string.command_needs_model
            ModelStatus.Phase.FAILED -> R.string.command_model_failed
            ModelStatus.Phase.WARMING, ModelStatus.Phase.READY -> R.string.command_model_starting
        }
        return step.copy(detail = app.getString(message))
    }

    /** Keep the result visible in the current app while listening for the next command. */
    private fun showFeedback(step: StepLog, elapsedMs: Long) {
        val answer = step.executed && step.tool == "answer"
        val cancelled = !step.executed && step.detail == "cancelled"
        val title = when {
            cancelled -> app.getString(R.string.step_cancelled)
            !step.executed -> app.getString(R.string.step_failed)
            answer -> app.getString(R.string.pill_answer)
            else -> app.getString(R.string.step_done) + " · " + StepPhrase.duration(elapsedMs)
        }
        val detail = when {
            cancelled -> ""
            answer -> step.args["text"].orEmpty().ifBlank { step.detail }
            step.forReview -> step.detail
            !step.executed -> step.detail
            else -> ""
        }
        showOverlay(title, detail.take(320), receipt = true)
        feedback = scope.launch {
            delay(when {
                cancelled -> 1_800L
                answer -> 10_000L
                step.forReview -> 5_000L
                !step.executed -> 4_000L
                else -> 1_500L
            })
            feedback = null
            if (_listening.value) showOverlay("Listening", listenHint()) else showIdle()
        }
    }

    private fun onRecognizer(active: Boolean, text: String) {
        // The empty idle callback also runs inside voice.stop().
        if ((active || text.isNotEmpty()) && !requireUnlocked()) return
        _listening.value = active
        if (!active) _level.value = 0f
        val now = System.currentTimeMillis()
        if (active && text.isEmpty()) {
            if (feedback != null) return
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
            clearFeedback()
            collapseTranscript?.cancel()
            transcript = text
            transcriptFinalAt = null
            _heard.value = text
            showOverlay("Listening", listenHint())
            return
        }
        if (text.isEmpty()) return
        clearFeedback()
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
        receipt: Boolean = false,
    ) {
        _overlay.value = OverlayUi(
            route = if (busy || receipt) recorder?.badge else null,
            visible = service != null && !pillDismissed,
            title = title,
            subtitle = subtitle,
            countdownSec = countdownSec,
            busy = busy,
            // The action preview already contains the relevant words. Avoid
            // repeating them above the countdown or a cancellation receipt.
            transcript = if (countdownSec != null || title == app.getString(R.string.step_cancelled)) "" else shownTranscript(),
            voiceCancel = countdownSec != null && voiceCommand && voice.interruptReady,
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
        if (micHeld || micRequested) return true
        return try {
            ListeningService.start(app)
            micRequested = true
            true
        } catch (error: Throwable) {
            Log.w(TAG, "could not start microphone service", error)
            onMicServiceFailed()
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
        armActivity = null
    }

    private fun finishTrampoline() {
        val activity = trampoline ?: return
        trampoline = null
        resumed = false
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

    private fun forceReleaseMic() {
        if (!micHeld && !micRequested) return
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

    private fun failure(command: String, reason: String, code: Failure = Failure.ACTION_FAILED) = StepLog(
        failure = code,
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
        detail = reason,
    )

    private inner class DeviceBridge : DevicePort {
        override suspend fun react(target: MessageReaction.Target): ExecResult {
            val active = service ?: return ExecResult(false, "Accessibility disconnected")
            return active.react(target) { service !== active || commandStopped() }
        }

        private fun contacts() = service?.let { active ->
            DeviceContacts(active) { service !== active || stop.get() }
        }

        override suspend fun findContacts(spoken: String) = contacts()?.candidates(spoken).also {
            recorder?.contacts(spoken, it?.size)
        }

        override suspend fun findOpenContacts(spoken: String) = contacts()?.openingCandidates(spoken).also {
            recorder?.contacts(spoken, it?.size)
        }

        override suspend fun currentContact(person: SpokenContacts.Person) =
            !commandStopped() && contacts()?.isCurrent(person) == true

        override suspend fun openProfile(person: SpokenContacts.Person) =
            (!commandStopped() && contacts()?.openWhatsApp(person) == true).also { recorder?.profileOpened = it }

        override fun wifiAnswer(nodes: List<UiNode>) = WifiStatus.answer(app, nodes)

        override fun captureTree(): List<UiNode> = captureScreen().nodes

        override fun captureScreen(): ScreenSnap {
            val current = if (commandStopped()) null else service?.captureScreen()
            val snap = current ?: ScreenSnap(emptyList(), dev.skyfall.core.ScreenHeader(windowUnavailable = true))
            recorder?.observe(snap)
            return snap
        }

        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            val current = service ?: return ExecResult(false, "Turn on the Skyfall accessibility service")
            if (commandStopped()) return ExecResult(false, "stopped")
            return current.perform(action, nodes)
        }
    }

    private inner class DeviceVision : VisionFallback {
        override val configured: Boolean
            get() = prefs.vlmApiKey.isNotBlank()
        override val navigationAdvice: Boolean
            get() = prefs.navigationAdvice

        override suspend fun ask(question: String, uiTree: String): VisionAnswer {
            val current = service ?: return VisionAnswer("", 0, "Accessibility service is off.", Failure.ACCESSIBILITY_OFF)
            val provider = prefs.vlmProvider
            val base = prefs.vlmBaseUrl
            val key = prefs.vlmApiKey
            val model = prefs.resolvedModel()
            val advice = navigationAdvice
            val started = System.nanoTime()
            if (commandStopped()) return VisionAnswer("", 0, "stopped", Failure.CANCELLED)
            val active = recorder
            active?.screenshotRequested = true
            val jpeg = try {
                current.captureJpeg()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                null
            }
            if (commandStopped() || current !== service || provider != prefs.vlmProvider ||
                base != prefs.vlmBaseUrl || advice != navigationAdvice ||
                key != prefs.vlmApiKey || model != prefs.resolvedModel()
            ) return VisionAnswer("", 0, "stopped", Failure.CANCELLED)
            if (jpeg == null || jpeg.isEmpty()) {
                return VisionAnswer("", (System.nanoTime() - started) / 1_000_000L,
                    "Skyfall couldn't capture this window. No screenshot was sent.", Failure.SCREENSHOT_UNAVAILABLE)
            }
            val answer = httpVision.ask(jpeg, question) {
                main.post {
                    if (active != null && recorder === active && !stop.get()) {
                        active.requestStarted = true
                        active.engine(if (provider == SkyfallPrefs.PROVIDER_GEMINI) Engine.GEMINI else Engine.CLOUD)
                        _overlay.value = _overlay.value.copy(route = active.badge)
                    }
                }
            }
            if (commandStopped()) return VisionAnswer("", 0, "stopped", Failure.CANCELLED)
            return answer.copy(totalMs = (System.nanoTime() - started) / 1_000_000L)
        }
    }

    private inner class Signals : dev.skyfall.core.RunSignals {
        override fun stopped(): Boolean = commandStopped()

        override fun position(index: Int) {
            recorder?.position = index.takeIf { it in 1..99 }
        }

        override fun intent(kind: CommandKind) {
            recorder?.kind = kind
        }

        override fun localSelection(nodes: Int, candidates: Int) {
            recorder?.let {
                it.engine(Engine.LOCAL)
                it.localNodes = nodes
                it.candidates = candidates
            }
        }

        override fun advice(reason: AdviceDecision) {
            recorder?.advice = reason
        }

        override suspend fun confirm(action: AgentAction): Boolean {
            val token = cancelTick.get()
            val preview = _overlay.value.subtitle.ifBlank { action.display() }
            val window = CancelWindow(voiceCommand)
            while (true) {
                if (cancelTick.get() != token || stopped()) return false
                if (service == null || pillDismissed || !OverlayPill.canCancel()) {
                    recorder?.stopCause = StopCause.NO_OVERLAY
                    return false
                }
                if (voiceCommand && !voice.active) {
                    recorder?.stopCause = StopCause.MIC_UNAVAILABLE
                    return false
                }
                val phase = window.tick(
                    SystemClock.uptimeMillis(),
                    ready = !voiceCommand || voice.interruptReady,
                    pendingSpeech = voiceCommand && voice.interruptPending,
                )
                val title = when (phase) {
                    CancelWindow.Phase.ABORT -> {
                        recorder?.stopCause = StopCause.MIC_TIMEOUT
                        return false
                    }
                    CancelWindow.Phase.RUN -> return true
                    CancelWindow.Phase.PREPARING -> app.getString(R.string.pill_preparing)
                    CancelWindow.Phase.RESOLVING ->
                        if (voice.interruptPending) app.getString(R.string.pill_listening) else "Countdown"
                    CancelWindow.Phase.COUNTING -> "Countdown"
                }
                showOverlay(title, preview, countdownSec = window.secondsLeft.coerceAtLeast(1), busy = true)
                delay(50)
            }
        }

        override fun overlay(title: String, subtitle: String, countdownSec: Int?) {
            if (title == "Fast path") recorder?.engine(Engine.FAST)
            if (!stopped()) showOverlay(title, subtitle, countdownSec, busy = true)
        }
    }

    private companion object {
        const val TAG = "Skyfall"
        const val MAX_RUNS = 50
    }
}
