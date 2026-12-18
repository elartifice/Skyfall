package dev.skyfall.core

import com.google.gson.GsonBuilder

data class CommandRun(
    val id: String,
    val utterance: String,
    val steps: List<StepLog>,
    val pass: Boolean?,
    val atEpochMs: Long,
)

object LogExport {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val routes = setOf(Paths.FAST, Paths.ANDY, Paths.VLM)
    private val tools = setOf("tap", "type", "scroll", "back", "home", "openApp", "openSettings", "answer", "done")
    private val backends = setOf("CPU", "GPU", "NPU")

    /** Export fixed categories, durations and outcomes only. Never serialize a run or model result directly. */
    fun toJson(
        runs: List<CommandRun>,
        selfTest: List<SelfTestResult>,
        backend: String,
    ): String {
        val payload = linkedMapOf(
            "schema" to "skyfall-diagnostics-2",
            "backend" to backend.takeIf { it in backends },
            "fastPathBudgetMs" to StandardEval.FAST_PATH_BUDGET_MS,
            "commands" to runs.mapIndexed { index, run ->
                linkedMapOf(
                    "run" to (index + 1),
                    "pass" to run.pass,
                    "steps" to run.steps.map { step ->
                        linkedMapOf(
                            "step" to step.step,
                            "path" to (step.path.takeIf { it in routes } ?: "unknown"),
                            "tool" to (step.tool.takeIf { it in tools } ?: "unknown"),
                            "ttftMs" to step.ttftMs,
                            "totalMs" to step.totalMs,
                            "executed" to step.executed,
                            "pass" to step.pass,
                        )
                    },
                )
            },
            "jsonSelfTest" to selfTest.map { result ->
                linkedMapOf(
                    "backend" to result.backend.takeIf { it in backends },
                    "jsonValid" to result.jsonValid,
                    "pass" to result.pass,
                    "ttftMs" to result.ttftMs,
                    "totalMs" to result.totalMs,
                )
            },
        )
        return gson.toJson(payload)
    }
}
