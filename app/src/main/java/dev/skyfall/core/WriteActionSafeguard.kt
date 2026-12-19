package dev.skyfall.core

object WriteActionSafeguard {
    const val HOLD_MS = 5_000L
    private val localChange = Regex(
        """\b(?:delete|remove|confirm|eliminar|borrar|quitar|confirmar)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val outbound = Regex(
        """\b(?:submit|upload|share|forward|compartir|reenviar|subir)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val payment = Regex("""\b(?:pay|purchase|buy|checkout|pagar|comprar)\b""", RegexOption.IGNORE_CASE)
    private val submission = Regex("""\b(?:send|publish|enviar|publicar)\b""", RegexOption.IGNORE_CASE)
    private val postButton = Regex("""^(?:post|tweet)(?:\s+(?:this|now|button))?$""", RegexOption.IGNORE_CASE)

    private fun labels(node: UiNode) = listOf(node.text, node.contentDescription, node.resourceId.replace('_', ' '))
    fun isSubmission(node: UiNode) = labels(node).any { postButton.matches(it.trim()) || submission.containsMatchIn(it) }
    fun isPayment(node: UiNode) = labels(node).any { payment.containsMatchIn(it) }
    private fun sendsData(node: UiNode) = isSubmission(node) || labels(node).any(outbound::containsMatchIn)

    /** A timer protects outward actions. Authorization and rebinding are separate checks. */
    fun requiresConfirm(action: AgentAction, nodes: List<UiNode>): Boolean = when (action) {
        is AgentAction.SearchMaps -> true
        is AgentAction.Tap -> nodes.singleOrNull { it.id == action.nodeId }?.let(::sendsData) == true
        else -> false
    }

    /** A positional tap or guessed label must not authorize an immediate destructive change. */
    fun unnamedChange(node: UiNode, clause: String): Boolean {
        if (sendsData(node)) return false
        val verbs = labels(node).flatMap { label -> localChange.findAll(label).map { it.value.lowercase() } }
        return verbs.isNotEmpty() && localChange.findAll(clause).none { it.value.lowercase() in verbs }
    }

    fun requiresExplicitRequest(action: AgentAction, nodes: List<UiNode>): Boolean = when (action) {
        is AgentAction.Type, is AgentAction.SearchMaps, is AgentAction.ComposeEvent -> true
        is AgentAction.Tap -> nodes.firstOrNull { it.id == action.nodeId }?.let { node ->
            sendsData(node) || isPayment(node) || labels(node).any(localChange::containsMatchIn)
        } ?: false
        else -> false
    }
}
