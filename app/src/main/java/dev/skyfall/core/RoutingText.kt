package dev.skyfall.core

/** A model that copies the question back has not answered it. */
object AnswerText {
    fun isEcho(text: String, question: String): Boolean {
        val answer = norm(text)
        val asked = norm(question)
        if (answer.isBlank()) return true
        if (asked.isBlank()) return false
        return answer == asked || answer == "goal $asked"
    }

    private fun norm(value: String): String = value.lowercase()
        .trim()
        .trimEnd('.', '!', '?')
        .replace(Regex("\\s+"), " ")
        .trim()
}

object RawLog {
    const val LIMIT = 240

    fun withRaw(reason: String, raw: String): String {
        val clipped = raw.trim().replace(Regex("\\s+"), " ")
        if (clipped.isBlank()) return reason
        val shown = if (clipped.length <= LIMIT) clipped else clipped.take(LIMIT) + "…"
        return "$reason: $shown"
    }
}

/** Streaming chunks are either deltas or the full text so far. */
object TurnText {
    fun absorb(current: String, chunk: String): String {
        if (chunk.isEmpty()) return current
        if (current.isEmpty() || chunk.startsWith(current)) return chunk
        return current + chunk
    }
}

/**
 * LiteRT-LM reports TTFT in seconds, and only after the engine is created with
 * benchmark instrumentation on. A zero from a disabled benchmark is not a measurement.
 */
object Ttft {
    fun resolveMs(benchmarkSeconds: Double?, measuredFirstTokenMs: Long): Long {
        val benchmarkMs = benchmarkSeconds
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { (it * 1000.0).toLong() }
            ?: 0L
        return when {
            benchmarkMs > 0L -> benchmarkMs
            measuredFirstTokenMs > 0L -> measuredFirstTokenMs
            else -> 0L
        }
    }
}
