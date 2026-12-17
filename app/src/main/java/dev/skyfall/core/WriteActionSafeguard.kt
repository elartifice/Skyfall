package dev.skyfall.core

object WriteActionSafeguard {
    const val HOLD_MS = 5_000L

    private val destructive = Regex(
        """\b(?:send|delete|pay|confirm|submit)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun requiresConfirm(action: AgentAction, nodes: List<UiNode>): Boolean = when (action) {
        is AgentAction.Type -> true
        is AgentAction.Tap -> {
            val node = nodes.firstOrNull { it.id == action.nodeId } ?: return false
            destructive.containsMatchIn("${node.text} ${node.contentDescription}")
        }
        else -> false
    }
}
