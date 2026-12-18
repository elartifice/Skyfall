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

    /**
     * Command mode keeps listening through recognizer errors. Only a missing
     * microphone permission, or 30 seconds of silence, ends the session.
     * Errors caused by our own cancel are ignored.
     */
    fun onRecognizerError(
        code: Int,
        accepting: Boolean,
        silenceSince: Long,
        nowMs: Long,
    ): ListenDecision {
        if (!accepting) return ListenDecision(ListenNext.IGNORE, silenceSince, null)
        if (code == SpeechErrors.INSUFFICIENT_PERMISSIONS) {
            return ListenDecision(ListenNext.STOP, 0L, SpeechErrors.plain(code))
        }
        if (isSilence(code)) {
            val since = if (silenceSince == 0L) nowMs else silenceSince
            if (silenceExceeded(since, nowMs)) {
                return ListenDecision(ListenNext.STOP, since, "Stopped after 30 seconds of silence.")
            }
            return ListenDecision(ListenNext.RETRY, since, SpeechErrors.plain(code))
        }
        return ListenDecision(ListenNext.RETRY, silenceSince, SpeechErrors.plain(code))
    }
}

enum class ListenNext { IGNORE, RETRY, STOP }

data class ListenDecision(val next: ListenNext, val silenceSince: Long, val notice: String?)
