package dev.skyfall.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.skyfall.R
import dev.skyfall.core.ListenNext
import dev.skyfall.core.SpeechErrors
import dev.skyfall.core.VoiceLoop

/**
 * One recognizer at a time, owned on the main thread. A voice command has
 * its own interruption window. Words spoken there can only stop the command,
 * never become a second command, even if a result arrives after completion.
 */
class SkyfallVoice(
    context: Context,
    private val main: Handler,
    private val onListening: (Boolean, String) -> Unit,
    private val onNotice: (String) -> Unit,
    private val onDictated: (String) -> Unit,
    private val onCommand: (String) -> Unit,
    private val onStop: () -> Unit,
    private val onIdle: () -> Unit,
    private val onMicDenied: () -> Unit,
    private val onLevel: (Float) -> Unit = {},
    private val allowSystemSpeech: () -> Boolean = { false },
    private val onUnresolved: () -> Unit = onStop,
) {
    private val app = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var mode = Mode.IDLE
    private var silenceSince = 0L
    private var onDevice = false
    private var fellBack = false
    private var failures = 0
    private var localRetries = 0
    private var lastLevelMs = 0L
    private var readyForSpeech = false
    private var awaitingFinal = false
    private val restart = Runnable { listen() }
    private val quietTimeout = Runnable {
        if (mode == Mode.COMMAND || mode == Mode.DICTATION) goIdle(null)
    }
    private val noResponse = Runnable {
        // Only a missing response to startup, never ordinary silence.
        if (mode != Mode.IDLE && onDevice && !fellBack) recoverLocal(SpeechErrors.SERVER_DISCONNECTED)
    }

    val active: Boolean get() = mode != Mode.IDLE

    /** A scheduled restart, an allocated recognizer, and RMS callbacks alone do not prove readiness. */
    val interruptReady: Boolean get() = mode == Mode.INTERRUPT && readyForSpeech

    /** Keep waiting through onEndOfSpeech: the recognizer may still be decoding "cancel". */
    val interruptPending: Boolean get() = mode == Mode.INTERRUPT && awaitingFinal

    fun startDictation() = begin(Mode.DICTATION)

    fun startCommand() = begin(Mode.COMMAND)

    fun stop() = goIdle(null)

    fun onCommandFinished() {
        if (mode != Mode.INTERRUPT) return
        mode = Mode.COMMAND
        failures = 0
        localRetries = 0
        resetSilenceBudget()
        onListening(true, "")
        // Let Android release the interrupt recognizer before binding a new command session.
        restartAfter(if (recognizer != null) REBIND_MS else RESTART_MS)
    }

    private fun begin(next: Mode) {
        if (active) return
        fellBack = false
        localRetries = 0
        failures = 0
        lastLevelMs = 0L
        mode = next
        resetSilenceBudget()
        onListening(true, "")
        listen()
    }

    private fun goIdle(notice: String?) {
        val wasActive = active
        mode = Mode.IDLE
        release()
        main.removeCallbacks(quietTimeout)
        onListening(false, "")
        if (wasActive) onIdle()
        if (notice != null) onNotice(notice)
    }

    private fun resetSilenceBudget() {
        silenceSince = SystemClock.elapsedRealtime()
        main.removeCallbacks(quietTimeout)
        main.postDelayed(quietTimeout, VoiceLoop.SILENCE_BUDGET_MS)
    }

    private fun restartAfter(delayMs: Long) {
        release()
        main.postDelayed(restart, delayMs)
    }

    private fun listen() {
        if (!active) return
        val session = createRecognizer()
        if (session == null) {
            goIdle(if (!allowSystemSpeech()) app.getString(R.string.speech_local_unavailable)
                else app.getString(R.string.speech_unavailable))
            return
        }
        recognizer = session
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, app.resources.configuration.locales[0].toLanguageTag())
            if (onDevice) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        if (onDevice && mode != Mode.INTERRUPT) main.postDelayed(noResponse, START_TIMEOUT_MS)
        try {
            session.setRecognitionListener(listener(session))
            session.startListening(intent)
        } catch (_: SecurityException) {
            handleError(SpeechErrors.INSUFFICIENT_PERMISSIONS)
        } catch (_: RuntimeException) {
            if (onDevice && !fellBack && mode != Mode.INTERRUPT) recoverLocal(SpeechErrors.CLIENT)
            else handleError(SpeechErrors.CLIENT)
        }
    }

    // Android may still deliver callbacks after cancel()/destroy(). A shared
    // listener or a single "active" flag can't identify the retired session.
    private fun listener(session: SpeechRecognizer) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (session !== recognizer) return
            main.removeCallbacks(noResponse)
            if (mode == Mode.INTERRUPT) readyForSpeech = true
        }

        override fun onBeginningOfSpeech() {
            if (session !== recognizer) return
            main.removeCallbacks(noResponse)
            if (mode == Mode.INTERRUPT) {
                readyForSpeech = true
                awaitingFinal = true
            }
        }

        override fun onRmsChanged(rmsdB: Float) {
            if (session !== recognizer || mode == Mode.INTERRUPT) return
            val now = SystemClock.uptimeMillis()
            if (now - lastLevelMs >= LEVEL_MS) {
                lastLevelMs = now
                onLevel(rmsdB)
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
            if (session === recognizer) handleError(error)
        }

        override fun onResults(results: Bundle?) {
            if (session === recognizer) deliver(results, final = true)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (session === recognizer) deliver(partialResults, final = false)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun deliver(bundle: Bundle?, final: Boolean) {
        val alternatives = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        if (mode == Mode.INTERRUPT) {
            // Only a cancellation can come from an alternate hypothesis. Neither "yes" nor
            // "confirm" can dispatch anything or shorten the remaining cancellation window.
            if (alternatives.any { VoiceLoop.shouldStop(it.orEmpty(), final, running = true) }) {
                onStop()
                return
            }
            if (!final && alternatives.any { !it.isNullOrBlank() }) {
                readyForSpeech = true
                awaitingFinal = true
            }
        }
        val text = alternatives.firstOrNull().orEmpty()
        if (text.isBlank()) {
            if (final) handleError(SpeechErrors.NO_MATCH)
            return
        }
        main.removeCallbacks(noResponse)
        failures = 0
        if (mode == Mode.COMMAND && VoiceLoop.shouldStop(text, final, running = false)) {
            onStop()
            return
        }
        if (mode == Mode.INTERRUPT) {
            if (final) restartAfter(RESTART_MS)
            return
        }
        if (!final) {
            resetSilenceBudget()
            onListening(true, text)
            return
        }
        main.removeCallbacks(quietTimeout)
        onListening(false, text)
        when (mode) {
            Mode.DICTATION -> {
                mode = Mode.IDLE
                release()
                onDictated(text)
                onIdle()
            }
            Mode.COMMAND -> {
                mode = Mode.INTERRUPT
                restartAfter(RESTART_MS)
                onCommand(text)
            }
            else -> Unit
        }
    }

    private fun handleError(error: Int) {
        val unresolved = interruptPending
        if (error == SpeechErrors.INSUFFICIENT_PERMISSIONS) {
            goIdle(SpeechErrors.plain(error))
            onMicDenied()
            if (unresolved) onUnresolved()
            return
        }
        // After speech begins, even a blank final or ERROR_NO_MATCH can be a lost cancellation.
        // A quiet recognizer timeout without speech still follows the normal retry path below.
        if (unresolved) {
            onUnresolved()
            return
        }
        if (mode != Mode.INTERRUPT && onDevice && !fellBack && SpeechErrors.retryWithDefault(error)) {
            recoverLocal(error)
            return
        }
        if (mode == Mode.DICTATION) {
            goIdle(SpeechErrors.plain(error))
            return
        }
        val silent = VoiceLoop.isSilence(error)
        failures = if (silent) 0 else failures + 1
        val decision = VoiceLoop.onRecognizerError(
            code = error,
            accepting = true,
            silenceSince = if (mode == Mode.INTERRUPT) 0L else silenceSince,
            nowMs = SystemClock.elapsedRealtime(),
            failures = failures,
        )
        when (decision.next) {
            ListenNext.IGNORE -> return
            ListenNext.STOP -> goIdle(decision.notice)
            ListenNext.RETRY -> {
                if (mode != Mode.INTERRUPT) {
                    onListening(true, "")
                    decision.notice?.let(onNotice)
                }
                restartAfter(VoiceLoop.retryDelayMs(failures))
            }
        }
    }

    private fun recoverLocal(error: Int) {
        // A provider can disconnect while switching apps. Retry it once, without
        // replaying an utterance or extending the command's silence deadline.
        if (VoiceLoop.retryLocal(error, localRetries)) {
            localRetries++
            restartAfter(REBIND_MS)
            return
        }
        if (!allowSystemSpeech() && localRetries > 0 && VoiceLoop.retryLocal(error, 0)) {
            goIdle(SpeechErrors.plain(error))
            return
        }
        fallBack()
    }

    private fun fallBack() {
        if (!allowSystemSpeech()) {
            goIdle(app.getString(R.string.speech_local_unavailable))
            return
        }
        fellBack = true
        onNotice(app.getString(R.string.speech_network_notice))
        restartAfter(VoiceLoop.retryDelayMs(1))
    }

    private fun createRecognizer(): SpeechRecognizer? {
        onDevice = false
        if (!fellBack && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
        ) {
            val created = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(app) }.getOrNull()
            if (created != null) {
                onDevice = true
                return created
            }
        }
        if (!allowSystemSpeech() || !SpeechRecognizer.isRecognitionAvailable(app)) return null
        if (!fellBack) {
            if (mode == Mode.INTERRUPT) return null
            fellBack = true
            onNotice(app.getString(R.string.speech_network_notice))
        }
        return runCatching { SpeechRecognizer.createSpeechRecognizer(app) }.getOrNull()
    }

    private fun release() {
        readyForSpeech = false
        awaitingFinal = false
        main.removeCallbacks(noResponse)
        main.removeCallbacks(restart)
        val session = recognizer ?: return
        recognizer = null
        // Destroy after the callback returns. Destroying inside onError can crash the recognizer.
        main.post {
            runCatching { session.cancel() }
            runCatching { session.destroy() }
        }
    }

    private enum class Mode { IDLE, DICTATION, COMMAND, INTERRUPT }

    private companion object {
        const val LEVEL_MS = 50L
        const val START_TIMEOUT_MS = 5_000L
        const val RESTART_MS = 180L
        const val REBIND_MS = 375L
    }
}
