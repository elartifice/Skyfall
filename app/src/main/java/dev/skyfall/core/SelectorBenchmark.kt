package dev.skyfall.core

data class SelectionTrial(
    val goal: String,
    val expected: String,
    val actual: String?,
    val correct: Boolean,
    val totalMs: Long,
    val ttftMs: Long?,
    val prefillMs: Long?,
    val decodeMs: Long?,
    val encoderMs: Long?,
    val detail: String,
)

data class SelectionRun(
    val model: String,
    val backend: String,
    val trials: List<SelectionTrial> = emptyList(),
    val unavailable: String? = null,
) {
    val correctInBudget = trials.count { it.correct && it.totalMs <= SelectorBenchmark.BUDGET_MS }
    val meetsTarget = unavailable == null && trials.size == SelectorBenchmark.cases.size && correctInBudget >= 7
}

/** Fixed inputs, no DevicePort, no live user data and no execution. Measures model selection only. */
object SelectorBenchmark {
    const val BUDGET_MS = 3_000L
    data class Case(val input: Observation, val expected: AgentAction)

    private fun screen(pkg: String, vararg labels: String) = labels.mapIndexed { i, label ->
        val field = label.startsWith("=")
        val list = label.startsWith("~")
        UiNode(
            id = i + 1,
            className = if (field) "EditText" else if (list) "ListView" else "Button",
            text = label.trimStart('=', '~'),
            contentDescription = "",
            clickable = !list,
            editable = field,
            scrollable = list,
            packageName = pkg,
        )
    }

    private val clock = screen("com.google.android.deskclock", "Add alarm", "Alarm", "Clock", "Timer", "Stopwatch", "Bedtime")
    private val chats = screen(AppRoutes.WHATSAPP, "=Search", "Marco", "Marc", "Mark", "~Chats")
    private val thread = screen(AppRoutes.WHATSAPP, "Video call", "Attach", "=Message", "Send")
    private val home = screen(AppRoutes.X, "Search", "Messages", "Home", "New post")
    private val composer = screen(AppRoutes.X, "Discard", "Post", "=What's happening?", "Add photo")
    val cases = listOf(
        Case(Observation("open world clock", clock), AgentAction.Tap(3)),
        Case(Observation("open stopwatch", clock), AgentAction.Tap(5)),
        Case(Observation("open timers", clock), AgentAction.Tap(4)),
        Case(Observation("open alarms", clock), AgentAction.Tap(2)),
        Case(Observation("open Marc's chat", chats), AgentAction.Tap(3)),
        Case(Observation("open Mark's chat", chats), AgentAction.Tap(4)),
        Case(Observation("type how are you", thread, true, "how are you"), AgentAction.Type(3, "how are you")),
        Case(Observation("write a post on X", home), AgentAction.Tap(4)),
        Case(Observation("write a post on X saying Hello", composer, true, "Hello"), AgentAction.Type(3, "Hello")),
        Case(Observation("see more chats below", chats), AgentAction.Scroll("down")),
    )

    suspend fun run(
        model: ActionSelector, backend: String, stopped: () -> Boolean = { false },
    ): SelectionRun {
        if (!model.ready) return SelectionRun(model.id, backend, unavailable = "not ready")
        val results = mutableListOf<SelectionTrial>()
        for ((input, expected) in cases) {
            if (stopped()) break
            val start = System.nanoTime()
            val result = model.select(input)
            val total = (System.nanoTime() - start) / 1_000_000L
            results += SelectionTrial(
                input.goal, expected.display(), result.action?.display(), result.action == expected,
                total, result.ttftMs, result.prefillMs, result.decodeMs, result.encoderMs, result.detail,
            )
        }
        return SelectionRun(model.id, backend, results, if (stopped()) "stopped" else null)
    }
}
