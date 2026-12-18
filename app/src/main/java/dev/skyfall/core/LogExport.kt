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

    fun toJson(
        runs: List<CommandRun>,
        selfTest: List<SelfTestResult>,
        backend: String,
    ): String {
        val payload = linkedMapOf(
            "experiment" to "skyfall-1",
            "deviceTarget" to "Pixel 8 Pro",
            "backend" to backend,
            "fastPathBudgetMs" to StandardEval.FAST_PATH_BUDGET_MS,
            "commands" to runs.map { run ->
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
                            "ttftMs" to step.ttftMs,
                            "totalMs" to step.totalMs,
                            "executed" to step.executed,
                            "pass" to step.pass,
                            "detail" to step.detail,
                            "prompt" to step.prompt,
                            "raw" to step.raw,
                            "parsed" to step.parsed,
                        )
                    },
                )
            },
            "jsonSelfTest" to selfTest.map { result ->
                linkedMapOf(
                    "id" to result.id,
                    "backend" to result.backend,
                    "jsonValid" to result.jsonValid,
                    "pass" to result.pass,
                    "ttftMs" to result.ttftMs,
                    "totalMs" to result.totalMs,
                    "detail" to result.detail,
                    "raw" to result.raw,
                )
            },
        )
        return gson.toJson(payload)
    }
}
