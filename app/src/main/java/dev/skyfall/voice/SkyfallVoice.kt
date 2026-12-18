package dev.skyfall.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import dev.skyfall.core.SpeechErrors
import dev.skyfall.core.VoiceLoop
import java.util.Locale

/**
 * One recognizer for the pill, the accessibility button, and the text field.
 *
 * On-device recognition is tried first on API 31+. It can open the microphone
 * and then never deliver words when the offline language pack is missing, so
 * the first failure, or a few seconds with no transcript, falls back to the
 * default [SpeechRecognizer]. This class does not open an AudioRecord; the
 * recognizer is the only capture.
 *
 * Command mode keeps listening until "stop" / "para", [stop], or 30 seconds of silence.
 * A recognizer error ends one session, not the conversation: [VoiceLoop.afterError]
 * decides whether to listen again, and every new session starts after a short
 * pause so the one before it has let go of the microphone.
 */
class SkyfallVoice(
    context: Context,
    private val main: Handler,
    private val onListening: (Boolean, String) -> Unit,
    private val onNotice: (String) -> Unit,
    private val onDictated: (String) -> Unit,
    private val onCommand: (String) -> Unit,
    private val onIdle: () -> Unit,
    private val onMicDenied: () -> Unit,
    private val onLevel: (Float) -> Unit = {},
) {
    private val app = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var mode = Mode.IDLE
    private var silenceSince = 0L
    private var onDevice = false
    private var fellBack = false
    private var gotWords = false
    /** Errors in a row with no words in between. */
    private var failures = 0
    private var lastRmsLogMs = 0L
    private var lastLevelMs = 0L

    val active: Boolean get() = mode != Mode.IDLE

    fun startDictation() = begin(Mode.DICTATION)

    fun startCommand() = begin(Mode.COMMAND)

    fun stop() = goIdle(null)

    /** Called after a voice command finishes. Command mode listens again. */
    fun onCommandFinished() {
        if (mode != Mode.COMMAND) return
        onMain {
            if (mode != Mode.COMMAND) return@onMain
            onListening(true, "")
            listen(forceDefault = fellBack)
        }
    }

    private fun begin(next: Mode) {
        fellBack = false
        gotWords = false
        failures = 0
        silenceSince = 0L
        lastRmsLogMs = 0L
        lastLevelMs = 0L
        mode = next
        onListening(true, "")
        onMain { if (mode == next) listen(forceDefault = false) }
    }

    private fun goIdle(notice: String?) {
        val wasActive = mode != Mode.IDLE
        mode = Mode.IDLE
        silenceSince = 0L
        release()
        onListening(false, "")
        if (wasActive) onIdle()
        if (notice != null) onNotice(notice)
    }

    private fun listen(forceDefault: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { listen(forceDefault) }
            return
        }
        if (mode == Mode.IDLE) return
        cancelFallback()
        releaseRecognizer()
        val session = createRecognizer(forceDefault)
        if (session == null) {
            goIdle(SpeechErrors.plain(SpeechErrors.CLIENT))
            return
        }
        recognizer = session
        session.setRecognitionListener(listener)
        val tag = Locale.getDefault().toLanguageTag()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
            if (onDevice) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        val started = runCatching { session.startListening(intent) }
        if (started.isFailure) {
            Log.w(TAG, "startListening failed onDevice=$onDevice", started.exceptionOrNull())
            if (onDevice && !fellBack) {
                fallBack("On-device speech did not start.")
            } else {
                goIdle("The speech recognizer did not start.")
            }
            return
        }
        Log.i(TAG, "startListening onDevice=$onDevice locale=$tag")
        if (onDevice) scheduleSilentFallback()
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            onMain {
                Log.i(TAG, "onReadyForSpeech onDevice=$onDevice")
                if (onDevice) scheduleSilentFallback()
            }
        }

        override fun onBeginningOfSpeech() {
            onMain {
                Log.i(TAG, "onBeginningOfSpeech onDevice=$onDevice")
                silenceSince = 0L
            }
        }

        override fun onRmsChanged(rmsdB: Float) {
            onMain {
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastLevelMs >= LEVEL_MS) {
                    lastLevelMs = now
                    onLevel(rmsdB)
                }
                if (now - lastRmsLogMs >= RMS_LOG_MS) {
                    lastRmsLogMs = now
                    Log.i(TAG, "onRmsChanged $rmsdB onDevice=$onDevice")
                }
            }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            onMain { Log.i(TAG, "onEndOfSpeech onDevice=$onDevice") }
        }

        override fun onError(error: Int) {
            onMain { handleError(error) }
        }

        override fun onResults(results: Bundle?) {
            onMain { deliver(results, final = true) }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            onMain { deliver(partialResults, final = false) }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {
            onMain { Log.i(TAG, "onEvent $eventType") }
        }
    }

    private fun deliver(bundle: Bundle?, final: Boolean) {
        if (mode == Mode.IDLE) return
        val text = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        Log.i(TAG, "onResults final=$final onDevice=$onDevice text=${text.take(80)}")
        if (text.isBlank()) {
            if (final) handleError(SpeechErrors.NO_MATCH)
            return
        }
        gotWords = true
        failures = 0
        cancelFallback()
        silenceSince = 0L
        if (!final) {
            onListening(true, text)
            return
        }
        if (VoiceLoop.isStop(text)) {
            goIdle(null)
            return
        }
        when (mode) {
            Mode.DICTATION -> {
                mode = Mode.IDLE
                release()
                onListening(false, text)
                onDictated(text)
                onIdle()
            }
            Mode.COMMAND -> {
                release()
                onListening(false, text)
                onCommand(text)
            }
            Mode.IDLE -> Unit
        }
    }

    private fun handleError(error: Int) {
        if (mode == Mode.IDLE) return
        val plain = SpeechErrors.plain(error)
        Log.w(TAG, "onError code=$error onDevice=$onDevice fellBack=$fellBack $plain")
        cancelFallback()
        if (error == SpeechErrors.INSUFFICIENT_PERMISSIONS) {
            mode = Mode.IDLE
            release()
            onListening(false, "")
            onMicDenied()
            onNotice(plain)
            onIdle()
            return
        }
        // On-device speech that has not produced a word yet may be missing its language
        // pack. Once it has, an error is an ordinary error and it keeps the job.
        if (onDevice && !fellBack && !gotWords && SpeechErrors.retryWithDefault(error)) {
            fallBack(plain)
            return
        }
        if (mode != Mode.COMMAND) {
            goIdle(plain)
            return
        }
        if (VoiceLoop.isSilence(error)) {
            val now = System.currentTimeMillis()
            if (silenceSince == 0L) silenceSince = now
            if (VoiceLoop.silenceExceeded(silenceSince, now)) {
                goIdle("Stopped after 30 seconds of silence.")
                return
            }
            onNotice(plain)
        } else {
            failures++
        }
        when (val next = VoiceLoop.afterError(error, failures)) {
            is VoiceLoop.Next.Listen -> {
                releaseRecognizer()
                relisten(next.delayMs)
            }
            VoiceLoop.Next.Stop -> goIdle(plain)
        }
    }

    private fun relisten(delayMs: Long) {
        main.removeCallbacks(relistenRunnable)
        main.postDelayed(relistenRunnable, delayMs)
    }

    private val relistenRunnable = Runnable {
        if (mode != Mode.IDLE) listen(forceDefault = fellBack)
    }

    private fun fallBack(reason: String) {
        if (fellBack || mode == Mode.IDLE) return
        fellBack = true
        onDevice = false
        Log.w(TAG, "falling back to the default recognizer: $reason")
        onNotice("$reason Trying the default recognizer.")
        releaseRecognizer()
        relisten(VoiceLoop.RELISTEN_MS)
    }

    private fun scheduleSilentFallback() {
        if (!onDevice || fellBack || mode == Mode.IDLE || gotWords) return
        cancelFallback()
        main.postDelayed(fallbackRunnable, SILENT_FALLBACK_MS)
    }

    private val fallbackRunnable = Runnable {
        if (mode == Mode.IDLE || !onDevice || fellBack || gotWords) return@Runnable
        Log.w(TAG, "on-device recognizer produced no transcript")
        fallBack("On-device speech returned no words.")
    }

    private fun createRecognizer(forceDefault: Boolean): SpeechRecognizer? {
        onDevice = false
        if (!forceDefault &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
        ) {
            val created = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(app) }.getOrNull()
            if (created != null) {
                onDevice = true
                Log.i(TAG, "using on-device recognizer")
                return created
            }
            Log.w(TAG, "on-device recognizer was not created")
        }
        if (!SpeechRecognizer.isRecognitionAvailable(app)) {
            Log.w(TAG, "default speech recognizer is not available")
            return null
        }
        Log.i(TAG, "using default recognizer")
        return runCatching { SpeechRecognizer.createSpeechRecognizer(app) }.getOrNull()
    }

    private fun release() {
        cancelFallback()
        main.removeCallbacks(relistenRunnable)
        releaseRecognizer()
    }

    private fun releaseRecognizer() {
        val session = recognizer ?: return
        recognizer = null
        // Destroy after the callback returns. Destroying inside onError can crash the recognizer.
        main.post {
            runCatching { session.cancel() }
            runCatching { session.destroy() }
        }
    }

    private fun cancelFallback() {
        main.removeCallbacks(fallbackRunnable)
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private enum class Mode { IDLE, DICTATION, COMMAND }

    private companion object {
        const val TAG = "Skyfall"
        const val RMS_LOG_MS = 500L
        const val LEVEL_MS = 50L
        const val SILENT_FALLBACK_MS = 4_000L
    }
}
