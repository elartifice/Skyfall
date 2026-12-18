package dev.skyfall.core

/** Maps SpeechRecognizer RMS (about -2..10 dB) onto 0..1 for the listening animation. */
object VoiceLevel {
    fun fromRms(rmsdB: Float): Float {
        if (rmsdB.isNaN()) return 0f
        return ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
    }
}
