package dev.skyfall.core

import kotlin.math.exp
import kotlin.math.ln

/**
 * Prompt 2 and the act-or-defer rule from andy_select.py for
 * andy-select-v2-2b-Q4_K_M.gguf. The native runtime only returns token log-probabilities.
 */
object AndySelect {
    const val TEMPERATURE = 0.9070068176689573
    const val TAU = 0.44940582353426284
    private const val MAX_ELEMENTS = 80
    private const val MODEL_NODE_LIMIT = 40
    private val flags = listOf("click", "edit", "scroll", "check", "checked", "selected", "focused")

    private const val SYSTEM =
        "You control an Android phone for the user. Choose the single next action that best advances " +
            "the user's goal on the current screen.\n" +
            "Reply with exactly one JSON object copied from the allowed actions, and nothing else.\n" +
            "Actions: tap an element, type into a text field (the text itself is filled in later), scroll the " +
            "screen up/down/left/right, go back, go home, open an app, wait for loading, done when the goal is " +
            "complete, or handoff to ask the user when you cannot proceed.\n" +
            "Example reply format: {\"op\":\"tap\",\"id\":0}"

    data class Element(
        val id: Int,
        val cls: String,
        val text: String = "",
        val res: String = "",
        val flags: List<String> = emptyList(),
        val depth: Int = 0,
        val bounds: Bounds = Bounds(),
    )

    data class Candidate(
        val op: String,
        val id: Int? = null,
        val dir: String? = null,
        val app: String? = null,
    ) {
        fun json(): String = buildString {
            append("{\"op\":").append(quote(op))
            if (id != null) append(",\"id\":").append(id)
            if (dir != null) append(",\"dir\":").append(quote(dir))
            if (app != null) append(",\"app\":").append(quote(app))
            append('}')
        }
    }

    data class Pick(val candidate: Candidate?, val confidence: Double, val acted: Boolean)

    /**
     * The deterministic matcher can inspect long feeds. Keep the CPU selector
     * bounded without hiding competing actions or renumbering screen IDs.
     * An empty result tells the caller to defer, not choose from a partial set.
     */
    fun modelNodes(nodes: List<UiNode>): List<UiNode> {
        val active = nodes.filter { it.enabled }
        if (active.size <= MODEL_NODE_LIMIT) return active
        fun control(node: UiNode) = node.clickable || node.editable || node.scrollable
        if (active.count(::control) > MODEL_NODE_LIMIT) return emptyList()
        val keep = active.sortedBy {
            when {
                control(it) -> 0
                it.selected || it.focused || it.checked -> 1
                else -> 2
            }
        }.take(MODEL_NODE_LIMIT).map { it.id }.toSet()
        return active.filter { it.id in keep }
    }

    fun fromNodes(nodes: List<UiNode>): List<Element> = nodes.map { node ->
        val flagList = buildList {
            if (node.clickable) add("click")
            if (node.editable) add("edit")
            if (node.scrollable) add("scroll")
            if (node.checked) add("checked")
            if (node.selected) add("selected")
            if (node.focused) add("focused")
        }
        Element(
            id = node.id,
            cls = node.className.ifBlank { "View" },
            text = node.label,
            res = node.resourceId.substringAfterLast('/'),
            flags = flagList,
            depth = node.depth,
            bounds = node.bounds,
        )
    }

    /** Taps and, when [typedText] is known, type targets. Text is filled in by the caller. */
    fun candidates(nodes: List<UiNode>, typedText: String?, openApp: String?): List<Candidate> {
        val taps = nodes.filter { it.clickable }.map { Candidate("tap", id = it.id) }
        val types = if (typedText.isNullOrBlank()) {
            emptyList()
        } else {
            nodes.filter { it.editable }.map { Candidate("type", id = it.id) }
        }
        val named = if (openApp.isNullOrBlank()) emptyList() else listOf(Candidate("open_app", app = openApp))
        return taps + types + named + listOf(
            Candidate("scroll", dir = "up"),
            Candidate("scroll", dir = "down"),
            Candidate("back"),
            Candidate("home"),
            Candidate("wait"),
            Candidate("done"),
            Candidate("handoff"),
        )
    }

    fun render(
        goal: String,
        app: String,
        history: List<String>,
        elements: List<Element>,
        candidates: List<Candidate>,
        previous: List<Element>? = null,
        first: Boolean = false,
    ): String {
        val lines = ArrayList<String>()
        lines += "Goal: $goal"
        lines += "Current app: ${app.ifBlank { "unknown" }}"
        lines += if (history.isEmpty()) "Previous actions: none" else "Previous actions:"
        history.takeLast(6).forEachIndexed { index, item -> lines += "${index + 1}. $item" }
        val needed = candidates.mapNotNull { it.id }.toSet()
        val keep = LinkedHashSet<Int>()
        elements.filter { it.id in needed }.forEach { keep += it.id }
        for (element in elements) {
            if (keep.size >= MAX_ELEMENTS) break
            keep += element.id
        }
        val shown = elements.filter { it.id in keep }
        val width = elements.map { it.bounds.right }.maxOrNull() ?: 0
        val height = elements.map { it.bounds.bottom }.maxOrNull() ?: 0
        lines += screenLine(elements, previous, first)
        lines += "Screen elements (@x,y = centre, % of screen width,height):"
        shown.forEach { lines += elementLine(it, where(it, width, height)) }
        if (elements.size > shown.size) lines += "... ${elements.size - shown.size} more elements not shown"
        lines += "Allowed actions:"
        candidates.forEach { lines += it.json() }
        val user = lines.joinToString("\n")
        return "<|im_start|>system\n$SYSTEM<|im_end|>\n<|im_start|>user\n$user<|im_end|>\n" +
            "<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    fun decide(logprobs: DoubleArray, candidates: List<Candidate>, temperature: Double = TEMPERATURE, tau: Double = TAU): Pick {
        // A missing candidate changes every probability in this closed set. Never
        // renormalize around one failed decode, or accept an invalid backend reply.
        if (logprobs.isEmpty() || logprobs.size != candidates.size ||
            logprobs.any { !it.isFinite() || it <= -1e30 } ||
            temperature <= 0.0 || !temperature.isFinite() || tau !in 0.0..1.0
        ) {
            return Pick(null, 0.0, acted = false)
        }
        val scaled = DoubleArray(logprobs.size) { logprobs[it] / temperature }
        val shift = scaled.max()
        var sum = 0.0
        val weights = DoubleArray(scaled.size) {
            val w = exp(scaled[it] - shift)
            sum += w
            w
        }
        var best = 0
        for (i in weights.indices) if (weights[i] > weights[best]) best = i
        val confidence = if (sum <= 0.0) 0.0 else weights[best] / sum
        val chosen = candidates[best]
        val acted = confidence >= tau && chosen.op != "handoff"
        return Pick(chosen, confidence, acted)
    }

    fun toAction(candidate: Candidate, typedText: String): AgentAction? = when (candidate.op) {
        "tap" -> candidate.id?.let { AgentAction.Tap(it) }
        "type" -> {
            val id = candidate.id
            if (id == null || typedText.isBlank()) null else AgentAction.Type(id, typedText)
        }
        "scroll" -> candidate.dir?.let { AgentAction.Scroll(it) }
        "open_app" -> candidate.app?.let { AgentAction.OpenApp(it) }
        "back" -> AgentAction.Back
        "home" -> AgentAction.Home
        "done" -> AgentAction.Done
        else -> null
    }

    private fun elementLine(element: Element, where: String?): String {
        val parts = ArrayList<String>()
        parts += "[${element.id}]"
        parts += element.cls.ifBlank { "View" }
        val label = clip(element.text)
        if (label.isNotEmpty()) parts += quote(label)
        if (element.res.isNotBlank()) parts += "#${element.res}"
        if (where != null) parts += where
        val shown = flags.filter { it in element.flags }
        if (shown.isNotEmpty()) parts += "(" + shown.joinToString(",") + ")"
        return "  ".repeat(element.depth.coerceIn(0, 6)) + parts.joinToString(" ")
    }

    private fun where(element: Element, width: Int, height: Int): String? {
        val bounds = element.bounds
        if (bounds.isEmpty || width <= 0 || height <= 0) return null
        val x = (50.0 * (bounds.left + bounds.right) / width).toInt().coerceIn(0, 99)
        val y = (50.0 * (bounds.top + bounds.bottom) / height).toInt().coerceIn(0, 99)
        return "@$x,$y"
    }

    private fun screenLine(elements: List<Element>, previous: List<Element>?, first: Boolean): String {
        val change = when {
            first -> "first screen of the task"
            previous == null -> "change since the last action unknown"
            else -> {
                val distance = signatureDistance(elements, previous)
                (if (distance == 0.0) "unchanged" else if (distance < 0.3) "slightly changed" else "changed") +
                    " since the last action"
            }
        }
        val loading = elements.any { loading(it) }
        return "Screen: $change · ${elements.size} elements" + if (loading) " · loading indicator visible" else ""
    }

    private fun loading(element: Element): Boolean {
        val label = element.text.lowercase()
        val res = element.res.lowercase()
        return element.cls == "ProgressBar" || "progress" in res || "loading" in res ||
            "loading" in label || "please wait" in label
    }

    private fun signatureDistance(current: List<Element>, previous: List<Element>): Double {
        val a = signature(current)
        val b = signature(previous)
        val keys = a.keys + b.keys
        var inter = 0
        var union = 0
        for (key in keys) {
            val left = a[key] ?: 0
            val right = b[key] ?: 0
            inter += minOf(left, right)
            union += maxOf(left, right)
        }
        return 1.0 - inter.toDouble() / maxOf(1, union)
    }

    private fun signature(elements: List<Element>): Map<Triple<String, String, String>, Int> {
        val counts = HashMap<Triple<String, String, String>, Int>()
        for (element in elements) {
            val key = Triple(element.cls, element.text.take(40), element.res)
            counts[key] = (counts[key] ?: 0) + 1
        }
        return counts
    }

    private fun clip(value: String, limit: Int = 60): String {
        val collapsed = value.replace(Regex("\\s+"), " ").trim()
        return if (collapsed.length <= limit) collapsed else collapsed.take(limit - 1) + "…"
    }

    private fun quote(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(char)
            }
        }
        append('"')
    }

    /** Natural log of the sum of exp, for tests of the probability rule. */
    fun logSumExp(values: DoubleArray): Double {
        if (values.isEmpty()) return Double.NEGATIVE_INFINITY
        val shift = values.max()
        var sum = 0.0
        for (value in values) sum += exp(value - shift)
        return shift + ln(sum)
    }
}
