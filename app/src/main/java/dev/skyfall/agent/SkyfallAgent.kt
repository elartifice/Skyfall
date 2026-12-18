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
import dev.skyfall.core.RunSignals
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
) {
    suspend fun run(utterance: String): List<StepLog> {
        val command = utterance.trim()
        if (command.isEmpty()) return emptyList()
        val clauses = FastPath.splitClauses(command)
        val steps = ArrayList<StepLog>()
        for ((index, clause) in clauses.withIndex()) {
            if (signals.stopped()) break
            val nodes = port.captureTree()
            val fast = FastPath.match(clause, nodes)
            val attempted = if (fast != null) {
                signals.overlay("Fast path", fast.display(), null)
                act(command, steps.size + 1, Paths.FAST, fast, nodes, ttftMs = 0, modelMs = 0)
            } else {
                null
            }
            // A fast-path miss (no app, no node, click failed) is not the end of the step.
            // Cancel and an explicit stop stay as the user left them.
            val step = if (attempted == null || missed(attempted)) {
                routeWithModel(command, clause, nodes, steps.size + 1)
            } else {
                attempted
            }
            steps += step
            if (!step.executed) break
            if (settle && index < clauses.lastIndex) {
                awaitNextClause(clauses[index + 1])
            }
        }
        return steps
    }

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

    private suspend fun routeWithModel(
        command: String,
        clause: String,
        nodes: List<UiNode>,
        stepIndex: Int,
    ): StepLog {
        val question = FastPath.isScreenQuestion(clause)
        if (vision.configured && FastPath.needsPixels(clause, nodes)) {
            return askVision(command, clause, nodes, stepIndex)
        }
        if (!model.ready) {
            if (question && vision.configured) return askVision(command, clause, nodes, stepIndex)
            return failed(command, stepIndex, Paths.GEMMA, "model not ready")
        }
        signals.overlay("Gemma 4 E2B", clause, null)
        val response = model.complete(
            RouterPrompt.system,
            RouterPrompt.user(clause, UiTreeCompactor.serialize(nodes)),
        )
        if (signals.stopped()) return failed(command, stepIndex, Paths.GEMMA, "stopped", response)
        val action = actionFrom(response, clause)
        if (action == null) {
            if (question && vision.configured) return askVision(command, clause, nodes, stepIndex)
            return failed(
                command,
                stepIndex,
                Paths.GEMMA,
                RawLog.withRaw(response.error ?: "no tool call", response.text),
                response,
            )
        }
        return act(command, stepIndex, Paths.GEMMA, action, nodes, response.ttftMs, response.totalMs)
    }

    private fun missed(step: StepLog): Boolean =
        !step.executed && step.detail != "cancelled" && step.detail != "stopped"

    private fun actionFrom(response: ModelResponse, clause: String): AgentAction? {
        val question = FastPath.isScreenQuestion(clause)
        for (call in response.calls) {
            val action = ToolCallParser.toAction(call)
            if (action is AgentAction.Answer && AnswerText.isEcho(action.text, clause)) continue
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
        val answer = vision.ask(clause, UiTreeCompactor.serialize(nodes))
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
        )
    }

    private suspend fun act(
        command: String,
        stepIndex: Int,
        path: String,
        action: AgentAction,
        nodes: List<UiNode>,
        ttftMs: Long,
        modelMs: Long,
    ): StepLog {
        val started = System.nanoTime()
        if (WriteActionSafeguard.requiresConfirm(action, nodes)) {
            signals.overlay("Confirm", action.display(), 5)
            val allowed = signals.confirm(action)
            if (!allowed || signals.stopped()) {
                return step(
                    command, stepIndex, path, action, ttftMs, modelMs, started,
                    ExecResult(false, "cancelled"),
                )
            }
        }
        if (signals.stopped()) {
            return step(
                command, stepIndex, path, action, ttftMs, modelMs, started,
                ExecResult(false, "stopped"),
            )
        }
        val result = if (action is AgentAction.Answer) {
            ExecResult(action.text.isNotBlank(), action.text)
        } else {
            signals.overlay(titleFor(path), action.display(), null)
            port.execute(action, nodes)
        }
        return step(command, stepIndex, path, action, ttftMs, modelMs, started, result)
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
        )
    }

    private fun failed(
        command: String,
        stepIndex: Int,
        path: String,
        detail: String,
        response: ModelResponse? = null,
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
    )

    private fun titleFor(path: String): String = when (path) {
        Paths.FAST -> "Fast path"
        Paths.VLM -> "Vision fallback"
        else -> "Gemma 4 E2B"
    }
}
