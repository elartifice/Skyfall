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
        // Clock reuses the same button on multiple tabs and may label switches in adjacent views.
        if (old.packageName in setOf("com.android.deskclock", "com.google.android.deskclock")) {
            if (old.resourceId in setOf("fab", "left_button", "right_button") &&
                selectedTab(before) != selectedTab(after)) return null
            if (old.resourceId == "onoff" && alarmRows(before) != alarmRows(after)) return null
        }
        if (WriteActionSafeguard.requiresExplicitRequest(action, before) && context(before) != context(after)) return null
        if (ChatTargets.isWhatsApp(old.packageName)) {
            val entry = action is AgentAction.Type && ChatTargets.isEntry(old.packageName, old.resourceId)
            if (entry && old.inputValue.isNotEmpty()) return null
            val send = action is AgentAction.Tap && WriteActionSafeguard.isSubmission(old)
            if ((entry || send) && !ChatTargets.sameThread(old, before, after)) return null
        }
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
        if (old.packageName == CalendarControls.PACKAGE &&
            (CalendarControls.hasMaterialPicker(before) || CalendarControls.hasMaterialPicker(after))) {
            // The one anonymous EditText can switch from hour to minute while still showing "10".
            val from = CalendarControls.picker(before) ?: return null
            val to = CalendarControls.picker(after) ?: return null
            if (!from.sameDialog(to) || from.time != to.time || from.hour.editable != to.hour.editable ||
                from.minute.editable != to.minute.editable || from.hour.checked != to.hour.checked) return null
            val expected = when (old) {
                from.modeSwitch -> to.modeSwitch
                from.hour -> to.hour
                from.minute -> to.minute
                else -> return null
            }
            if (node != expected) return null
        }
        if (ChatTargets.isWhatsApp(old.packageName) && !WhatsAppSearch.sameTarget(action, before, after, node.id)) return null
        if (old.label.isBlank() && old.resourceId.isBlank() && old.bounds != node.bounds) return null
        if (action is AgentAction.Tap && ChatTargets.isWhatsApp(old.packageName) &&
            !ChatTargets.sameRow(old, before, node, after)) return null
        return when (action) {
            is AgentAction.Type -> action.copy(nodeId = node.id)
            is AgentAction.Tap -> action.copy(nodeId = node.id)
        }
    }

    private fun selectedTab(nodes: List<UiNode>) =
        nodes.singleOrNull { it.selected && it.resourceId.startsWith("tab_menu_") }?.resourceId

    // Compare the order of the rows. The window itself can still be moving during launch.
    private fun alarmRows(nodes: List<UiNode>) = nodes.filter {
        it.resourceId in setOf("digital_clock", "alarm_time", "onoff")
    }.sortedBy { it.bounds.top }.map { listOf(it.resourceId, it.text, it.contentDescription, it.checked) }

    // Same Send button can appear in another conversation or beside a changed draft.
    private fun context(nodes: List<UiNode>) = nodes.filter {
        it.editable || it.resourceId.endsWith("contact_name") ||
            it.resourceId in setOf("conversation_title", "toolbar_title", "recipient", "chat_title")
    }.map { listOf(it.packageName, it.resourceId, it.text, it.contentDescription, it.inputValue) }
}
