package dev.skyfall.core

/**
 * Count five cancellable seconds. Only an explicit voice command needs a live
 * interrupt listener. A late speech result may cancel but never authorize a tap.
 * Use monotonic uptime so sleep and changes to the wall clock cannot skip time.
 */
internal class CancelWindow(private val voiceCommand: Boolean) {
    enum class Phase { PREPARING, COUNTING, RESOLVING, RUN, ABORT }

    private var previous: Long? = null
    private var wasReady = false
    private var listeningMs = 0L
    private var unavailableMs = 0L
    private var resolvingSince: Long? = null

    val secondsLeft: Int
        get() = ((WriteActionSafeguard.HOLD_MS - listeningMs).coerceAtLeast(0) + 999).div(1000).toInt()

    fun tick(nowMs: Long, ready: Boolean, pendingSpeech: Boolean): Phase {
        val delta = (nowMs - (previous ?: nowMs)).coerceAtLeast(0)
        previous = nowMs
        if (ready && wasReady) listeningMs += delta else unavailableMs += delta
        wasReady = ready
        if (unavailableMs >= MAX_STARTUP_MS) return Phase.ABORT
        if (!ready) return Phase.PREPARING
        if (listeningMs < WriteActionSafeguard.HOLD_MS) return Phase.COUNTING
        if (!voiceCommand) return Phase.RUN
        // Android can report speech onset just after the deadline. Give that
        // callback one short grace period, even across a quiet mic restart.
        val since = resolvingSince ?: nowMs.also { resolvingSince = it }
        val elapsed = nowMs - since
        if (!pendingSpeech && elapsed >= ONSET_GRACE_MS) return Phase.RUN
        return if (elapsed >= MAX_RESULT_MS) Phase.ABORT else Phase.RESOLVING
    }

    private companion object {
        const val MAX_STARTUP_MS = 3_000L
        const val ONSET_GRACE_MS = 300L
        const val MAX_RESULT_MS = 2_000L
    }
}
