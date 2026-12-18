package dev.skyfall.core

/** A tree index only identifies a node in one snapshot. Never apply it to a new screen. */
object NodeRebind {
    fun align(action: AgentAction, before: List<UiNode>, after: List<UiNode>): AgentAction? {
        val id = when (action) {
            is AgentAction.Tap -> action.nodeId
            is AgentAction.Type -> action.nodeId
            else -> return action
        }
        val old = before.singleOrNull { it.id == id } ?: return null
        if (!old.enabled || action is AgentAction.Type && !old.editable) return null
        if (WriteActionSafeguard.requiresConfirm(action, before) && context(before) != context(after)) return null
        val matches = after.filter {
            it.enabled && it.packageName == old.packageName && it.windowId == old.windowId &&
                it.resourceId == old.resourceId && it.className == old.className &&
                it.clickable == old.clickable && it.editable == old.editable &&
                it.text == old.text && it.contentDescription == old.contentDescription &&
                it.checked == old.checked && it.inputValue == old.inputValue
        }
        val node = matches.singleOrNull()
            ?: matches.singleOrNull { !old.bounds.isEmpty && it.bounds == old.bounds }
            ?: return null
        if (old.label.isBlank() && old.resourceId.isBlank() && old.bounds != node.bounds) return null
        return when (action) {
            is AgentAction.Type -> action.copy(nodeId = node.id)
            is AgentAction.Tap -> action.copy(nodeId = node.id)
        }
    }

    // Same Send button can appear in another conversation or beside a changed draft.
    private fun context(nodes: List<UiNode>) = nodes.filter {
        it.editable || it.resourceId.endsWith("contact_name") ||
            it.resourceId in setOf("conversation_title", "toolbar_title", "recipient", "chat_title")
    }.map { listOf(it.packageName, it.resourceId, it.text, it.contentDescription, it.inputValue) }
}
