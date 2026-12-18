package dev.skyfall.core

/**
 * How long the final recognizer string stays on the pill after listening ends.
 * Partials stay only while listening. The final string stays for [HOLD_MS],
 * including while the command runs and if listening starts again.
 * The text is the recognizer's string, unchanged.
 */
object TranscriptHold {
    const val HOLD_MS = 2_000L

    fun display(text: String, listening: Boolean, finalAtMs: Long?, nowMs: Long): String {
        if (text.isEmpty()) return ""
        if (finalAtMs == null) return if (listening) text else ""
        return if (nowMs - finalAtMs < HOLD_MS) text else ""
    }
}
