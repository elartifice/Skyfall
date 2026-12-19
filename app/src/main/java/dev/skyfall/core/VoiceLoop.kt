package dev.skyfall.core

object VoiceLoop {
    const val SILENCE_BUDGET_MS = 30_000L
    const val MAX_ERRORS = 4

    /** SpeechRecognizer.ERROR_SPEECH_TIMEOUT and ERROR_NO_MATCH. */
    fun isSilence(errorCode: Int): Boolean = SpeechErrors.isSilence(errorCode)

    private val punctuation = Regex("""[\s\p{Zs},.?!¡¿…。]+""")
    private val stopPhrase = Regex(
        """(?:please )?(?:stop(?: listening| it| that| stop)?|cancel(?: it| that| cancel)?)(?: please)?|""" +
            """(?:por favor )?(?:para|deja de escuchar|cancelar|cancela(?: eso| esto| cancela)?|canc[eé]lal[oa]|p[áa]ral[oa])(?: por favor)?""",
    )

    fun isStop(utterance: String): Boolean =
        stopPhrase.matches(punctuation.replace(utterance.lowercase(), " ").trim())

    // A partial "stop" can still become "stopwatch". During a running action
    // only cancellation is accepted, so err on the side of stopping early.
    fun shouldStop(text: String, final: Boolean, running: Boolean): Boolean =
        (final || running) && isStop(text)

    fun retryLocal(error: Int, attempts: Int): Boolean = attempts == 0 &&
        (error == SpeechErrors.SERVER_DISCONNECTED || error == SpeechErrors.SERVER || error == SpeechErrors.CLIENT)

    fun retryDelayMs(failures: Int): Long = 300L shl (failures - 1).coerceIn(0, MAX_ERRORS - 1)

    fun silenceExceeded(sinceMs: Long, nowMs: Long): Boolean =
        sinceMs > 0L && nowMs - sinceMs >= SILENCE_BUDGET_MS

    /**
     * Quiet rooms aren't service failures. Bound consecutive service errors
     * separately so a broken provider can't run in a tight loop.
     */
    fun onRecognizerError(
        code: Int,
        accepting: Boolean,
        silenceSince: Long,
        nowMs: Long,
        failures: Int = 0,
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
            return ListenDecision(ListenNext.RETRY, since, null)
        }
        if (failures >= MAX_ERRORS || code == SpeechErrors.TOO_MANY_REQUESTS) {
            return ListenDecision(ListenNext.STOP, 0L, SpeechErrors.plain(code))
        }
        return ListenDecision(ListenNext.RETRY, silenceSince, SpeechErrors.plain(code))
    }
}

enum class ListenNext { IGNORE, RETRY, STOP }

data class ListenDecision(val next: ListenNext, val silenceSince: Long, val notice: String?)
