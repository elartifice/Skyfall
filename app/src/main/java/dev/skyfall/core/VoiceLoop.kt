package dev.skyfall.core

object VoiceLoop {
    const val SILENCE_BUDGET_MS = 30_000L

    /** SpeechRecognizer.ERROR_SPEECH_TIMEOUT and ERROR_NO_MATCH. */
    fun isSilence(errorCode: Int): Boolean = SpeechErrors.isSilence(errorCode)

    fun isStop(utterance: String): Boolean {
        val word = utterance.trim().lowercase().trimEnd('.', '!', '?', '。')
        return word == "stop" || word == "para"
    }

    fun silenceExceeded(sinceMs: Long, nowMs: Long): Boolean =
        sinceMs > 0L && nowMs - sinceMs >= SILENCE_BUDGET_MS
}
