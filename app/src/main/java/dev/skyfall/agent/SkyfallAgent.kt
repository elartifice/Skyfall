package dev.skyfall.agent

import dev.skyfall.core.ActionSelector
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AnswerText
import dev.skyfall.core.AppRoutes
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.FastPath
import dev.skyfall.core.Observation
import dev.skyfall.core.Paths
import dev.skyfall.core.RunSignals
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.VisionFallback
import dev.skyfall.core.WriteActionSafeguard
import kotlinx.coroutines.delay

class SkyfallAgent(
    private val port: DevicePort,
    private val model: ActionSelector,
    private val vision: VisionFallback,
    private val signals: RunSignals,
    private val settle: Boolean = true,
) {
    suspend fun run(utterance: String): List<StepLog> {
        val command = utterance.trim()
        val steps = mutableListOf<StepLog>()
        var expected: ((List<UiNode>) -> Boolean)? = null
        for (clause in FastPath.splitClauses(command)) {
            if (signals.stopped()) break
            val start = System.nanoTime()
            val nodes = observe { screen ->
                expected?.invoke(screen) ?: when (steps.lastOrNull()?.tool) {
                    "openApp", "openSettings", "tap" -> AppRoutes.ready(clause, screen)
                    else -> true
                }
            }
            if (nodes == null) {
                steps += failed(command, steps.size + 1, start, "next screen unavailable")
                break
            }
            val route = AppRoutes.plan(clause, nodes)
            expected = route?.arrived
            if (route != null) {
                for ((i, resolve) in route.steps.withIndex()) {
                    val began = if (i == 0) start else System.nanoTime()
                    val tree = if (i == 0) nodes else observe { resolve(it) != null }
                    val action = tree?.let(resolve)
                    if (tree == null || action == null) {
                        steps += failed(command, steps.size + 1, began, "target missing or ambiguous")
                        return steps
                    }
                    val verify = if (i == route.steps.lastIndex) route.arrived else null
                    steps += act(command, steps.size + 1, began, action, tree, verify = verify)
                    if (!steps.last().executed) return steps
                }
                if (route.steps.isEmpty()) {
                    steps += act(command, steps.size + 1, start, AgentAction.Answer("Composer already open"), nodes)
                }
                continue
            }
            val index = steps.size + 1
            val fast = FastPath.match(clause, nodes)
            val step = if (fast != null) act(command, index, start, fast, nodes) else null
            steps += when {
                signals.stopped() -> step ?: failed(command, index, start, "stopped")
                step != null && (step.executed || fast !is AgentAction.OpenApp) -> step
                FastPath.isWriteRequest(clause) -> failed(command, index, start, "no unique write target")
                FastPath.isQuestion(clause) -> answer(command, clause, index, start, nodes)
                else -> routeWithModel(command, clause, index, start, nodes)
            }
            if (!steps.last().executed) break
        }
        return steps
    }

    private suspend fun observe(ready: (List<UiNode>) -> Boolean): List<UiNode>? {
        val start = System.nanoTime()
        while (!signals.stopped()) {
            val nodes = port.captureTree()
            if (ready(nodes)) return nodes
            if (!settle || elapsed(start) >= StandardEval.FAST_PATH_BUDGET_MS) break
            delay(100)
        }
        return null
    }

    private suspend fun answer(
        command: String, clause: String, index: Int, start: Long, nodes: List<UiNode>,
    ): StepLog {
        if (FastPath.needsPixels(clause, nodes)) {
            if (!vision.configured) return failed(command, index, start, "no visual evidence")
            signals.overlay("Vision fallback", clause, null)
            val reply = vision.ask(clause, UiTreeCompactor.serialize(nodes))
            if (reply.error != null || AnswerText.isEcho(reply.text, clause)) {
                return failed(command, index, start, "vision answer unavailable", Paths.VLM)
            }
            return act(command, index, start, AgentAction.Answer(reply.text.trim()), nodes, Paths.VLM)
        }
        // Quote the evidence. Neither model tool calls nor invented prose can answer a tree question.
        val labels = nodes.map { it.label.take(80) }.filter { it.isNotBlank() && !AnswerText.isEcho(it, clause) }
            .distinct().take(8)
        if (!FastPath.isScreenQuestion(clause) || labels.isEmpty()) {
            return failed(command, index, start, "no supported answer")
        }
        return act(command, index, start, AgentAction.Answer(labels.joinToString(" · ")), nodes)
    }

    private suspend fun routeWithModel(
        command: String, clause: String, index: Int, start: Long, nodes: List<UiNode>,
    ): StepLog {
        if (!model.ready) return failed(command, index, start, "model not ready", model.id)
        if (nodes.isEmpty()) return failed(command, index, start, "empty tree")
        val input = Observation(clause, nodes, port.keyboardUp())
        signals.overlay("Selecting", clause, null)
        val reply = model.select(input)
        val action = reply.action
        val ttft = reply.ttftMs ?: 0L
        if (action == null || action !in input.candidates || signals.stopped() || nodes != port.captureTree()) {
            return failed(command, index, start, "no safe action on this screen", model.id, ttft)
        }
        return act(command, index, start, action, nodes, model.id, ttft)
    }

    private suspend fun act(
        command: String, index: Int, start: Long, action: AgentAction, nodes: List<UiNode>,
        path: String = Paths.FAST, ttft: Long = 0,
        verify: ((List<UiNode>) -> Boolean)? = null,
    ): StepLog {
        var confirmation = 0L
        fun log(result: ExecResult): StepLog {
            val total = elapsed(start)
            return StepLog(
                command, index, path, action.display(), action.tool, action.args, ttft, total, result.ok,
                result.ok && (path != Paths.FAST || total - confirmation < StandardEval.FAST_PATH_BUDGET_MS),
                result.detail.ifBlank { action.display() }, confirmation,
            )
        }
        if (action is AgentAction.Tap && nodes.none { it.id == action.nodeId && it.clickable }) {
            return log(ExecResult(false, "not a button"))
        }
        if (signals.stopped()) return log(ExecResult(false, "stopped"))
        var current = nodes
        if (WriteActionSafeguard.requiresConfirm(action, nodes)) {
            val since = System.nanoTime()
            val target = (action as? AgentAction.Tap)?.let { tap -> nodes.single { it.id == tap.nodeId } }
            val preview = target?.let { it.label.ifBlank { it.viewId } } ?: action.display()
            val allowed = signals.confirm(action, preview)
            confirmation = elapsed(since)
            if (!allowed || signals.stopped()) return log(ExecResult(false, "cancelled"))
            // A valid ID in a new observation can point to a different recipient or draft.
            current = port.captureTree()
            if (current != nodes) return log(ExecResult(false, "screen changed during confirmation"))
        }
        if (signals.stopped()) return log(ExecResult(false, "stopped"))
        if (action is AgentAction.Answer) return log(ExecResult(true, action.text))
        signals.overlay(if (path == Paths.FAST) "Fast path" else "Selecting", action.display(), null)
        val result = port.execute(action, current)
        if (result.ok && verify != null && observe(verify) == null) {
            return log(ExecResult(false, "destination not verified"))
        }
        return log(result)
    }

    private fun failed(
        command: String, index: Int, start: Long, reason: String, path: String = Paths.FAST, ttft: Long = 0,
    ) = StepLog(command, index, path, "none", "", emptyMap(), ttft, elapsed(start), false, false,
        if (signals.stopped()) "stopped" else reason)

    private fun elapsed(start: Long) = (System.nanoTime() - start) / 1_000_000L
}
