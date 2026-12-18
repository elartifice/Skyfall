package dev.skyfall.agent

import dev.skyfall.core.ActionModel
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AndySelect
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.FastPath
import dev.skyfall.core.Paths
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.RunSignals
import dev.skyfall.core.ScreenSnap
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.VisionFallback
import dev.skyfall.core.WriteActionSafeguard
import kotlinx.coroutines.delay

class SkyfallAgent(
    private val port: DevicePort,
    private val model: ActionModel,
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
            if (settle && index < clauses.lastIndex) {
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
        var previous = emptyList<dev.skyfall.core.AndySelect.Element>()
        var first = true
        while (modelSteps < limit) {
            if (signals.stopped()) break
            if (modelSteps > 0) snap = port.captureScreen()
            modelSteps++
            val step = routeWithAndy(command, clause, snap, index(), note, previous, first)
            first = false
            previous = AndySelect.fromNodes(snap.nodes)
            out += step
            if (!step.executed) break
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
        // Not part of the 2s fast-path budget. Slow screens (Clock, Settings)
        // need a moment before the next tap is in the tree.
        val deadline = System.currentTimeMillis() + 6_000L
        while (System.currentTimeMillis() < deadline) {
            if (signals.stopped()) return
            if (FastPath.match(nextClause, port.captureTree()) != null) return
            delay(200)
        }
    }

    private suspend fun routeWithAndy(
        command: String,
        clause: String,
        snap: ScreenSnap,
        stepIndex: Int,
        last: String,
        previous: List<AndySelect.Element>,
        first: Boolean,
    ): StepLog {
        val nodes = snap.nodes
        val question = FastPath.isScreenQuestion(clause)
        if (vision.configured && FastPath.needsPixels(clause, nodes)) {
            return askVision(command, clause, nodes, stepIndex)
        }
        if (question) {
            return failed(command, stepIndex, Paths.ANDY, "Andy picks an action. It does not describe the screen.")
        }
        if (!model.ready) return failed(command, stepIndex, Paths.ANDY, "model not ready")
        val typed = FastPath.draftText(clause).orEmpty()
        val elements = AndySelect.fromNodes(nodes)
        val candidates = AndySelect.candidates(nodes, typed.ifBlank { null }, FastPath.openName(clause))
        val history = listOfNotNull(last.takeIf { it.isNotBlank() })
        val prompt = AndySelect.render(
            goal = clause,
            app = snap.header.packageName.ifBlank { snap.header.app },
            history = history,
            elements = elements,
            candidates = candidates,
            previous = previous.ifEmpty { null },
            first = first,
        )
        signals.overlay("Andy", clause, null)
        val started = System.nanoTime()
        val scores = try {
            model.score(prompt, candidates.map { it.json() })
        } catch (error: Throwable) {
            return failed(command, stepIndex, Paths.ANDY, error.message ?: "model failed", prompt = prompt)
        }
        val elapsed = (System.nanoTime() - started) / 1_000_000L
        if (signals.stopped()) return failed(command, stepIndex, Paths.ANDY, "stopped", prompt = prompt)
        val pick = AndySelect.decide(scores, candidates)
        val raw = buildString {
            append("confidence ")
            append("%.3f".format(pick.confidence))
            if (pick.candidate != null) append(" ").append(pick.candidate.json())
        }
        if (!pick.acted || pick.candidate == null) {
            val percent = "%.0f".format(pick.confidence * 100)
            val message = if (pick.candidate?.op == "handoff") {
                "Andy handed this step back."
            } else {
                "Andy isn't sure ($percent%), so nothing was tapped."
            }
            return failed(command, stepIndex, Paths.ANDY, message, prompt = prompt, raw = raw)
                .copy(totalMs = elapsed)
        }
        if (pick.candidate.op == "wait") {
            return failed(command, stepIndex, Paths.ANDY, "Andy wants to wait.", prompt = prompt, raw = raw)
                .copy(totalMs = elapsed)
        }
        val action = AndySelect.toAction(pick.candidate, typed)
            ?: return failed(command, stepIndex, Paths.ANDY, "Andy isn't sure, so nothing was tapped.", prompt = prompt, raw = raw)
        return act(
            command,
            stepIndex,
            Paths.ANDY,
            action,
            snap,
            Trace(prompt, raw, action.traceLine()),
            modelMs = elapsed,
        )
    }

    private fun missed(step: StepLog): Boolean =
        !step.executed && step.detail != "cancelled" && step.detail != "stopped"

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
        prompt: String = "",
        raw: String = "",
    ): StepLog = StepLog(
        command = command,
        step = stepIndex,
        path = path,
        action = "none",
        tool = "",
        args = emptyMap(),
        ttftMs = 0,
        totalMs = 0,
        executed = false,
        pass = false,
        detail = detail,
        prompt = prompt,
        raw = raw,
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
        else -> "Andy"
    }

    private fun fastTrace(snap: ScreenSnap): String =
        "(not sent to Andy)\n" + UiTreeCompactor.observe(snap.nodes)

    private data class Trace(val prompt: String = "", val raw: String = "", val parsed: String = "")
}
