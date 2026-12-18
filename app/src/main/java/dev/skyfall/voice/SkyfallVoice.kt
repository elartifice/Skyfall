package dev.skyfall.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.skyfall.core.VoiceLoop
import java.util.Locale

/**
 * One recognizer for the pill, the accessibility button, and the text field.
 * On-device recognition is preferred on API 31+; otherwise the platform default.
 * The device locale picks Spanish or English.
 */
class SkyfallVoice(
    context: Context,
    private val main: Handler,
    private val continuous: () -> Boolean,
    private val onListening: (Boolean, String) -> Unit,
    private val onDictated: (String) -> Unit,
    private val onCommand: (String) -> Unit,
    private val onIdle: () -> Unit,
    private val onMicDenied: () -> Unit,
) {
    private val app = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var mode = Mode.IDLE
    private var silenceSince = 0L
    private var onDevice = false

    val active: Boolean get() = mode != Mode.IDLE

    fun startDictation() {
        silenceSince = 0L
        begin(Mode.DICTATION)
    }

    fun startCommand() {
        silenceSince = 0L
        begin(Mode.COMMAND)
    }

    fun stop() {
        goIdle()
    }

    /** Called after a voice command finishes. Continuous mode listens again. */
    fun onCommandFinished() {
        if (mode != Mode.COMMAND) return
        if (!continuous()) {
            goIdle()
            return
        }
        main.post {
            if (mode != Mode.COMMAND) return@post
            onListening(true, "")
            listen()
        }
    }

    private fun begin(next: Mode) {
        mode = next
        onListening(true, "")
        main.post { if (mode == next) listen() }
    }

    private fun goIdle() {
        val wasActive = mode != Mode.IDLE
        mode = Mode.IDLE
        silenceSince = 0L
        release()
        onListening(false, "")
        if (wasActive) onIdle()
    }

    private fun listen() {
        if (mode == Mode.IDLE) return
        release()
        val session = createRecognizer()
        if (session == null) {
            goIdle()
            return
        }
        recognizer = session
        session.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) = deliver(results, final = true)
            override fun onPartialResults(partialResults: Bundle?) = deliver(partialResults, final = false)
            override fun onError(error: Int) = handleError(error)
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() {
                silenceSince = 0L
            }

            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val tag = Locale.getDefault().toLanguageTag()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
            if (onDevice) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        runCatching { session.startListening(intent) }.onFailure { goIdle() }
    }

    private fun deliver(bundle: Bundle?, final: Boolean) {
        val text = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        if (text.isBlank()) {
            if (final) handleError(SpeechRecognizer.ERROR_NO_MATCH)
            return
        }
        silenceSince = 0L
        if (!final) {
            onListening(true, text)
            return
        }
        if (VoiceLoop.isStop(text)) {
            goIdle()
            return
        }
        when (mode) {
            Mode.DICTATION -> {
                mode = Mode.IDLE
                release()
                onListening(false, "")
                onDictated(text)
                onIdle()
            }
            Mode.COMMAND -> {
                release()
                onListening(false, "")
                onCommand(text)
            }
            Mode.IDLE -> Unit
        }
    }

    private fun handleError(error: Int) {
        if (mode == Mode.IDLE) return
        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            mode = Mode.IDLE
            release()
            onListening(false, "")
            onMicDenied()
            onIdle()
            return
        }
        if (mode == Mode.COMMAND && continuous() && VoiceLoop.isSilence(error)) {
            val now = System.currentTimeMillis()
            if (silenceSince == 0L) silenceSince = now
            if (VoiceLoop.silenceExceeded(silenceSince, now)) {
                goIdle()
                return
            }
            main.post { if (mode == Mode.COMMAND) listen() }
            return
        }
        goIdle()
    }

    private fun createRecognizer(): SpeechRecognizer? {
        onDevice = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
        ) {
            val created = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(app) }.getOrNull()
            if (created != null) {
                onDevice = true
                return created
            }
        }
        if (!SpeechRecognizer.isRecognitionAvailable(app)) return null
        return runCatching { SpeechRecognizer.createSpeechRecognizer(app) }.getOrNull()
    }

    private fun release() {
        val session = recognizer
        recognizer = null
        runCatching { session?.cancel() }
        runCatching { session?.destroy() }
    }

    private enum class Mode { IDLE, DICTATION, COMMAND }
}
