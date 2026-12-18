package dev.skyfall.agent

import dev.skyfall.core.AgentAction
import dev.skyfall.core.AgentModelBackend
import dev.skyfall.core.AnswerText
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.FastPath
import dev.skyfall.core.ModelResponse
import dev.skyfall.core.Paths
import dev.skyfall.core.RawLog
import dev.skyfall.core.RouterPrompt
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.RunSignals
import dev.skyfall.core.ScreenSnap
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.core.ToolCallParser
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.VisionFallback
import dev.skyfall.core.WriteActionSafeguard
import kotlinx.coroutines.delay

class SkyfallAgent(
    private val port: DevicePort,
    private val model: AgentModelBackend,
    private val vision: VisionFallback,
    private val signals: RunSignals,
    private val settle: Boolean = true,
    private val maxModelSteps: Int = 1,
) {
    suspend fun run(utterance: String): List<StepLog> {
        val command = utterance.trim()
        if (command.isEmpty()) return emptyList()
        val clauses = FastPath.splitClauses(command)
        val steps = ArrayList<StepLog>()
        var last = ""
        for ((index, clause) in clauses.withIndex()) {
            if (signals.stopped()) break
            val produced = runClause(command, clause, last, steps.size)
            if (produced.isEmpty()) break
            steps += produced
            val step = produced.last()
            last = step.parsed.ifBlank { step.action }
            if (!step.executed) break
            if (settle && step.tool == "openApp" && index < clauses.lastIndex) {
                awaitNextClause(clauses[index + 1])
            }
        }
        return steps
    }

    private suspend fun runClause(
        command: String,
        clause: String,
        history: String,
        already: Int,
    ): List<StepLog> {
        val out = ArrayList<StepLog>()
        fun index() = already + out.size + 1
        var note = history
        var modelSteps = 0
        var snap = port.captureScreen()
        val fast = FastPath.match(clause, snap.nodes)
        if (fast != null) {
            val seen = Trace(prompt = fastTrace(snap), parsed = fast.traceLine())
            val attempted = act(command, index(), Paths.FAST, fast, snap, seen)
            if (!missed(attempted)) return listOf(attempted)
            if (fast is AgentAction.OpenApp) {
                val tap = FastPath.visibleTap(fast.name, snap.nodes)
                if (tap != null) {
                    val tapped = act(command, index(), Paths.FAST, tap, snap, seen.copy(parsed = tap.traceLine()))
                    if (!missed(tapped)) return listOf(tapped)
                }
            }
        }
        val limit = maxModelSteps.coerceIn(1, RoutingConfig.MAX_MODEL_STEPS)
        while (modelSteps < limit) {
            if (signals.stopped()) break
            if (modelSteps > 0) snap = port.captureScreen()
            modelSteps++
            val step = routeWithModel(command, clause, snap, index(), note)
            out += step
            if (!step.executed) {
                note = "${step.parsed.ifBlank { step.action }} → ${step.detail}"
                continue
            }
            if (!verify(step)) break
            val after = port.captureScreen()
            if (changed(snap.nodes, after.nodes) || satisfied(step, after.nodes)) break
            note = "${step.parsed.ifBlank { step.action }} → no change"
        }
        return out
    }

    private fun verify(step: StepLog): Boolean =
        maxModelSteps > 1 && (step.tool == "tap" || step.tool == "type")

    private suspend fun awaitNextClause(nextClause: String) {
        val deadline = System.currentTimeMillis() + StandardEval.FAST_PATH_BUDGET_MS
        while (System.currentTimeMillis() < deadline) {
            if (signals.stopped()) return
            if (FastPath.match(nextClause, port.captureTree()) != null) return
            delay(150)
        }
    }

    private suspend fun routeWithModel(
        command: String,
        clause: String,
        snap: ScreenSnap,
        stepIndex: Int,
        last: String,
    ): StepLog {
        val nodes = snap.nodes
        val question = FastPath.isScreenQuestion(clause)
        val observation = RouterPrompt.observation(nodes, snap.header)
        if (vision.configured && FastPath.needsPixels(clause, nodes)) {
            return askVision(command, clause, nodes, stepIndex)
        }
        if (!model.ready) {
            if (question && vision.configured) return askVision(command, clause, nodes, stepIndex)
            return failed(command, stepIndex, Paths.GEMMA, "model not ready")
        }
        signals.overlay("Gemma 4 E2B", clause, null)
        val user = RouterPrompt.user(clause, observation, last)
        val prompt = RouterPrompt.system + "\n\n" + user
        val response = model.complete(RouterPrompt.system, user)
        if (signals.stopped()) {
            return failed(command, stepIndex, Paths.GEMMA, "stopped", response, prompt)
        }
        val action = actionFrom(response, clause, nodes)
        if (action == null) {
            if (question && vision.configured) return askVision(command, clause, nodes, stepIndex)
            return failed(
                command,
                stepIndex,
                Paths.GEMMA,
                RawLog.withRaw(response.error ?: "no tool call", response.text),
                response,
                prompt,
            )
        }
        val trace = Trace(prompt, response.text, action.traceLine())
        return act(command, stepIndex, Paths.GEMMA, action, snap, trace, response.ttftMs, response.totalMs)
    }

    private fun missed(step: StepLog): Boolean =
        !step.executed && step.detail != "cancelled" && step.detail != "stopped"

    private fun actionFrom(response: ModelResponse, clause: String, nodes: List<UiNode>): AgentAction? {
        val question = FastPath.isScreenQuestion(clause)
        for (call in response.calls) {
            val action = ToolCallParser.toAction(call)
            if (action is AgentAction.Answer && AnswerText.isEcho(action.text, clause)) continue
            if (action is AgentAction.Type && action.nodeId == 0) {
                val field = nodes.firstOrNull { it.editable && it.focused }
                    ?: nodes.singleOrNull { it.editable }
                if (field != null) return AgentAction.Type(field.id, action.text)
            }
            return action
        }
        if (!question || response.error != null) return null
        val text = AnswerText.fromModel(response.text, clause) ?: return null
        return AgentAction.Answer(text)
    }

    private suspend fun askVision(
        command: String,
        clause: String,
        nodes: List<UiNode>,
        stepIndex: Int,
    ): StepLog {
        signals.overlay("Vision fallback", clause, null)
        val answer = vision.ask(clause, UiTreeCompactor.observe(nodes))
        val text = answer.text.trim()
        val ok = answer.error == null && text.isNotBlank()
        return StepLog(
            command = command,
            step = stepIndex,
            path = Paths.VLM,
            action = if (ok) AgentAction.Answer(text).display() else "answer()",
            tool = "answer",
            args = if (ok) mapOf("text" to text) else emptyMap(),
            ttftMs = 0,
            totalMs = answer.totalMs,
            executed = ok,
            pass = ok,
            detail = answer.error ?: text,
            parsed = if (ok) "answer $text" else "",
        )
    }

    private suspend fun act(
        command: String,
        stepIndex: Int,
        path: String,
        action: AgentAction,
        snap: ScreenSnap,
        trace: Trace,
        ttftMs: Long = 0,
        modelMs: Long = 0,
    ): StepLog {
        val nodes = snap.nodes
        val started = System.nanoTime()
        if (WriteActionSafeguard.requiresConfirm(action, nodes)) {
            signals.overlay("Confirm", action.display(), 5)
            val allowed = signals.confirm(action)
            if (!allowed || signals.stopped()) {
                return step(
                    command, stepIndex, path, action, ttftMs, modelMs, started,
                    ExecResult(false, "cancelled"),
                    trace,
                )
            }
        }
        if (signals.stopped()) {
            return step(
                command, stepIndex, path, action, ttftMs, modelMs, started,
                ExecResult(false, "stopped"),
                trace,
            )
        }
        val result = when (action) {
            is AgentAction.Answer -> ExecResult(action.text.isNotBlank(), action.text)
            is AgentAction.Done -> ExecResult(true, "done")
            else -> {
                signals.overlay(titleFor(path), action.display(), null)
                port.execute(action, nodes)
            }
        }
        return step(command, stepIndex, path, action, ttftMs, modelMs, started, result, trace)
    }

    private fun step(
        command: String,
        stepIndex: Int,
        path: String,
        action: AgentAction,
        ttftMs: Long,
        modelMs: Long,
        started: Long,
        result: ExecResult,
        trace: Trace,
    ): StepLog {
        val total = modelMs + ((System.nanoTime() - started) / 1_000_000L)
        val pass = result.ok && (path != Paths.FAST || total < StandardEval.FAST_PATH_BUDGET_MS)
        val detail = when {
            action is AgentAction.Tap && result.ok -> result.detail.ifBlank { action.display() }
            else -> result.detail.ifBlank { action.display() }
        }
        return StepLog(
            command = command,
            step = stepIndex,
            path = path,
            action = action.display(),
            tool = action.tool,
            args = action.args,
            ttftMs = ttftMs,
            totalMs = total,
            executed = result.ok,
            pass = pass,
            detail = detail,
            prompt = trace.prompt,
            raw = trace.raw,
            parsed = trace.parsed.ifBlank { action.traceLine() },
        )
    }

    private fun failed(
        command: String,
        stepIndex: Int,
        path: String,
        detail: String,
        response: ModelResponse? = null,
        prompt: String = "",
    ): StepLog = StepLog(
        command = command,
        step = stepIndex,
        path = path,
        action = "none",
        tool = "",
        args = emptyMap(),
        ttftMs = response?.ttftMs ?: 0,
        totalMs = response?.totalMs ?: 0,
        executed = false,
        pass = false,
        detail = detail,
        prompt = prompt,
        raw = response?.text.orEmpty(),
    )

    private fun changed(before: List<UiNode>, after: List<UiNode>): Boolean =
        signature(before) != signature(after)

    private fun satisfied(step: StepLog, nodes: List<UiNode>): Boolean {
        if (step.tool != "type") return false
        val text = step.args["text"].orEmpty()
        if (text.isEmpty()) return false
        return nodes.any { it.editable && it.text.contains(text) }
    }

    private fun signature(nodes: List<UiNode>): String = nodes.joinToString("\n") {
        "${it.role}|${it.label}|${it.selected}|${it.focused}|${it.text}"
    }

    private fun titleFor(path: String): String = when (path) {
        Paths.FAST -> "Fast path"
        Paths.VLM -> "Vision fallback"
        else -> "Gemma 4 E2B"
    }

    private fun fastTrace(snap: ScreenSnap): String =
        "(not sent to Gemma)\n" + RouterPrompt.observation(snap.nodes, snap.header)

    private data class Trace(val prompt: String = "", val raw: String = "", val parsed: String = "")
}
