package dev.skyfall.core

/** After the confirm wait, node ids are from a fresh walk. Match the old target. */
object NodeRebind {
    fun align(action: AgentAction, before: List<UiNode>, after: List<UiNode>): AgentAction = when (action) {
        is AgentAction.Type -> {
            val old = before.firstOrNull { it.id == action.nodeId }
            val match = pick(old, after.filter { it.editable })
                ?: after.firstOrNull { it.editable && it.focused }
                ?: after.singleOrNull { it.editable }
            if (match == null) action else AgentAction.Type(match.id, action.text)
        }
        is AgentAction.Tap -> {
            val old = before.firstOrNull { it.id == action.nodeId }
            val match = pick(old, after) ?: return action
            AgentAction.Tap(match.id)
        }
        else -> action
    }

    private fun pick(old: UiNode?, pool: List<UiNode>): UiNode? {
        if (old == null || pool.isEmpty()) return null
        if (!old.bounds.isEmpty) pool.firstOrNull { it.bounds == old.bounds }?.let { return it }
        val label = old.label
        if (label.isBlank()) return null
        return pool.firstOrNull { it.label == label }
    }
}
