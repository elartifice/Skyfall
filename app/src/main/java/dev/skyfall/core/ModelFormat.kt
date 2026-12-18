package dev.skyfall.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/** What a model is asked: one goal, one screen, and what was already done for that goal. */
data class StepRequest(
    val goal: String,
    val screen: Screen,
    val history: List<String> = emptyList(),
)

sealed class Decision {
    data class Act(val action: AgentAction) : Decision()
    /** The model says the goal is already met. */
    data object Done : Decision()
    data class Invalid(val reason: String) : Decision()
}

/**
 * How to talk to one family of models: build the prompt, read the reply.
 * Everything a model says comes back as an [AgentAction] on an element of the
 * screen it was shown, so the safeguard, the executor and the log are the same
 * for a text model that picks an id and a vision model that points at pixels.
 */
interface ModelFormat {
    val wantsScreenshot: Boolean
    fun prompt(request: StepRequest, screenshot: ByteArray? = null): ModelPrompt
    fun parse(raw: String, screen: Screen): Decision
}

/**
 * The model as a selector. It is shown a numbered list and answers with one
 * short line, usually three tokens. It never writes coordinates, and for a
 * question it points at the elements that hold the answer instead of writing
 * prose, so the answer shown to the user is always text that is on the screen.
 */
object TreeSelectFormat : ModelFormat {
    override val wantsScreenshot = false

    val system: String = """
        You operate an Android phone. You get the screen as a numbered list and a goal.
        Reply with exactly one line, the next action:
        tap <id>
        type <id> "<text>"
        scroll up
        scroll down
        back
        open "<app name>"
        read <id> <id>
        done
        Use tap for buttons, tabs and rows. Use type only on a field.
        For a question, use read with the ids whose text is the answer.
        Use done when the goal is already complete. Only use ids from the list. No other words.
    """.trimIndent()

    /**
     * One example per kind of reply. None of them uses an app or a screen from
     * [ModelBench], so the benchmark never asks for an answer it was just shown.
     */
    val shots: List<Shot> = listOf(
        Shot(
            user = """
                app: Podcasts
                [1] text "Home"
                [2] item "The Daily Brief" — 24 min
                [3] button "Play The Daily Brief"
                [4] item "Home" {selected}
                [5] item "Search"
                [6] item "Library"
                goal: go to my library
            """.trimIndent(),
            model = "tap 6",
        ),
        Shot(
            user = """
                app: Messages · keyboard up
                [1] button "Navigate up"
                [2] text "Ana"
                [3] text "See you at 8?"
                [4] field "Text message" {focused}
                [5] button "Send SMS"
                goal: reply sounds good
            """.trimIndent(),
            model = "type 4 \"sounds good\"",
        ),
        Shot(
            user = """
                app: Weather
                [1] button "Search for a city"
                [2] text "Lisbon"
                [3] text "21°"
                [4] text "Partly cloudy"
                [5] item "Hourly forecast"
                goal: what is the temperature?
            """.trimIndent(),
            model = "read 3",
        ),
        Shot(
            user = """
                app: Photos
                [1] button "Search"
                [2] item "Photos" {selected}
                [3] item "Collections"
                goal: open the calculator
            """.trimIndent(),
            model = "open \"Calculator\"",
        ),
    )

    override fun prompt(request: StepRequest, screenshot: ByteArray?): ModelPrompt = ModelPrompt(
        system = system,
        shots = shots,
        user = user(request),
        grammar = grammar(request.screen),
    )

    fun user(request: StepRequest): String = buildString {
        val tree = UiTreeCompactor.serialize(request.screen)
        append(tree.ifBlank { "(empty screen)" })
        append("\ngoal: ").append(request.goal.trim())
        if (request.history.isNotEmpty()) {
            append("\nalready done: ").append(request.history.joinToString("; "))
        }
    }

    /** Only the ids in the prompt can be produced, so a made-up id is not a possible output. */
    fun grammar(screen: Screen): String {
        val shown = UiTreeCompactor.shown(screen).map { it.id }
        val id = if (shown.isEmpty()) "[0-9]{1,3}" else shown.joinToString("|", "(", ")")
        return "(tap $id|type $id \"[^\"\\n]*\"|scroll (up|down)|back|open \"[^\"\\n]*\"|read $id( $id)*|done)"
    }

    private val tapLine = Regex("""^tap\s+\[?(\d+)\]?$""", RegexOption.IGNORE_CASE)
    private val typeLine = Regex("""^type\s+\[?(\d+)\]?\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val scrollLine = Regex("""^scroll\s+(up|down)$""", RegexOption.IGNORE_CASE)
    private val openLine = Regex("""^open\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val readLine = Regex("""^read((?:\s+\[?\d+\]?)+)$""", RegexOption.IGNORE_CASE)
    private val answerLine = Regex("""^answer\s+(.+)$""", RegexOption.IGNORE_CASE)

    override fun parse(raw: String, screen: Screen): Decision {
        val line = raw.lineSequence()
            .map { it.trim().trim('`').trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.trimEnd('.')
            ?: return Decision.Invalid("empty reply")
        if (line.equals("done", ignoreCase = true)) return Decision.Done
        if (line.equals("back", ignoreCase = true)) return Decision.Act(AgentAction.Back)
        scrollLine.matchEntire(line)?.let { return Decision.Act(AgentAction.Scroll(it.groupValues[1].lowercase())) }
        tapLine.matchEntire(line)?.let { match ->
            val id = match.groupValues[1].toIntOrNull() ?: return Decision.Invalid("bad id")
            val node = screen.node(id) ?: return Decision.Invalid("id $id is not on the screen")
            return Decision.Act(AgentAction.Tap(node.id))
        }
        typeLine.matchEntire(line)?.let { match ->
            val id = match.groupValues[1].toIntOrNull() ?: return Decision.Invalid("bad id")
            val node = screen.node(id) ?: return Decision.Invalid("id $id is not on the screen")
            if (!node.editable) return Decision.Invalid("id $id is not a field")
            // A reply that hit the token limit ends mid-sentence. Half a message must not be typed.
            val quoted = match.groupValues[2].trim()
            if (quoted.startsWith("\"") && (quoted.length < 2 || !quoted.endsWith("\""))) {
                return Decision.Invalid("the reply was cut off")
            }
            return Decision.Act(AgentAction.Type(node.id, CommandParser.unquote(quoted)))
        }
        readLine.matchEntire(line)?.let { match ->
            val ids = Regex("""\d+""").findAll(match.groupValues[1]).mapNotNull { it.value.toIntOrNull() }.toList()
            val nodes = ids.map { screen.node(it) ?: return Decision.Invalid("id $it is not on the screen") }
            val text = nodes.map { it.label }.filter { it.isNotBlank() }.distinct().joinToString(" · ")
            if (text.isBlank()) return Decision.Invalid("nothing to read at ${ids.joinToString()}")
            return Decision.Act(AgentAction.Answer(text))
        }
        openLine.matchEntire(line)?.let { match ->
            val name = CommandParser.unquote(match.groupValues[1])
            if (name.isEmpty()) return Decision.Invalid("no app name")
            return Decision.Act(AgentAction.OpenApp(name))
        }
        answerLine.matchEntire(line)?.let { match ->
            val text = CommandParser.unquote(match.groupValues[1])
            if (text.isEmpty()) return Decision.Invalid("empty answer")
            return Decision.Act(AgentAction.Answer(text))
        }
        return Decision.Invalid("not an action")
    }
}

/**
 * Reads the reply of a screenshot GUI model: some reasoning, then one JSON
 * action that points at pixels. Sico-GUI, GUI-Owl and Holo all answer in this
 * shape with different tag and key names, so this accepts the common spellings
 * and takes the last JSON object in the reply that names an action.
 *
 * A point is snapped to the accessibility node under it. The tap then goes
 * through the same node id as every other tap, which is what lets the Send
 * safeguard see that the model is about to press "Send".
 *
 * [prompt] is a neutral default. A model card's exact system prompt and image
 * size belong in the subclass or instance that is wired to a real runtime.
 */
open class PointActionFormat(
    /** Models report points on a fixed grid whatever the image size. Sico-GUI uses 0 to 1000. */
    private val grid: Int = 1000,
) : ModelFormat {
    override val wantsScreenshot = true

    override fun prompt(request: StepRequest, screenshot: ByteArray?): ModelPrompt = ModelPrompt(
        system = "You are a GUI agent on an Android phone. Look at the screenshot and output the next action for the task.",
        shots = emptyList(),
        user = buildString {
            append("Task: ").append(request.goal.trim())
            if (request.history.isNotEmpty()) {
                append("\nPrevious steps: ").append(request.history.joinToString("; "))
            }
        },
        image = screenshot,
    )

    override fun parse(raw: String, screen: Screen): Decision {
        val action = lastAction(raw) ?: return Decision.Invalid("no action")
        val name = text(action, "action", "action_type", "type", "name")?.lowercase()?.replace('-', '_')
            ?: return Decision.Invalid("action has no name")
        return when (name) {
            "tap", "click", "press", "touch", "long_press" -> {
                val (x, y) = point(action, screen) ?: return Decision.Invalid("tap has no point")
                val node = screen.nodeAt(x, y)
                Decision.Act(if (node != null) AgentAction.Tap(node.id) else AgentAction.TapPoint(x, y))
            }
            "type", "input", "input_text", "type_text" -> {
                val typed = text(action, "text", "content", "value") ?: return Decision.Invalid("type has no text")
                val at = point(action, screen)?.let { (x, y) -> screen.nodeAt(x, y) }?.takeIf { it.editable }
                val fields = screen.nodes.filter { it.editable }
                val field = at ?: fields.firstOrNull { it.focused } ?: fields.singleOrNull()
                    ?: return Decision.Invalid("no field to type into")
                Decision.Act(AgentAction.Type(field.id, typed))
            }
            "scroll", "swipe" -> {
                // "scroll down" shows what is further down the page; a finger swiping up does the same.
                val direction = text(action, "direction")?.lowercase() ?: return Decision.Invalid("scroll has no direction")
                val down = if (name == "swipe") direction == "up" else direction == "down"
                val up = if (name == "swipe") direction == "down" else direction == "up"
                when {
                    down -> Decision.Act(AgentAction.Scroll("down"))
                    up -> Decision.Act(AgentAction.Scroll("up"))
                    else -> Decision.Invalid("scroll $direction is not supported")
                }
            }
            "navigate", "system_button", "press_key", "key" -> {
                when (text(action, "target", "button", "key", "direction", "value")?.lowercase()) {
                    "back" -> Decision.Act(AgentAction.Back)
                    else -> Decision.Invalid("only back is supported")
                }
            }
            "back", "navigate_back", "press_back" -> Decision.Act(AgentAction.Back)
            "open", "open_app", "launch", "launch_app" -> {
                val app = text(action, "app", "app_name", "name", "text") ?: return Decision.Invalid("open has no app")
                Decision.Act(AgentAction.OpenApp(app))
            }
            "answer" -> {
                val said = text(action, "text", "answer", "content") ?: return Decision.Invalid("empty answer")
                Decision.Act(AgentAction.Answer(said))
            }
            "done", "finish", "finished", "complete", "terminate", "status" -> Decision.Done
            else -> Decision.Invalid("unknown action $name")
        }
    }

    /** Reasoning may contain braces too, so the action is the last object that names one. */
    private fun lastAction(raw: String): JsonObject? {
        var found: JsonObject? = null
        var index = 0
        while (index < raw.length) {
            if (raw[index] != '{') {
                index++
                continue
            }
            val end = balancedEnd(raw, index)
            if (end < 0) break
            val parsed = runCatching { JsonParser.parseString(raw.substring(index, end + 1)) }.getOrNull()
            if (parsed != null && parsed.isJsonObject) {
                val obj = parsed.asJsonObject
                val nested = obj.get("arguments")?.takeIf { it.isJsonObject }?.asJsonObject
                val candidate = if (nested != null && obj.has("name")) {
                    nested.apply { if (!has("action")) add("action", obj.get("name")) }
                } else {
                    obj
                }
                if (listOf("action", "action_type", "type", "name").any { candidate.has(it) }) found = candidate
            }
            index = end + 1
        }
        return found
    }

    private fun balancedEnd(raw: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (inString) {
                when {
                    escape -> escape = false
                    c == '\\' -> escape = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun text(obj: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val value = obj.get(key) ?: continue
            if (value.isJsonPrimitive) return value.asString.trim().takeIf { it.isNotEmpty() }
        }
        return null
    }

    /** A point as [x, y], {"x":..,"y":..}, or the centre of a [left, top, right, bottom] box. */
    private fun point(obj: JsonObject, screen: Screen): Pair<Int, Int>? {
        val holder = listOf("coordinate", "coordinates", "point", "position", "bbox", "box")
            .firstNotNullOfOrNull { obj.get(it) }
        val numbers: List<Double> = when {
            holder != null && holder.isJsonArray -> holder.asJsonArray.mapNotNull { number(it) }
            holder != null && holder.isJsonObject -> listOfNotNull(number(holder.asJsonObject.get("x")), number(holder.asJsonObject.get("y")))
            else -> listOfNotNull(number(obj.get("x")), number(obj.get("y")))
        }
        val (gx, gy) = when (numbers.size) {
            2 -> numbers[0] to numbers[1]
            4 -> (numbers[0] + numbers[2]) / 2 to (numbers[1] + numbers[3]) / 2
            else -> return null
        }
        if (screen.width <= 0 || screen.height <= 0 || gx < 0 || gy < 0 || gx > grid || gy > grid) return null
        val x = (gx / grid * screen.width).toInt().coerceIn(0, screen.width - 1)
        val y = (gy / grid * screen.height).toInt().coerceIn(0, screen.height - 1)
        return x to y
    }

    private fun number(element: JsonElement?): Double? {
        if (element == null || !element.isJsonPrimitive) return null
        return runCatching { element.asDouble }.getOrNull()?.takeIf { it.isFinite() }
    }
}

/**
 * A free-text answer must be supported by the screen. Numbers and quoted
 * words are where a small model invents things (a price, a time, a menu item),
 * so each one has to appear in the tree.
 */
object Grounding {
    private val numbers = Regex("""\d+(?:[.,:]\d+)*""")
    private val quoted = Regex("""["“]([^"”]{2,})["”]""")

    /** The parts of [answer] that are not on [screen]. Empty means grounded. */
    fun unsupported(answer: String, screen: Screen): List<String> {
        val seen = Words.norm(screen.nodes.joinToString(" ") { "${it.text} ${it.contentDescription}" })
        val digits = screen.nodes.flatMap { node ->
            numbers.findAll("${node.text} ${node.contentDescription}").map { it.value }.toList()
        }.toSet()
        val missing = ArrayList<String>()
        numbers.findAll(answer).forEach { if (it.value !in digits) missing += it.value }
        quoted.findAll(answer).forEach { match ->
            val words = Words.norm(match.groupValues[1])
            if (words.isNotEmpty() && !seen.contains(words)) missing += match.groupValues[1]
        }
        return missing.distinct()
    }
}
