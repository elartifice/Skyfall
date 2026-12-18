package dev.skyfall.core

object VoiceLoop {
    const val SILENCE_BUDGET_MS = 30_000L

    /** SpeechRecognizer.ERROR_SPEECH_TIMEOUT and ERROR_NO_MATCH. */
    fun isSilence(errorCode: Int): Boolean = SpeechErrors.isSilence(errorCode)

    fun isStop(utterance: String): Boolean {
        val word = utterance.trim().lowercase().trimEnd('.', '!', '?', '。')
        return word == "stop" || word == "para"
    }

    /** Milliseconds until the next session. Permanent failures always end the loop. */
    fun retryDelay(error: Int, consecutiveErrors: Int): Long? = when {
        isSilence(error) -> 300L
        error == SpeechErrors.TOO_MANY_REQUESTS -> 5_000L
        error in setOf(
            SpeechErrors.RECOGNIZER_BUSY, SpeechErrors.AUDIO, SpeechErrors.CLIENT,
            SpeechErrors.NETWORK, SpeechErrors.NETWORK_TIMEOUT, SpeechErrors.SERVER,
            SpeechErrors.SERVER_DISCONNECTED,
        ) -> 300L shl consecutiveErrors.coerceIn(0, 3)
        else -> null
    }

    fun silenceExceeded(sinceMs: Long, nowMs: Long): Boolean =
        sinceMs > 0L && nowMs - sinceMs >= SILENCE_BUDGET_MS
}
