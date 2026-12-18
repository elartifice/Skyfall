package dev.skyfall.core

/**
 * The cancel window sits where something leaves the phone or is lost: the tap
 * on Send, Post, Pay, Delete. Typing only fills a field, can be read and fixed
 * before anything is sent, and is not held unless [HOLD_TYPING] says so.
 */
object WriteActionSafeguard {
    const val HOLD_MS = 5_000L

    /** Set to true to also hold every `type` for [HOLD_MS], as releases up to 7 did. */
    const val HOLD_TYPING = false

    /** Held wherever the word appears in the label. */
    private val anywhere = Regex(
        """\b(?:send|delete|pay|confirm|submit|buy|purchase|transfer|enviar|eliminar|borrar|pagar|confirmar|comprar)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Held only as the first word: "Post" publishes, "New post" opens an editor. */
    private val leading = Regex(
        """^(?:post|reply|publish|tweet|repost|publicar|responder)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun requiresConfirm(action: AgentAction, screen: Screen): Boolean = when (action) {
        is AgentAction.Type -> HOLD_TYPING
        is AgentAction.Tap -> screen.node(action.nodeId)?.let { commits(it) } ?: false
        // A bare point has no label to judge, so it is always held.
        is AgentAction.TapPoint -> true
        else -> false
    }

    fun commits(node: UiNode): Boolean {
        // A control known by its resource name is judged by its job, not by its label.
        Control.entries.firstOrNull { node.idName in it.viewIds }?.let { return it.commits }
        // The control's own name only. A chat row whose preview says "I'll pay you back" is not a Pay button.
        return listOf(node.title, node.contentDescription).any { label ->
            anywhere.containsMatchIn(label) || leading.containsMatchIn(label.trim())
        }
    }

    /** What the pill shows during the hold: the button, and the words about to be sent. */
    fun preview(action: AgentAction, screen: Screen): String = when (action) {
        is AgentAction.Tap -> {
            val button = screen.node(action.nodeId)?.title.orEmpty().ifBlank { "this" }
            val draft = screen.nodes.firstOrNull { it.editable && it.text.isNotBlank() }?.text
            if (draft == null) button else "$button: “$draft”"
        }
        is AgentAction.Type -> "Type “${action.text}”"
        is AgentAction.TapPoint -> "Tap at ${action.x}, ${action.y}"
        else -> action.display()
    }
}
