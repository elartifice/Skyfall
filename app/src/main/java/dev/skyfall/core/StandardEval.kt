package dev.skyfall.core

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.Strictness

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
            summary = "Read visible labels, or use configured vision for an empty tree.",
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
                step.path == Paths.FAST && step.pass
        }
        else -> false
    }

    private fun ordered(steps: List<StepLog>, vararg checks: (StepLog) -> Boolean): Boolean {
        if (steps.size != checks.size) return false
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

object JsonSelfTest {
    private val strict = GsonBuilder().setStrictness(Strictness.STRICT).create()

    data class Probe(
        val id: String,
        val prompt: String,
        val tool: String,
        val args: Map<String, String>,
    )

    val probes: List<Probe> = listOf(
        Probe("tap", "Call tap with nodeId 3 only.", "tap", mapOf("nodeId" to "3")),
        Probe("scroll", "Call scroll with direction down only.", "scroll", mapOf("direction" to "down")),
        Probe("type", "Call type with nodeId 2 and text hello only.", "type", mapOf("nodeId" to "2", "text" to "hello")),
        Probe("open-app", "Call openApp with name Maps only.", "openApp", mapOf("name" to "Maps")),
        Probe("answer", "Call answer with text pong only.", "answer", mapOf("text" to "pong")),
    )

    fun grade(probe: Probe, response: ModelResponse, backend: String): SelfTestResult {
        val call = response.calls.singleOrNull()
        val argsOk = call != null &&
            call.name == probe.tool &&
            call.arguments.keys == probe.args.keys &&
            probe.args.all { (key, value) ->
                val actual = call.arguments[key]
                if (key == "direction") actual.equals(value, ignoreCase = true) else actual == value
            }
        val valid = response.jsonValid && call != null && runCatching {
            val obj = strict.fromJson(response.text, JsonObject::class.java)
            obj.keySet() == setOf("name", "arguments") && obj.getAsJsonObject("arguments") != null
        }.getOrDefault(false)
        val pass = response.error == null && valid && argsOk
        val detail = when {
            response.error != null -> response.error
            !valid -> "invalid json"
            !argsOk -> "expected ${probe.tool} ${probe.args}"
            else -> "ok"
        }
        return SelfTestResult(
            id = probe.id,
            prompt = probe.prompt,
            backend = backend,
            jsonValid = valid,
            pass = pass,
            ttftMs = response.ttftMs,
            totalMs = response.totalMs,
            raw = response.text,
            detail = detail,
        )
    }
}
