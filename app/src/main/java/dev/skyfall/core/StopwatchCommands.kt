package dev.skyfall.core

/** Only an explicit start request can open Clock. Follow-ups refer to the visible stopwatch. */
object StopwatchCommands {
    private const val CLOCK = "com.google.android.deskclock"
    private val spaces = Regex("""[\s\p{Z}]+""")
    private val command = Regex(
        """(?:(?:can|could) you )?(?:please,? )?(start|pause|stop|resume|reset) """ +
            """(it|(?:(?:a|the|my) )?stop ?watch)(?:,? please)?""",
    )

    fun needsStopwatch(utterance: String): Boolean {
        val request = parse(utterance) ?: return false
        return request[1] == "start" && request[2] != "it"
    }

    fun isControl(clause: String): Boolean = parse(clause) != null

    fun match(clause: String, nodes: List<UiNode>): AgentAction? {
        val verb = parse(clause)?.get(1) ?: return null
        // The selected tab in Google Clock is no longer clickable.
        val tab = nodes.singleOrNull { it.selected && it.resource.startsWith("tab_menu_") } ?: return null
        if (!tab.enabled || tab.resource != "tab_menu_stopwatch" ||
            nodes.any { it.packageName != CLOCK || it.windowId != tab.windowId }
        ) return null

        val primary = nodes.singleOrNull { it.resource == "fab" } ?: return null
        if (!primary.available()) return null
        val label = primary.controlLabel() ?: return null
        val resets = nodes.filter { it.controlLabel() == "reset" }
        val running = label == "pause" || label == "stop"
        // Some versions use Start to resume a paused reading. Only an explicit Resume may do that.
        val paused = label == "resume" || label == "start" && resets.singleOrNull()?.available() == true
        return when (verb) {
            "start" -> when {
                running -> AgentAction.Done
                label != "start" || resets.isNotEmpty() -> null
                !atZero(nodes) -> null
                else -> AgentAction.Tap(primary.id)
            }
            "pause", "stop" -> when {
                running -> AgentAction.Tap(primary.id)
                paused -> AgentAction.Done
                else -> null
            }
            "resume" -> when {
                paused -> AgentAction.Tap(primary.id)
                running -> AgentAction.Done
                else -> null
            }
            "reset" -> if (paused || label == "reset") {
                resets.singleOrNull()?.takeIf { it.available() }?.let { AgentAction.Tap(it.id) }
            } else null
            else -> null
        }
    }

    private fun atZero(nodes: List<UiNode>): Boolean {
        val digits = nodes.singleOrNull { it.resource == "stopwatch_time_wrapper" }
            ?.label?.filter(Char::isDigit).orEmpty()
        return digits.isNotEmpty() && digits.all { it == '0' }
    }

    private fun parse(text: String) = command.matchEntire(
        text.lowercase().replace(spaces, " ").trim().trimEnd('.', '!', '?'),
    )?.groupValues

    private val UiNode.resource get() = resourceId.substringAfterLast('/')
    private fun UiNode.available() = enabled && clickable && !editable && !scrollable

    // Conflicting visible text and accessibility labels cannot authorize a toggle.
    private fun UiNode.controlLabel() = listOf(text, contentDescription).filter { it.isNotBlank() }
        .map { it.trim().lowercase().removeSuffix(" stopwatch") }.distinct().singleOrNull()
}
