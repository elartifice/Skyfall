package dev.skyfall.core

data class BenchCase(
    val id: String,
    /** File name under assets/screens. */
    val screen: String,
    val goal: String,
    val expect: Expect,
)

sealed class Expect {
    /** A tap on the element with this title, description or resource name. */
    data class Tap(val target: String) : Expect()
    /** Typing [text] into the field with this resource name. */
    data class Type(val field: String, val text: String) : Expect()
    /** An answer that contains this text. */
    data class Read(val contains: String) : Expect()
}

data class BenchResult(
    val caseId: String,
    val goal: String,
    val model: String,
    val backend: String,
    val pass: Boolean,
    val action: String,
    val raw: String,
    val detail: String,
    val ttftMs: Long,
    val totalMs: Long,
    val promptTokens: Int,
    val outputTokens: Int,
    val prefillTokensPerSec: Double,
    val decodeTokensPerSec: Double,
)

/**
 * The same ten decisions for every model: a saved screen, a goal, and the
 * one right action. No app has to be open and nothing is tapped, so two models,
 * or CPU and GPU, can be compared on identical input, and a backend that
 * corrupts digits shows up as wrong ids.
 *
 * It measures the model alone. The live commands in [StandardEval] measure
 * the whole agent, where most steps never reach a model.
 */
object ModelBench {
    /** A text model is worth keeping at 7 of 10 right, each within 3 seconds. */
    const val PASS_CASES = 7
    const val STEP_BUDGET_MS = 3_000L

    val cases: List<BenchCase> = listOf(
        BenchCase("clock-world", "clock_alarms.tree", "open world clock", Expect.Tap("Clock")),
        BenchCase("clock-stopwatch", "clock_alarms.tree", "show the stopwatch", Expect.Tap("Stopwatch")),
        BenchCase("clock-first-alarm", "clock_alarms.tree", "what time is my first alarm?", Expect.Read("7:30")),
        BenchCase("chat-open", "whatsapp_chats.tree", "open Marc's chat", Expect.Tap("Marc")),
        BenchCase("chat-new", "whatsapp_chats.tree", "start a new chat", Expect.Tap("New chat")),
        BenchCase("chat-type", "whatsapp_chat.tree", "type how are you", Expect.Type("entry", "how are you")),
        BenchCase("chat-send", "whatsapp_chat_draft.tree", "send the message", Expect.Tap("Send")),
        BenchCase("x-compose", "x_home.tree", "write a new post", Expect.Tap("New post")),
        BenchCase("x-type", "x_compose.tree", "type hello from Skyfall", Expect.Type("tweet_text", "hello from Skyfall")),
        BenchCase("settings-battery", "settings_home.tree", "how much battery is left?", Expect.Read("64%")),
    )

    fun grade(
        case: BenchCase,
        screen: Screen,
        output: ModelOutput,
        format: ModelFormat,
        model: String,
        backend: String,
    ): BenchResult {
        val decision = if (output.error != null) Decision.Invalid(output.error) else format.parse(output.text, screen)
        val action = (decision as? Decision.Act)?.action
        val right = action != null && matches(case.expect, action, screen)
        val detail = when {
            decision is Decision.Invalid -> decision.reason
            decision is Decision.Done -> "said done"
            !right -> "wrong: expected ${case.expect}"
            output.totalMs > STEP_BUDGET_MS -> "right, but slower than ${STEP_BUDGET_MS} ms"
            else -> "ok"
        }
        return BenchResult(
            caseId = case.id,
            goal = case.goal,
            model = model,
            backend = backend,
            pass = right && output.totalMs <= STEP_BUDGET_MS,
            action = action?.display() ?: "none",
            raw = output.text,
            detail = detail,
            ttftMs = output.ttftMs,
            totalMs = output.totalMs,
            promptTokens = output.promptTokens,
            outputTokens = output.outputTokens,
            prefillTokensPerSec = output.prefillTokensPerSec,
            decodeTokensPerSec = output.decodeTokensPerSec,
        )
    }

    fun matches(expect: Expect, action: AgentAction, screen: Screen): Boolean = when (expect) {
        is Expect.Tap -> action is AgentAction.Tap && screen.node(action.nodeId)?.let { named(it, expect.target) } == true
        is Expect.Type -> action is AgentAction.Type &&
            screen.node(action.nodeId)?.idName == expect.field &&
            Words.norm(action.text) == Words.norm(expect.text)
        is Expect.Read -> action is AgentAction.Answer && action.text.contains(expect.contains, ignoreCase = true)
    }

    private fun named(node: UiNode, target: String): Boolean {
        val wanted = Words.norm(target)
        return Words.norm(node.title) == wanted || Words.norm(node.contentDescription) == wanted || node.idName == target
    }

    /** "gemma-4-e2b CPU: 4/10, median 6.1 s. Below the bar (7/10 within 3.0 s)." */
    fun verdict(results: List<BenchResult>): String {
        if (results.isEmpty()) return ""
        val passed = results.count { it.pass }
        val times = results.map { it.totalMs }.sorted()
        val median = times[times.size / 2]
        val first = results.first()
        val bar = "$PASS_CASES/${cases.size} within ${StepPhrase.duration(STEP_BUDGET_MS)}"
        val outcome = if (passed >= PASS_CASES) "Meets the bar" else "Below the bar"
        return "${first.model} ${first.backend}: $passed/${results.size}, median ${StepPhrase.duration(median)}. $outcome ($bar)."
    }
}
