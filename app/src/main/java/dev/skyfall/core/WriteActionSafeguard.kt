package dev.skyfall.core

object WriteActionSafeguard {
    const val HOLD_MS = 5_000L

    private val destructive = Regex(
        """\b(?:send|delete|pay|confirm|submit|post|publish|tweet|enviar|eliminar|borrar|pagar|confirmar|publicar)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun requiresConfirm(action: AgentAction, nodes: List<UiNode>): Boolean = when (action) {
        is AgentAction.Type -> true
        is AgentAction.Tap -> {
            val node = nodes.firstOrNull { it.id == action.nodeId } ?: return false
            if (AppRoutes.opensComposer(node)) return false
            destructive.containsMatchIn(node.label) ||
                destructive.containsMatchIn(node.viewId.replace('_', ' '))
        }
        else -> false
    }
}
