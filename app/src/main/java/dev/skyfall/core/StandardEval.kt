package dev.skyfall.core

data class EvalCommand(
    val id: String,
    val utterance: String,
    val summary: String,
)

data class SelfTestResult(
    val id: String,
    val prompt: String,
    val backend: String,
    val jsonValid: Boolean,
    val pass: Boolean,
    val ttftMs: Long,
    val totalMs: Long,
    val raw: String,
    val detail: String,
)

object StandardEval {
    const val FAST_PATH_BUDGET_MS = 2_000L

    val commands: List<EvalCommand> = listOf(
        EvalCommand(
            id = "open-network",
            utterance = "Open Settings and tap Network & internet",
            summary = "Fast path opens Settings, then taps the Network row.",
        ),
        EvalCommand(
            id = "scroll-both",
            utterance = "Scroll down and then scroll up",
            summary = "Fast path scrolls down, then up.",
        ),
        EvalCommand(
            id = "open-alarm",
            utterance = "Open Clock and tap Alarm",
            summary = "Fast path opens Clock, then taps Alarm.",
        ),
        EvalCommand(
            id = "go-back",
            utterance = "Go back",
            summary = "Fast path presses back.",
        ),
        EvalCommand(
            id = "screen-qa",
            utterance = "What is on this screen?",
            summary = "Quote visible labels locally or use configured vision for a thin screen.",
        ),
    )

    fun judge(commandId: String, steps: List<StepLog>): Boolean = when (commandId) {
        "open-network" -> ordered(
            steps,
            { fastOpen(it, "Settings") },
            { fastTap(it, "network") },
        )
        "scroll-both" -> ordered(
            steps,
            { fastScroll(it, "down") },
            { fastScroll(it, "up") },
        )
        "open-alarm" -> ordered(
            steps,
            { fastOpen(it, "Clock") },
            { fastTap(it, "alarm") },
        )
        "go-back" -> steps.size == 1 && fastBack(steps[0])
        "screen-qa" -> steps.any { step ->
            step.executed &&
                step.tool == "answer" &&
                step.args["text"].orEmpty().isNotBlank() &&
                step.path in setOf(Paths.FAST, Paths.VLM)
        }
        else -> false
    }

    private fun ordered(steps: List<StepLog>, vararg checks: (StepLog) -> Boolean): Boolean {
        if (steps.size < checks.size) return false
        return checks.indices.all { index -> checks[index](steps[index]) }
    }

    private fun withinBudget(step: StepLog): Boolean =
        step.path == Paths.FAST && step.executed && step.totalMs < FAST_PATH_BUDGET_MS

    private fun fastOpen(step: StepLog, name: String): Boolean =
        withinBudget(step) && step.tool == "openApp" && step.args["name"].equals(name, ignoreCase = true)

    private fun fastTap(step: StepLog, labelPart: String): Boolean =
        withinBudget(step) && step.tool == "tap" && step.detail.contains(labelPart, ignoreCase = true)

    private fun fastScroll(step: StepLog, direction: String): Boolean =
        withinBudget(step) && step.tool == "scroll" && step.args["direction"] == direction

    private fun fastBack(step: StepLog): Boolean = withinBudget(step) && step.tool == "back"
}

