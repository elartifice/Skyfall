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
    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    /** Where the screen of one step is written, next to the JSON. */
    fun screenFile(runIndex: Int, step: StepLog): String = "run${runIndex + 1}-step${step.step}.tree"

    fun toJson(
        runs: List<CommandRun>,
        bench: List<BenchResult>,
        backend: String,
    ): String {
        val payload = linkedMapOf(
            "experiment" to "skyfall-1",
            "deviceTarget" to "Pixel 8 Pro",
            "backend" to backend,
            "fastPathBudgetMs" to StandardEval.FAST_PATH_BUDGET_MS,
            "commands" to runs.mapIndexed { runIndex, run ->
                linkedMapOf(
                    "id" to run.id,
                    "utterance" to run.utterance,
                    "pass" to run.pass,
                    "atEpochMs" to run.atEpochMs,
                    "steps" to run.steps.map { step ->
                        linkedMapOf(
                            "step" to step.step,
                            "path" to step.path,
                            "action" to step.action,
                            "tool" to step.tool,
                            "args" to step.args,
                            "waitMs" to step.waitMs,
                            "ttftMs" to step.ttftMs,
                            "totalMs" to step.totalMs,
                            "executed" to step.executed,
                            "pass" to step.pass,
                            "detail" to step.detail,
                            "modelOutput" to step.raw,
                            "screenFile" to if (step.screen?.raw != null) screenFile(runIndex, step) else null,
                        )
                    },
                )
            },
            "modelBenchVerdict" to bench.groupBy { it.model to it.backend }.values.map { ModelBench.verdict(it) },
            "modelBench" to bench.map { result ->
                linkedMapOf(
                    "case" to result.caseId,
                    "goal" to result.goal,
                    "model" to result.model,
                    "backend" to result.backend,
                    "pass" to result.pass,
                    "action" to result.action,
                    "detail" to result.detail,
                    "ttftMs" to result.ttftMs,
                    "totalMs" to result.totalMs,
                    "promptTokens" to result.promptTokens,
                    "outputTokens" to result.outputTokens,
                    "prefillTokensPerSec" to result.prefillTokensPerSec,
                    "decodeTokensPerSec" to result.decodeTokensPerSec,
                    "raw" to result.raw,
                )
            },
        )
        return gson.toJson(payload)
    }
}
