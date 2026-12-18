package dev.skyfall.agent

import dev.skyfall.core.AgentAction
import dev.skyfall.core.AnswerText
import dev.skyfall.core.AppEntry
import dev.skyfall.core.AppIndex
import dev.skyfall.core.CommandParser
import dev.skyfall.core.Control
import dev.skyfall.core.Decision
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.Grounding
import dev.skyfall.core.Intent
import dev.skyfall.core.ModelFormat
import dev.skyfall.core.ModelOutput
import dev.skyfall.core.Paths
import dev.skyfall.core.RawLog
import dev.skyfall.core.Resolver
import dev.skyfall.core.RunSignals
import dev.skyfall.core.Screen
import dev.skyfall.core.ScreenSummary
import dev.skyfall.core.StandardEval
import dev.skyfall.core.Step
import dev.skyfall.core.StepLog
import dev.skyfall.core.StepRequest
import dev.skyfall.core.TextModel
import dev.skyfall.core.TreeSelectFormat
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.VisionFallback
import dev.skyfall.core.Words
import dev.skyfall.core.WriteActionSafeguard
import kotlinx.coroutines.delay

/**
 * Runs one utterance as a plan of steps. Each step is a small loop:
 *
 *     observe the screen
 *     resolve the step on it, without a model    (fast path)
 *     if it is not there yet, wait for the last action to land and look again
 *     only then ask the model to pick an element
 *     hold a write action for the cancel window, act, let the screen settle
 *
 * The model is the fallback for the step, never for the whole command, and
 * whatever it answers is checked against the screen before anything is shown
 * or tapped.
 */
class SkyfallAgent(
    private val port: DevicePort,
    private val model: TextModel,
    private val vision: VisionFallback,
    private val signals: RunSignals,
    private val format: ModelFormat = TreeSelectFormat,
    private val pace: Pace = Pace(),
) {
    /**
     * How patient the agent is with the phone. [polls] looks, [pollMs] apart,
     * for a step's target to appear after the previous action (about 4 s), and
     * [settlePolls] looks for the screen to react to an action at all.
     */
    data class Pace(val polls: Int = 32, val pollMs: Long = 125, val settlePolls: Int = 6) {
        companion object {
            /** For tests: the same loops with no sleeping. */
            val NONE = Pace(polls = 6, pollMs = 0, settlePolls = 0)
        }
    }

    suspend fun run(utterance: String): List<StepLog> {
        val command = utterance.trim()
        if (command.isEmpty()) return emptyList()
        val apps = port.apps()
        val plan = CommandParser.parse(command) { name -> AppIndex.find(name, apps)?.exact == true }
        val logs = ArrayList<StepLog>()
        var previous: Step? = null
        for (step in plan) {
            if (signals.stopped()) break
            val ran = runStep(command, step, previous, logs.size + 1, apps)
            logs += ran
            if (ran.lastOrNull()?.executed != true) break
            previous = step
        }
        return logs
    }

    private suspend fun runStep(
        command: String,
        step: Step,
        previous: Step?,
        index: Int,
        apps: List<AppEntry>,
    ): List<StepLog> {
        val out = ArrayList<StepLog>()
        val waitStart = System.nanoTime()
        var screen = port.observe()
        var action = Resolver.resolve(step.intent, screen, apps)
        if (action == null && previous != null && canAppear(step.intent)) {
            // The previous action is still landing. An app that was just launched gets twice as long.
            val polls = if (previous.intent is Intent.Launch || previous.intent is Intent.Open) pace.polls * 2 else pace.polls
            var poll = 0
            while (action == null && poll < polls && !signals.stopped()) {
                poll++
                if (poll == pace.polls / 3) pressAgain(command, previous, index, screen, apps)?.let { out += it }
                delay(pace.pollMs)
                screen = port.observe()
                action = Resolver.resolve(step.intent, screen, apps)
            }
        }
        val waitMs = elapsedMs(waitStart)
        when {
            action != null -> out += act(command, index + out.size, Paths.FAST, action, screen, waitMs)
            signals.stopped() -> out += failed(command, index + out.size, Paths.FAST, "stopped", screen, waitMs)
            else -> out += viaModel(command, step, index + out.size, screen, waitMs)
        }
        return out
    }

    /**
     * Some controls take two presses: X's compose button opens a small menu
     * before it opens the editor. If the next step still has nothing to act on
     * and the same control is still there, press it once more. A control that
     * sends or deletes is never pressed twice.
     */
    private suspend fun pressAgain(
        command: String,
        previous: Step,
        index: Int,
        screen: Screen,
        apps: List<AppEntry>,
    ): StepLog? {
        val intent = previous.intent as? Intent.Press ?: return null
        if (intent.control == Control.SEND) return null
        val again = Resolver.resolve(intent, screen, apps) as? AgentAction.Tap ?: return null
        if (screen.node(again.nodeId)?.let { WriteActionSafeguard.commits(it) } != false) return null
        return act(command, index, Paths.FAST, again, screen)
    }

    private suspend fun viaModel(
        command: String,
        step: Step,
        index: Int,
        first: Screen,
        waitMs: Long,
    ): List<StepLog> {
        val intent = step.intent
        // A model once typed the words "send message" into the chat. Sending is never improvised.
        if (intent is Intent.Press && intent.control == Control.SEND) {
            return listOf(failed(command, index, Paths.FAST, "no send button on this screen", first, waitMs))
        }
        val question = intent is Intent.Ask
        if (question && vision.configured && ScreenSummary.needsPixels(step.clause, first)) {
            return listOf(askVision(command, step.clause, first, index))
        }
        if (!model.ready) {
            if (question) return listOf(answerWithoutModel(command, step.clause, first, index, "model not ready"))
            return listOf(failed(command, index, model.id, "model not ready", first, waitMs))
        }
        val logs = ArrayList<StepLog>()
        val history = ArrayList<String>()
        var screen = first
        val turns = if (intent is Intent.Unknown) MAX_MODEL_ACTIONS else 1
        for (turn in 0 until turns) {
            signals.overlay(WORKING, step.clause, null)
            val shot = if (format.wantsScreenshot) port.screenshot() else null
            val output = model.generate(format.prompt(StepRequest(step.clause, screen, history), shot))
            val at = index + logs.size
            if (signals.stopped()) return logs + failed(command, at, model.id, "stopped", screen, waitMs, output)
            val decision = if (output.error != null) Decision.Invalid(output.error) else format.parse(output.text, screen)
            val problem = when (decision) {
                Decision.Done -> {
                    if (logs.isEmpty()) logs += failed(command, at, model.id, "the model found nothing to do", screen, waitMs, output)
                    return logs
                }
                is Decision.Invalid -> decision.reason
                is Decision.Act -> objection(decision.action, step, screen)
            }
            if (problem != null) {
                if (question) return logs + answerWithoutModel(command, step.clause, screen, at, problem, output)
                return logs + failed(command, at, model.id, RawLog.withRaw(problem, output.text), screen, waitMs, output)
            }
            var action = (decision as Decision.Act).action
            // The model chose the field. The words are typed exactly as they were said.
            if (intent is Intent.Type && intent.literal && action is AgentAction.Type) action = action.copy(text = intent.text)
            val log = act(command, at, model.id, action, screen, if (turn == 0) waitMs else 0, output)
            logs += log
            if (!log.executed || action is AgentAction.Answer) return logs
            history += say(action, screen)
            screen = port.observe()
        }
        return logs
    }

    /** Why a parsed model action must not run, or null when it may. */
    private fun objection(action: AgentAction, step: Step, screen: Screen): String? = when (action) {
        is AgentAction.Answer -> when {
            step.intent !is Intent.Ask && step.intent !is Intent.Unknown -> "answered instead of acting"
            AnswerText.isEcho(action.text, step.clause) -> "repeated the question"
            else -> Grounding.unsupported(action.text, screen).takeIf { it.isNotEmpty() }
                ?.let { "not on the screen: ${it.joinToString()}" }
        }
        is AgentAction.Tap -> if (screen.node(action.nodeId) == null) "node ${action.nodeId} is not on the screen" else null
        is AgentAction.Type -> when (screen.node(action.nodeId)?.editable) {
            null -> "node ${action.nodeId} is not on the screen"
            false -> "node ${action.nodeId} is not a field"
            // A model chooses where the words go. The words themselves are the user's.
            true -> if (Words.norm(step.clause).contains(Words.norm(action.text))) null else "typed words that were not said"
        }
        else -> null
    }

    /**
     * A question the model could not answer from the screen. Ask the vision
     * model if there is one; otherwise read the screen out as it is, which is
     * less than an answer but is never wrong.
     */
    private suspend fun answerWithoutModel(
        command: String,
        clause: String,
        screen: Screen,
        index: Int,
        reason: String,
        output: ModelOutput? = null,
    ): StepLog {
        if (vision.configured) return askVision(command, clause, screen, index)
        val summary = ScreenSummary.describe(screen)
            ?: return failed(command, index, model.id, RawLog.withRaw(reason, output?.text.orEmpty()), screen, 0, output)
        return act(command, index, Paths.FAST, AgentAction.Answer(summary), screen).copy(raw = output?.text.orEmpty())
    }

    private suspend fun askVision(command: String, clause: String, screen: Screen, index: Int): StepLog {
        signals.overlay(WORKING, clause, null)
        val answer = vision.ask(clause, UiTreeCompactor.serialize(screen))
        val text = answer.text.trim()
        val ok = answer.error == null && text.isNotBlank()
        return StepLog(
            command = command,
            step = index,
            path = Paths.VLM,
            action = if (ok) AgentAction.Answer(text).display() else "answer()",
            tool = "answer",
            args = if (ok) mapOf("text" to text) else emptyMap(),
            ttftMs = 0,
            totalMs = answer.totalMs,
            executed = ok,
            pass = ok,
            detail = answer.error ?: text,
            screen = screen,
        )
    }

    private suspend fun act(
        command: String,
        index: Int,
        path: String,
        action: AgentAction,
        screen: Screen,
        waitMs: Long = 0,
        output: ModelOutput? = null,
    ): StepLog {
        val started = System.nanoTime()
        var heldMs = 0L
        fun done(result: ExecResult) =
            log(command, index, path, action, screen, waitMs, output, elapsedMs(started) - heldMs, result)

        if (WriteActionSafeguard.requiresConfirm(action, screen)) {
            val preview = WriteActionSafeguard.preview(action, screen)
            signals.overlay(CONFIRM, preview, (WriteActionSafeguard.HOLD_MS / 1000).toInt())
            val holdStart = System.nanoTime()
            val allowed = signals.confirm(action, preview)
            heldMs = elapsedMs(holdStart)
            if (!allowed || signals.stopped()) return done(ExecResult(false, "cancelled"))
        }
        if (signals.stopped()) return done(ExecResult(false, "stopped"))
        val result = if (action is AgentAction.Answer) {
            ExecResult(action.text.isNotBlank(), action.text)
        } else {
            signals.overlay(WORKING, say(action, screen), null)
            port.execute(action, screen)
        }
        val finished = done(result)
        if (result.ok && action !is AgentAction.Answer) settle(screen)
        return finished
    }

    /** Returns as soon as the screen differs from [before], so the next step does not read the old one. */
    private suspend fun settle(before: Screen) {
        val was = signature(before)
        repeat(pace.settlePolls) {
            delay(pace.pollMs)
            if (signals.stopped() || signature(port.observe()) != was) return
        }
    }

    private fun signature(screen: Screen): String = buildString {
        append(screen.packageName).append(screen.keyboardUp)
        screen.nodes.forEach { append('|').append(it.label).append(it.selected).append(it.focused) }
    }

    private fun log(
        command: String,
        index: Int,
        path: String,
        action: AgentAction,
        screen: Screen,
        waitMs: Long,
        output: ModelOutput?,
        actMs: Long,
        result: ExecResult,
    ): StepLog {
        val total = (output?.totalMs ?: 0L) + actMs
        return StepLog(
            command = command,
            step = index,
            path = path,
            action = action.display(),
            tool = action.tool,
            args = action.args,
            ttftMs = output?.ttftMs ?: 0,
            totalMs = total,
            executed = result.ok,
            pass = result.ok && (path != Paths.FAST || total < StandardEval.FAST_PATH_BUDGET_MS),
            detail = result.detail.ifBlank { action.display() },
            waitMs = waitMs,
            raw = output?.text.orEmpty(),
            screen = screen,
        )
    }

    private fun failed(
        command: String,
        index: Int,
        path: String,
        detail: String,
        screen: Screen,
        waitMs: Long,
        output: ModelOutput? = null,
    ): StepLog = StepLog(
        command = command,
        step = index,
        path = path,
        action = "none",
        tool = "",
        args = emptyMap(),
        ttftMs = output?.ttftMs ?: 0,
        totalMs = output?.totalMs ?: 0,
        executed = false,
        pass = false,
        detail = detail,
        waitMs = waitMs,
        raw = output?.text.orEmpty(),
        screen = screen,
    )

    private fun canAppear(intent: Intent): Boolean =
        intent is Intent.Open || intent is Intent.Tap || intent is Intent.Press || intent is Intent.Type

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000L

    companion object {
        /** A goal the parser did not understand gets this many model actions before the agent stops. */
        const val MAX_MODEL_ACTIONS = 3
        const val WORKING = "Working"
        const val CONFIRM = "Confirm"

        /** An action in words, for the pill and for the model's "already done" line. */
        fun say(action: AgentAction, screen: Screen): String = when (action) {
            is AgentAction.Tap -> "Tap ${screen.node(action.nodeId)?.title.orEmpty().ifBlank { "#${action.nodeId}" }}"
            is AgentAction.TapPoint -> "Tap at ${action.x}, ${action.y}"
            is AgentAction.Type -> "Type “${action.text}”"
            is AgentAction.Scroll -> "Scroll ${action.direction}"
            AgentAction.Back -> "Go back"
            is AgentAction.OpenApp -> "Open ${action.name}"
            is AgentAction.OpenSettings -> "Open settings"
            is AgentAction.Answer -> action.text
        }
    }
}
