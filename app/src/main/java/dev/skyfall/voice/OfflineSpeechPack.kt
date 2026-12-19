package dev.skyfall.voice

import android.content.Context
import android.content.Intent
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import dev.skyfall.R
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Metadata and explicit language-pack requests only. Never starts a listening session. */
object OfflineSpeechPack {
    enum class Status(@StringRes val message: Int) {
        CHECKING(R.string.speech_pack_checking),
        READY(R.string.speech_pack_ready),
        AVAILABLE(R.string.speech_pack_available),
        PENDING(R.string.speech_pack_pending),
        REQUESTED(R.string.speech_pack_requested),
        UNAVAILABLE(R.string.speech_pack_unavailable),
        ERROR(R.string.speech_pack_error),
    }

    internal fun status(language: String, installed: List<String>, pending: List<String>, supported: List<String>): Status {
        fun matches(tag: String) = tag.replace('_', '-').equals(language, ignoreCase = true)
        return when {
            installed.any(::matches) -> Status.READY
            pending.any(::matches) -> Status.PENDING
            supported.any(::matches) -> Status.AVAILABLE
            else -> Status.UNAVAILABLE
        }
    }

    @RequiresApi(33)
    suspend fun check(context: Context, language: String, download: Boolean = false): Status =
        withContext(Dispatchers.Main.immediate) {
            var recognizer: SpeechRecognizer? = null
            try {
                if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) return@withContext Status.UNAVAILABLE
                val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                recognizer = engine
                // Match SkyfallVoice's local command request, including the language variant.
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                }
                suspend fun query() = withTimeoutOrNull(8_000L) {
                    suspendCancellableCoroutine<Status> { result ->
                        engine.checkRecognitionSupport(intent, context.mainExecutor, object : RecognitionSupportCallback {
                            override fun onSupportResult(support: RecognitionSupport) {
                                if (result.isActive) result.resume(status(
                                    language, support.installedOnDeviceLanguages, support.pendingOnDeviceLanguages,
                                    support.supportedOnDeviceLanguages,
                                ))
                            }

                            override fun onError(error: Int) {
                                if (result.isActive) result.resume(Status.ERROR)
                            }
                        })
                    }
                } ?: Status.ERROR

                val current = query()
                if (!download || current != Status.AVAILABLE) return@withContext current
                engine.triggerModelDownload(intent)
                // Android queues the request. Only a fresh support result can confirm installation.
                when (val after = query()) {
                    Status.READY, Status.PENDING -> after
                    else -> Status.REQUESTED
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                Status.ERROR
            } finally {
                runCatching { recognizer?.destroy() }
            }
        }
}
