package dev.skyfall.core

/** Search is a three-step operation. Each step must be justified by the current WhatsApp window. */
object WhatsAppSearch {
    private const val PACKAGE = "com.whatsapp"
    private const val CHAT_NAME = "conversations_row_contact_name"
    private const val PICKER_NAME = "contactpicker_row_name"
    private const val NEW_CHAT = "new_chat_fab"
    private val titles = setOf(CHAT_NAME, PICKER_NAME)
    private val rows = setOf("contact_row_container", "conversations_row_content", "contactpicker_row_container")
    private val buttons = setOf(
        "menuitem_conversations_search", "menuitem_search", "action_search", "search_button", "search_btn",
        "search_bar", "search_bar_container", "wds_search_bar", "search_entry", "search_view",
    )
    private val fields = setOf("search_input", "search_src_text", "search_edit_text", "search_view_edit_text")
    // Alternate combined prompts may establish an idle list. Never write into these controls.
    private val idleFields = fields + setOf("my_search_bar", "persistent_search_bar", "wds_search_bar")
    private val headerIds = setOf("search_section_header", "search_result_header", "conversations_row_header")
    private val personSections = setOf("chats", "contacts", "contacts on whatsapp", "contactos", "contactos en whatsapp")
    private val hints = setOf(
        "search", "search chats", "search contacts", "search name or number", "search whatsapp",
        "buscar", "buscar chats", "buscar contactos", "buscar nombre o número", "buscar en whatsapp",
    )
    // These are inert placeholders only. They are never accepted by search() for typing.
    private val idleHints = hints + setOf(
        "ask meta ai or search", "preguntar a meta ai o buscar", "pregúntale a meta ai o busca",
        "pregunta a meta ai o busca", "pregúntale a meta ai o buscar", "pregunta a meta ai o buscar",
    )
    private val newChatLabels = setOf("new chat", "nuevo chat")
    private val namePattern = Regex("""\p{L}[\p{L}\p{M}]*(?:[ ’'-]\p{L}[\p{L}\p{M}]*)*""")
    private val unsafe = Regex(
        """(?i)\b(?:group|community|participants|invite|call|calls|video call|grupo|comunidad|participantes|""" +
            """invitar|llamar|llamadas?|videollamada|meta ai)\b""",
    )
    private val UiNode.res get() = resourceId.substringAfterLast('/')
    private fun validName(name: String) = name.length in 1..59 && namePattern.matches(name) && !unsafe.containsMatchIn(name)

    private fun valid(nodes: List<UiNode>): Boolean {
        val window = nodes.firstOrNull()?.windowId ?: return false
        return nodes.all {
            it.packageName == PACKAGE && it.windowId == window &&
                it.res !in setOf("entry", "conversation_contact_name", "action_search_chat", "search_by_date_button") &&
                !it.res.startsWith("improved_conversation_search") &&
                !(it.selected && it.res in setOf("search_group_filter", "search_community_filter", "search_invites_filter")) &&
                !(it.selected && it.res.startsWith("TabBarButton_") && it.res != "TabBarButton_Chats")
        }
    }

    private fun chatsScreen(nodes: List<UiNode>) = nodes.any {
        it.res == "TabBarButton_Chats" && it.selected ||
            it.res in setOf(NEW_CHAT, "conversation_list", "conversation_list_view_host")
    }

    private fun chatList(nodes: List<UiNode>) = chatsScreen(nodes) || nodes.any { it.res == CHAT_NAME }

    fun isContactPicker(nodes: List<UiNode>) = nodes.any {
        it.res in setOf("contact_picker_toolbar", "toolbar_title", "toolbar_title_text_v2", "toolbar_title_tv") &&
            it.label.trim().lowercase() in setOf("new chat", "select contact", "nuevo chat", "seleccionar contacto")
    }

    fun button(nodes: List<UiNode>): AgentAction.Tap? {
        if (!valid(nodes) || nodes.any { it.editable } || !chatList(nodes) && !isContactPicker(nodes)) return null
        val button = nodes.singleOrNull { it.res in buttons && it.clickable && !it.scrollable } ?: return null
        if (!button.enabled || button.label.trim().lowercase() !in hints ||
            unsafe.containsMatchIn(button.contentDescription)) return null
        return AgentAction.Tap(button.id)
    }

    private fun search(nodes: List<UiNode>): UiNode? {
        if (!valid(nodes)) return null
        val field = nodes.singleOrNull { it.editable } ?: return null
        if (field.res !in fields || !field.enabled ||
            field.contentDescription.isNotBlank() && field.contentDescription.trim().lowercase() !in hints) return null
        val global = nodes.any {
            it.res in setOf("search_contact_filter", "search_one_on_one_filter", "search_unread_filter") ||
                it.res in headerIds && it.label.trim().lowercase() in personSections
        }
        return field.takeIf { chatList(nodes) || isContactPicker(nodes) || global }
    }

    fun isSearchInput(pkg: String, resource: String) =
        pkg == PACKAGE && resource.substringAfterLast('/') in fields

    /** A visible chat can be selected beside a dormant search prompt without touching it. */
    fun canSelectVisible(nodes: List<UiNode>): Boolean {
        if (!valid(nodes) || isContactPicker(nodes) || nodes.any {
                // conversations_row_header can be the layout around a chat title. Search
                // section headings and loading indicators always disqualify the list.
                it.res in headerIds && (it.res != "conversations_row_header" ||
                    !nodes.any { title -> title.res == CHAT_NAME && it.contains(title) }) ||
                    it.res == PICKER_NAME || it.res.startsWith("search_result_") ||
                    it.res.startsWith("search_loading") || it.res == "search_progress" ||
                    it.res in setOf("search_toolbar", "search_view_toolbar", "conversation_list_shimmer") ||
                    it.res.startsWith("search_") && it.res.endsWith("_filter")
            }) return false
        if (nodes.none { it.editable }) return chatList(nodes) || nodes.any { it.res in rows }
        val input = nodes.singleOrNull { it.editable } ?: return false
        return chatsScreen(nodes) && input.res in idleFields && input.enabled && !input.focused &&
            input.text.isEmpty() && input.inputValue.isEmpty() &&
            (input.contentDescription.isBlank() || input.contentDescription.trim().lowercase() in idleHints)
    }

    /** Require evidence of Chats independent of the floating button itself. */
    fun newChatButton(nodes: List<UiNode>): AgentAction.Tap? {
        val fab = nodes.singleOrNull { it.res == NEW_CHAT } ?: return null
        if (!fab.enabled || !fab.clickable || fab.editable || fab.scrollable || !canSelectVisible(nodes)) return null
        val labels = listOf(fab.text, fab.contentDescription).filter { it.isNotBlank() }
        if (labels.isEmpty() || labels.any { it.trim().lowercase() !in newChatLabels }) return null
        if (!chatList(nodes - fab)) return null
        return AgentAction.Tap(fab.id)
    }

    private fun sameIdleChats(before: List<UiNode>, after: List<UiNode>): Boolean {
        if (!canSelectVisible(before) || !canSelectVisible(after)) return false
        val input = before.singleOrNull { it.editable }
        val next = after.singleOrNull { it.editable }
        return input?.res == next?.res && input?.bounds == next?.bounds &&
            input?.contentDescription == next?.contentDescription
    }

    fun field(nodes: List<UiNode>, name: String): AgentAction.Type? {
        if (!validName(name)) return null
        val input = search(nodes) ?: return null
        if (input.text.isNotEmpty() || input.inputValue.isNotEmpty()) return null
        return AgentAction.Type(input.id, name)
    }

    fun result(nodes: List<UiNode>, name: String): AgentAction.Tap? {
        if (!validName(name)) return null
        val input = search(nodes) ?: return null
        if (input.inputValue != name || input.text != name ||
            nodes.any { it.res in setOf("search_loading_row", "search_loading_state", "search_progress") }) return null
        val labels = nodes.filter { it.res in titles }
        val title = labels.singleOrNull { it.text.equals(name, true) } ?: return null
        if (!title.enabled || title.editable || title.bounds.isEmpty) return null
        val section = nodes.filter { it.res in headerIds && it.bounds.top < title.bounds.top }
            .maxByOrNull { it.bounds.top }
        if (section != null && section.label.trim().lowercase() !in personSections) return null
        if (title.res == PICKER_NAME && section == null && !isContactPicker(nodes)) return null
        val candidates = nodes.filter {
            it.clickable && !it.editable && !it.scrollable && it.contains(title) &&
                (it.res in rows || it.res.isEmpty() && it.role == "item")
        }
        val named = candidates.filter { it.res in rows }
        val row = named.ifEmpty { candidates }.singleOrNull() ?: return null
        if (!row.enabled || labels.count { row.contains(it) } != 1 ||
            unsafe.containsMatchIn(row.contentDescription) || unsafe.containsMatchIn(title.contentDescription)) return null
        if (nodes.any { row.contains(it) && it.excluded() }) return null
        return AgentAction.Tap(row.id)
    }

    private fun UiNode.excluded() = res in setOf(
        "msg_from_tv", "group_icon", "group_photo", "search_result_message", "search_grouped_message_result",
        "conversations_row_call_type_indicator", "contactpicker_button_one", "contactpicker_button_two",
    ) || res.startsWith("search_message_") || res.startsWith("invite_") || res.startsWith("call_") ||
        res.startsWith("callsfragment_") || res.startsWith("video_call") ||
        unsafe.containsMatchIn(label) || unsafe.containsMatchIn(contentDescription)

    private fun UiNode.contains(child: UiNode) = !bounds.isEmpty && !child.bounds.isEmpty &&
        bounds.left <= child.bounds.left && bounds.right >= child.bounds.right &&
        bounds.top <= child.bounds.top && bounds.bottom >= child.bounds.bottom

    /** Re-evaluate the specific search operation before dispatch, including changes during a type hold. */
    fun sameTarget(action: AgentAction, before: List<UiNode>, after: List<UiNode>, reboundId: Int? = null): Boolean {
        val id = when (action) {
            is AgentAction.Tap -> action.nodeId
            is AgentAction.Type -> action.nodeId
            else -> return true
        }
        val old = before.singleOrNull { it.id == id } ?: return false
        if (old.packageName != PACKAGE) return true
        val freshId = when {
            action is AgentAction.Type && old.res in idleFields ->
                if (field(before, action.text) == action) field(after, action.text)?.nodeId else null
            action is AgentAction.Tap && old.res in buttons ->
                if (button(before) == action) button(after)?.nodeId else null
            action is AgentAction.Tap && old.res == NEW_CHAT ->
                if (newChatButton(before) == action && sameIdleChats(before, after)) newChatButton(after)?.nodeId else null
            action is AgentAction.Tap && (old.res in rows || old.res == CHAT_NAME || old.res.isEmpty() && old.role == "item") &&
                (before.any { it.editable && it.res in idleFields } || after.any { it.editable && it.res in idleFields }) -> {
                val query = before.singleOrNull { it.editable }?.inputValue ?: return false
                if (query.isEmpty()) {
                    if (!sameIdleChats(before, after)) return false
                    val title = ChatTargets.visibleTitleFor(old.id, before) ?: return false
                    after.singleOrNull { it.bounds == old.bounds && it.res == old.res &&
                        ChatTargets.visibleTitleFor(it.id, after) == title }?.id
                } else if (result(before, query) == action) result(after, query)?.nodeId else null
            }
            else -> return true
        } ?: return false
        if (reboundId != null && reboundId != freshId) return false
        val fresh = after.singleOrNull { it.id == freshId } ?: return false
        return old.windowId == fresh.windowId && old.res == fresh.res && old.bounds == fresh.bounds
    }
}
