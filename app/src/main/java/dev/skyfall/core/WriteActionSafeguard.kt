package dev.skyfall.core

object WriteActionSafeguard {
    const val HOLD_MS = 5_000L

    private val destructive = Regex(
        """\b(?:send|delete|pay|confirm|submit)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** The Post action, not "New post" which only opens a composer. */
    private val postButton = Regex("""^post(?:\s+this)?$""", RegexOption.IGNORE_CASE)

    fun requiresConfirm(action: AgentAction, nodes: List<UiNode>): Boolean = when (action) {
        is AgentAction.Type -> true
        is AgentAction.Tap -> {
            val node = nodes.firstOrNull { it.id == action.nodeId } ?: return false
            isPost(node) || destructive.containsMatchIn("${node.text} ${node.contentDescription}")
        }
        else -> false
    }

    private fun isPost(node: UiNode): Boolean =
        postButton.matches(node.text.trim()) || postButton.matches(node.contentDescription.trim())
}
