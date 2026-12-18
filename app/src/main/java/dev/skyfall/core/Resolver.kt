package dev.skyfall.core

/**
 * Grounds one [Intent] on one [Screen], with no model. Null means "not on this
 * screen": the agent waits for the screen to change, then asks the model.
 */
object Resolver {
    /** "open Mark's chat" taps a row this good before it goes looking for an app with a similar name. */
    private const val ON_SCREEN_FIRST = 76
    private const val CONTROL_LABEL = 80

    private val fieldSeparator = Regex("""\s+(?:into|in|on)\s+(?:the\s+)?""", RegexOption.IGNORE_CASE)
    private val fieldWord = Regex("""\s+(?:field|box|bar|input)$""", RegexOption.IGNORE_CASE)

    fun resolve(intent: Intent, screen: Screen, apps: List<AppEntry>): AgentAction? = when (intent) {
        Intent.Back -> AgentAction.Back
        is Intent.Scroll -> AgentAction.Scroll(intent.direction)
        is Intent.Settings -> AgentAction.OpenSettings(intent.action)
        is Intent.Launch -> AppIndex.find(intent.app, apps)?.let { AgentAction.OpenApp(it.app.label) }
        is Intent.Open -> open(intent.target, screen, apps)
        is Intent.Tap -> onScreen(intent.target, screen, NodeMatcher.ACCEPT)
        is Intent.Press -> press(intent.control, screen)
        is Intent.Type -> type(intent, screen)
        is Intent.Ask -> if (ScreenSummary.isGeneric(intent.question) && !ScreenSummary.needsPixels(intent.question, screen)) {
            ScreenSummary.describe(screen)?.let { AgentAction.Answer(it) }
        } else {
            null
        }
        Intent.Unknown -> null
    }

    /**
     * "open X" means an app when one is called exactly X, and otherwise whatever
     * on the screen is called X. Inside Clock, "open stopwatch" is a tab.
     */
    private fun open(target: String, screen: Screen, apps: List<AppEntry>): AgentAction? {
        val app = AppIndex.find(target, apps)
        if (app != null && app.exact) return AgentAction.OpenApp(app.app.label)
        onScreen(target, screen, ON_SCREEN_FIRST)?.let { return it }
        if (app != null) return AgentAction.OpenApp(app.app.label)
        return onScreen(target, screen, NodeMatcher.ACCEPT)
    }

    private fun onScreen(target: String, screen: Screen, atLeast: Int): AgentAction? {
        val hit = NodeMatcher.best(target, screen.nodes) ?: return null
        return if (hit.score >= atLeast) AgentAction.Tap(hit.node.id) else null
    }

    private fun press(control: Control, screen: Screen): AgentAction? {
        val tappable = screen.nodes.filter { it.clickable }
        tappable.firstOrNull { it.idName in control.viewIds }?.let { return AgentAction.Tap(it.id) }
        for (label in control.labels) {
            val hit = NodeMatcher.best(label, tappable) ?: continue
            if (hit.score >= CONTROL_LABEL) return AgentAction.Tap(hit.node.id)
        }
        return null
    }

    /**
     * "type hello in Search" names its field. "type how are you" does not, and
     * goes to the field that has focus, or to the only field there is.
     */
    private fun type(intent: Intent.Type, screen: Screen): AgentAction? {
        val fields = screen.nodes.filter { it.editable }
        if (fields.isEmpty()) return null
        if (!intent.literal) {
            fieldSeparator.findAll(intent.text).lastOrNull()?.let { cut ->
                val text = CommandParser.unquote(intent.text.substring(0, cut.range.first))
                val named = intent.text.substring(cut.range.last + 1).replace(fieldWord, "")
                val hit = NodeMatcher.best(CommandParser.unquote(named), fields)
                if (text.isNotEmpty() && hit != null && hit.score >= NodeMatcher.ACCEPT) {
                    return AgentAction.Type(hit.node.id, text)
                }
            }
        }
        val field = fields.firstOrNull { it.focused } ?: fields.singleOrNull() ?: return null
        return AgentAction.Type(field.id, CommandParser.unquote(intent.text))
    }
}

/**
 * "What's on my screen?" answered from the tree, word for word. Nothing here
 * can be invented, because nothing here is generated.
 */
object ScreenSummary {
    private const val MAX_ITEMS = 8
    private val generic = Regex(
        """^(?:(?:tell\s+me\s+)?what(?:'s|s|\s+is|\s+am\s+i)?|describe|read|summari[sz]e)\b.*\b(?:screen|display|page|looking\s+at)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val visualCue = Regex("""\b(?:color|colour|photo|picture|image|look|looks)\b""", RegexOption.IGNORE_CASE)

    fun isGeneric(question: String): Boolean = generic.containsMatchIn(question.trim()) && !visualCue.containsMatchIn(question)

    /** True when the answer is in the pixels: the tree is nearly empty, or the question is about looks. */
    fun needsPixels(question: String, screen: Screen): Boolean =
        visualCue.containsMatchIn(question) || screen.nodes.count { it.label.isNotBlank() } < 2

    fun describe(screen: Screen): String? {
        val titles = screen.nodes
            .map { it.title.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        if (titles.isEmpty()) return null
        val shown = titles.take(MAX_ITEMS).joinToString(" · ")
        val more = titles.size - MAX_ITEMS
        val app = screen.appLabel.ifBlank { screen.packageName }
        return buildString {
            if (app.isNotBlank()) append(app).append(": ")
            append(shown)
            if (more > 0) append(" (+").append(more).append(')')
        }
    }
}
