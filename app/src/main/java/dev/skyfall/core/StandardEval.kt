package dev.skyfall.core

data class EvalCommand(
    val id: String,
    val utterance: String,
    val summary: String,
)

/**
 * The live benchmark: five commands run against the real phone. Four are
 * multi-step, which is the bar the experiment is judged on. None of them
 * needs a contact or an account detail, and the X command stops at a draft.
 */
object StandardEval {
    const val FAST_PATH_BUDGET_MS = 2_000L

    val commands: List<EvalCommand> = listOf(
        EvalCommand(
            id = "open-network",
            utterance = "Open Settings and tap Network & internet",
            summary = "Opens Settings, then taps the Network row.",
        ),
        EvalCommand(
            id = "clock-world",
            utterance = "Open the clock and go to world clock",
            summary = "Opens Clock, then taps the World Clock tab.",
        ),
        EvalCommand(
            id = "clock-stopwatch",
            utterance = "Open Clock and open stopwatch and then go back",
            summary = "Opens Clock, taps the Stopwatch tab, then presses back.",
        ),
        EvalCommand(
            id = "x-draft",
            utterance = "Write a post on X saying hello from Skyfall",
            summary = "Opens X, starts a post and types the text. It does not post.",
        ),
        EvalCommand(
            id = "screen-qa",
            utterance = "What is on this screen?",
            summary = "Lists what the screen shows, word for word from the accessibility tree.",
        ),
    )

    fun judge(commandId: String, steps: List<StepLog>): Boolean = when (commandId) {
        "open-network" -> ordered(steps, { fastOpen(it, "Settings") }, { fastTap(it, "network") })
        // The tab is "Clock" on some versions of the app and "World Clock" on others.
        "clock-world" -> ordered(steps, { fastOpen(it, "Clock") }, { fastTap(it, "clock") })
        "clock-stopwatch" -> ordered(steps, { fastOpen(it, "Clock") }, { fastTap(it, "stopwatch") }, { fast(it) && it.tool == "back" })
        "x-draft" -> steps.all { fast(it) } &&
            steps.firstOrNull()?.let { it.tool == "openApp" } == true &&
            steps.lastOrNull()?.let { it.tool == "type" && it.args["text"] == "hello from Skyfall" } == true
        "screen-qa" -> steps.any { it.executed && it.tool == "answer" && it.args["text"].orEmpty().isNotBlank() }
        else -> false
    }

    private fun ordered(steps: List<StepLog>, vararg checks: (StepLog) -> Boolean): Boolean {
        if (steps.size != checks.size) return false
        return checks.indices.all { index -> checks[index](steps[index]) }
    }

    private fun fast(step: StepLog): Boolean =
        step.path == Paths.FAST && step.executed && step.totalMs < FAST_PATH_BUDGET_MS

    private fun fastOpen(step: StepLog, name: String): Boolean =
        fast(step) && step.tool == "openApp" && step.args["name"].equals(name, ignoreCase = true)

    private fun fastTap(step: StepLog, labelPart: String): Boolean =
        fast(step) && step.tool == "tap" && step.detail.contains(labelPart, ignoreCase = true)
}
