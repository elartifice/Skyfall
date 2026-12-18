package dev.skyfall.core

/** What continuous listening does after each recognizer event. */
object VoiceLoop {
    const val SILENCE_BUDGET_MS = 30_000L

    /** Errors in a row, with no words in between, before listening gives up. */
    const val MAX_RETRIES = 4
    private const val RETRY_STEP_MS = 300L

    /**
     * Pause before a new session, so the one just released has let go of the
     * microphone. Starting at once is what produces "recognizer busy".
     */
    const val RELISTEN_MS = 150L

    sealed class Next {
        /** Start listening again after [delayMs]. */
        data class Listen(val delayMs: Long) : Next()
        data object Stop : Next()
    }

    /** SpeechRecognizer.ERROR_SPEECH_TIMEOUT and ERROR_NO_MATCH. */
    fun isSilence(errorCode: Int): Boolean = SpeechErrors.isSilence(errorCode)

    fun isStop(utterance: String): Boolean {
        val word = utterance.trim().lowercase().trimEnd('.', '!', '?', '。')
        return word == "stop" || word == "para"
    }

    fun silenceExceeded(sinceMs: Long, nowMs: Long): Boolean =
        sinceMs > 0L && nowMs - sinceMs >= SILENCE_BUDGET_MS

    /**
     * A busy recognizer, a dropped service connection or a network blip ends
     * one session, not the conversation. [failures] counts this error and the
     * ones directly before it.
     */
    fun afterError(errorCode: Int, failures: Int): Next = when {
        isSilence(errorCode) -> Next.Listen(RELISTEN_MS)
        errorCode in transient && failures <= MAX_RETRIES -> Next.Listen(RETRY_STEP_MS * failures.coerceAtLeast(1))
        else -> Next.Stop
    }

    private val transient = setOf(
        SpeechErrors.NETWORK_TIMEOUT,
        SpeechErrors.NETWORK,
        SpeechErrors.AUDIO,
        SpeechErrors.SERVER,
        SpeechErrors.CLIENT,
        SpeechErrors.RECOGNIZER_BUSY,
        SpeechErrors.TOO_MANY_REQUESTS,
        SpeechErrors.SERVER_DISCONNECTED,
    )
}
