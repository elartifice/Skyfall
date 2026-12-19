package dev.skyfall.core

object WriteActionSafeguard {
    const val HOLD_MS = 5_000L
    private val destructive = Regex(
        """\b(?:send|delete|pay|confirm|submit|publish|remove|buy|purchase|enviar|eliminar|pagar|confirmar|publicar|comprar)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val payment = Regex("""\b(?:pay|purchase|buy|checkout|pagar|comprar)\b""", RegexOption.IGNORE_CASE)
    private val submission = Regex("""\b(?:send|publish|enviar|publicar)\b""", RegexOption.IGNORE_CASE)
    private val postButton = Regex("""^(?:post|tweet)(?:\s+(?:this|now|button))?$""", RegexOption.IGNORE_CASE)

    private fun labels(node: UiNode) = listOf(node.text, node.contentDescription, node.resourceId.replace('_', ' '))
    fun isSubmission(node: UiNode) = labels(node).any { postButton.matches(it.trim()) || submission.containsMatchIn(it) }
    fun isPayment(node: UiNode) = labels(node).any { payment.containsMatchIn(it) }
    /** Local preparation skips the timer but still needs an explicit command and fresh context. */
    fun requiresConfirm(action: AgentAction, nodes: List<UiNode>): Boolean =
        action !is AgentAction.Type && action !is AgentAction.ComposeEvent && requiresExplicitRequest(action, nodes)

    fun requiresExplicitRequest(action: AgentAction, nodes: List<UiNode>): Boolean = when (action) {
        is AgentAction.Type, is AgentAction.SearchMaps, is AgentAction.ComposeEvent -> true
        is AgentAction.Tap -> nodes.firstOrNull { it.id == action.nodeId }?.let { node ->
            labels(node).any { postButton.matches(it.trim()) || destructive.containsMatchIn(it) }
        } ?: false
        else -> false
    }
}
