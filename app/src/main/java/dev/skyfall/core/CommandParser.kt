package dev.skyfall.core

/** One thing to get done, and the words the user used for it. */
data class Step(val clause: String, val intent: Intent)

sealed class Intent {
    /** "open X": an app called X, or something called X on the screen. [Resolver] decides which. */
    data class Open(val target: String) : Intent()
    data class Launch(val app: String) : Intent()
    data class Tap(val target: String) : Intent()
    /** A control with a job, such as Send, whatever the app calls it. */
    data class Press(val control: Control) : Intent()
    /** [literal] text is typed whole. Otherwise a trailing "in <field>" may name the field. */
    data class Type(val text: String, val literal: Boolean = false) : Intent()
    data class Scroll(val direction: String) : Intent()
    data object Back : Intent()
    data class Settings(val action: String) : Intent()
    data class Ask(val question: String) : Intent()
    /** Not a shape this parser knows. The model gets the words. */
    data object Unknown : Intent()
}

/**
 * Controls that are the same job in every app. Resource names come first
 * because they survive a phone set to another language; labels are the fallback.
 * [commits] says whether pressing it sends something out of the phone, which is
 * what the cancel window is for. These few lines are the per-app knowledge in Skyfall.
 */
enum class Control(val viewIds: Set<String>, val labels: List<String>, val commits: Boolean) {
    SEND(
        viewIds = setOf("send", "send_button", "button_tweet", "send_message_button_icon", "compose_send"),
        // Not "reply": a feed has one under every post, and that one opens an editor.
        labels = listOf("send", "post", "enviar", "publicar"),
        commits = true,
    ),
    COMPOSE(
        viewIds = setOf("composer_write", "compose_button"),
        // Never "post" on its own: on a composer that is the button that publishes.
        labels = listOf("new post", "compose", "new tweet", "create post", "new chat", "new message"),
        commits = false,
    ),
}

/**
 * Turns an utterance into ordered steps without looking at the screen.
 * It only settles what the words mean. Which element, which field and
 * which app is [Resolver]'s job, against a live screen.
 */
object CommandParser {
    private const val VERBS =
        "tap|press|click|touch|hit|select|choose|pick|open|launch|start|go|show|switch|navigate|scroll|swipe|type|write|enter|send|post"
    private val options = setOf(RegexOption.IGNORE_CASE)

    private val filler = Regex(
        """^(?:(?:hey|ok|okay)\s+)?(?:skyfall(?:[,\s]+|$))?(?:(?:please|can you|could you|would you|i want to|i'd like to)\s+)*""",
        options,
    )
    private val clauseSplit = Regex(
        """\s*,?\s+(?:and\s+then|then|and)\s+(?=(?:$VERBS)\b)|\s*,\s*(?=(?:$VERBS)\b)""",
        options,
    )
    private val typing = Regex("""^(?:type|write|enter|input)\s""", options)
    private val sendTail = Regex(
        """\s*,?\s+(?:and\s+then|then|and)\s+((?:send|post|submit|publish)(?:\s+(?:it|this|that|now|(?:the\s+)?(?:message|post|tweet|reply)))?)[.!]?$""",
        options,
    )
    private val back = Regex("""^(?:(?:go|press|navigate|tap|hit)\s+)?back$""", options)
    private val scroll = Regex("""^(?:scroll|swipe)\s+(up|down)$""", options)
    private val send = Regex(
        """^(?:send|post|submit|publish)(?:\s+(?:it|this|that|now|(?:the\s+)?(?:message|post|tweet|reply)))?$""",
        options,
    )
    private val type = Regex("""^(?:type|write|enter|input)\s+(.+)$""", options)
    private val writeObject = Regex(
        """^(?:a|an|the|my)\s+(?:new\s+)?(?:post|tweet|message|email|e-mail|note|reply|comment|text|sms)\b""",
        options,
    )
    private val open = Regex(
        """^(open|launch|start|go\s+to|goto|show(?:\s+me)?|switch\s+to|navigate\s+to|take\s+me\s+to|bring\s+up|view)\s+(.+)$""",
        options,
    )
    private val tap = Regex("""^(?:tap|press|click|touch|hit|select|choose|pick)\s+(?:on\s+)?(.+)$""", options)
    private val question = Regex(
        """^(?:what|whats|what's|which|who|whose|where|when|why|how|is|are|tell\s+me|describe|read|summari[sz]e)\b""",
        options,
    )
    private val scope = Regex("""\s+(?:in|on|inside|within|from)\s+(?:the\s+)?""", options)
    private val article = Regex("""^(?:the|my|a|an)\s+""", options)
    private val appWord = Regex("""\s+(?:app|application)$""", options)
    private val placeWord = Regex("""\s+(?:tab|page|screen|section|button|icon|option|item|link)$""", options)
    private val chatWith = Regex("""^(?:chat|conversation|thread)\s+with\s+""", options)
    private val chatOf = Regex("""(?:['’]s|s['’])?\s+(?:chat|conversation|thread)$""", options)

    private val compose = Regex(
        """^(?:write|compose|draft|create|make|start)\s+(?:a\s+|an\s+)?(?:new\s+)?(post|tweet)\b(.*)$""",
        options,
    )
    private val saying = Regex("""(?:^|\s+)(?:saying|that\s+says|which\s+says|with\s+the\s+text|with\s+text)\s+|\s*:\s*""", options)
    private val composeApp = Regex("""^\s*(?:on|in|to)\s+(?:the\s+)?(.+?)(?:\s+app)?$""", options)
    private val postOn = Regex("""^(?:post|tweet)\s+(.+?)\s+(?:on|to)\s+(.+)$""", options)
    private val tweet = Regex("""^tweet\s+(.+)$""", options)

    fun parse(utterance: String, isApp: (String) -> Boolean = { false }): List<Step> {
        val cleaned = collapse(utterance).replace(filler, "")
        if (cleaned.isEmpty()) return emptyList()
        composePost(cleaned, isApp)?.let { return it }
        return clauses(cleaned).flatMap { clause(it, isApp) }
    }

    /**
     * Splits "open Clock and tap Stopwatch" into two commands. Words to be typed
     * are never split: "type come and go" is one message. The one thing that may
     * follow them is a closing "and send".
     */
    private fun clauses(command: String): List<String> {
        val out = ArrayList<String>()
        var rest = command
        while (true) {
            if (typing.containsMatchIn(rest)) {
                val tail = sendTail.find(rest)
                if (tail == null) {
                    out += rest
                } else {
                    out += rest.substring(0, tail.range.first)
                    out += tail.groupValues[1]
                }
                break
            }
            val cut = clauseSplit.find(rest)
            if (cut == null) {
                out += rest
                break
            }
            out += rest.substring(0, cut.range.first)
            rest = rest.substring(cut.range.last + 1)
        }
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** "write a post on X saying hello": open the app, start a post, type the words. It stops before Post. */
    private fun composePost(command: String, isApp: (String) -> Boolean): List<Step>? {
        // Words to be posted are kept as they were said, final full stop included.
        // Only a command with no text loses the one the recognizer may add: "Write a post on X."
        val bare = command.trimEnd('.', '!')
        var app: String? = null
        var text: String? = null
        val match = compose.matchEntire(command)
        if (match != null) {
            var tail = match.groupValues[2]
            saying.find(tail)?.let { cut ->
                text = tail.substring(cut.range.last + 1).trim()
                tail = tail.substring(0, cut.range.first)
            }
            tail = tail.trim().trimEnd('.', '!')
            if (tail.isNotBlank()) {
                app = composeApp.matchEntire(tail)?.groupValues?.get(1) ?: return null
            } else if (match.groupValues[1].equals("tweet", ignoreCase = true)) {
                app = "X"
            }
        } else {
            val on = postOn.matchEntire(bare)
            val short = tweet.matchEntire(command)
            when {
                on != null && isApp(on.groupValues[2]) -> {
                    text = on.groupValues[1]
                    app = on.groupValues[2]
                }
                short != null -> {
                    text = short.groupValues[1]
                    app = "X"
                }
                else -> return null
            }
        }
        val steps = ArrayList<Step>()
        app?.let { steps += Step("open $it", Intent.Launch(it)) }
        steps += Step("start a new post", Intent.Press(Control.COMPOSE))
        text?.let { unquote(it) }?.takeIf { it.isNotEmpty() }?.let {
            steps += Step("type $it", Intent.Type(it, literal = true))
        }
        return steps
    }

    private fun clause(raw: String, isApp: (String) -> Boolean): List<Step> {
        val asked = raw.trimEnd().endsWith("?")
        val text = raw.trim().trimEnd('.', '!', ',').trim()
        val bare = text.trimEnd('?').trim()
        if (bare.isEmpty()) return emptyList()

        if (back.matches(bare)) return one(raw, Intent.Back)
        scroll.matchEntire(bare)?.let { return one(raw, Intent.Scroll(it.groupValues[1].lowercase())) }
        if (send.matches(bare)) return one(raw, Intent.Press(Control.SEND))
        // Typed words keep their own punctuation: "type I'm on my way!"
        type.matchEntire(raw.trim())?.let { match ->
            val rest = match.groupValues[1].trim()
            if (writeObject.containsMatchIn(rest)) return one(raw, Intent.Unknown)
            return one(raw, Intent.Type(rest))
        }
        open.matchEntire(bare)?.let { match ->
            val verb = match.groupValues[1].lowercase()
            return target(raw, match.groupValues[2], isApp, launch = verb == "launch", tapOnly = false)
        }
        tap.matchEntire(bare)?.let { match ->
            return target(raw, match.groupValues[1], isApp, launch = false, tapOnly = true)
        }
        if (asked || question.containsMatchIn(bare)) return one(raw, Intent.Ask(text))
        return one(raw, Intent.Unknown)
    }

    private fun target(
        raw: String,
        spoken: String,
        isApp: (String) -> Boolean,
        launch: Boolean,
        tapOnly: Boolean,
    ): List<Step> {
        val steps = ArrayList<Step>()
        var name = spoken.trim()
        // "Marc's chat in WhatsApp": the last "in <something>" is a place only if that something is an app.
        scope.findAll(name).lastOrNull()?.let { cut ->
            val place = name.substring(cut.range.last + 1).replace(appWord, "").trim()
            if (cut.range.first > 0 && isApp(place)) {
                steps += Step("open $place", Intent.Launch(place))
                name = name.substring(0, cut.range.first).trim()
            }
        }
        name = name.replace(article, "")
        if (!tapOnly) {
            // "the clock app" is Clock. "whats app" is an app's whole name, so its last word stays.
            val withoutAppWord = name.replace(appWord, "").trim()
            val saidApp = withoutAppWord != name && (isApp(withoutAppWord) || !isApp(name))
            if (saidApp) name = withoutAppWord
            SettingsIntents.resolve(name)?.let { return steps + Step(raw, Intent.Settings(it)) }
            if (launch || saidApp) return steps + Step(raw, Intent.Launch(name))
        }
        name = name.replace(chatWith, "").replace(chatOf, "").replace(placeWord, "").replace(article, "").trim()
        if (name.isEmpty()) return steps + Step(raw, Intent.Unknown)
        val intent = when {
            tapOnly && Words.norm(name) in setOf("send", "send message", "post", "submit") -> Intent.Press(Control.SEND)
            tapOnly && Words.norm(name) == "back" -> Intent.Back
            tapOnly -> Intent.Tap(name)
            else -> Intent.Open(name)
        }
        return steps + Step(raw, intent)
    }

    private fun one(clause: String, intent: Intent) = listOf(Step(clause.trim(), intent))

    fun unquote(text: String): String = text.trim().trim('"', '\'', '“', '”').trim()

    private fun collapse(value: String): String = value.trim().replace(Regex("\\s+"), " ")
}
