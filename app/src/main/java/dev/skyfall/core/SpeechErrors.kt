package dev.skyfall.core

/**
 * SpeechRecognizer error codes and the words shown on the pill.
 * The numeric values match android.speech.SpeechRecognizer so tests can
 * check them without starting a recognizer.
 */
object SpeechErrors {
    const val NETWORK_TIMEOUT = 1
    const val NETWORK = 2
    const val AUDIO = 3
    const val SERVER = 4
    const val CLIENT = 5
    const val SPEECH_TIMEOUT = 6
    const val NO_MATCH = 7
    const val RECOGNIZER_BUSY = 8
    const val INSUFFICIENT_PERMISSIONS = 9
    const val TOO_MANY_REQUESTS = 10
    const val SERVER_DISCONNECTED = 11
    const val LANGUAGE_NOT_SUPPORTED = 12
    const val LANGUAGE_UNAVAILABLE = 13
    const val CANNOT_CHECK_SUPPORT = 14
    const val CANNOT_LISTEN_TO_DOWNLOAD_EVENTS = 15

    fun isSilence(code: Int): Boolean = code == SPEECH_TIMEOUT || code == NO_MATCH

    /** Silence and short-lived contention are no reason to switch away from local speech. */
    fun retryWithDefault(code: Int): Boolean = when (code) {
        LANGUAGE_NOT_SUPPORTED, LANGUAGE_UNAVAILABLE, SERVER, SERVER_DISCONNECTED -> true
        else -> false
    }

    fun plain(code: Int): String = when (code) {
        NETWORK_TIMEOUT -> "Speech recognition timed out waiting for the network."
        NETWORK -> "Speech recognition needs a network connection."
        AUDIO -> "The microphone recording failed."
        SERVER -> "The speech service failed."
        CLIENT -> "The speech recognizer hit a client error."
        SPEECH_TIMEOUT -> "No speech heard."
        NO_MATCH -> "No words recognized."
        RECOGNIZER_BUSY -> "The speech recognizer is busy."
        INSUFFICIENT_PERMISSIONS -> "Microphone permission is not granted."
        TOO_MANY_REQUESTS -> "Too many speech requests. Wait and try again."
        SERVER_DISCONNECTED -> "The speech service disconnected."
        LANGUAGE_NOT_SUPPORTED -> "This language is not supported by on-device speech."
        LANGUAGE_UNAVAILABLE -> "The speech language pack is not downloaded."
        CANNOT_CHECK_SUPPORT -> "Could not check speech support for this language."
        CANNOT_LISTEN_TO_DOWNLOAD_EVENTS -> "Could not download the speech language pack."
        else -> "Speech recognition failed ($code)."
    }
}
