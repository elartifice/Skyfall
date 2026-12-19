package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.Bounds
import dev.skyfall.core.NodeRebind
import dev.skyfall.core.UiNode
import dev.skyfall.core.WhatsAppDraft
import dev.skyfall.core.WhatsAppSearch
import org.junit.Assert.*
import org.junit.Test

class WhatsAppSearchTest {
    private val name = "María Lee"
    private val base = UiNode(
        1, "TextView", "", "", false, false, false,
        packageName = "com.whatsapp", windowId = 9, bounds = Bounds(0, 0, 500, 60),
    )
    private val chats = base.copy(resourceId = "TabBarButton_Chats", text = "Chats", selected = true)
    private val picker = base.copy(resourceId = "toolbar_title", text = "New chat")
    private val button = base.copy(
        id = 2, resourceId = "menuitem_conversations_search", contentDescription = "Search", clickable = true,
    )
    private val field = base.copy(
        id = 3, className = "EditText", resourceId = "com.whatsapp:id/search_input",
        editable = true, contentDescription = "Search",
    )
    private val query = field.copy(text = name, inputValue = name, contentDescription = "")
    private val inline = field.copy(contentDescription = "Ask Meta AI or Search")
    private val newChat = button.copy(id = 8, resourceId = "com.whatsapp:id/new_chat_fab", contentDescription = "New chat")
    private val section = base.copy(id = 4, text = "Chats", resourceId = "search_section_header", bounds = Bounds(0, 65, 500, 95))
    private val row = base.copy(
        id = 5, resourceId = "contact_row_container", text = "$name · Preview", role = "item", clickable = true,
        bounds = Bounds(0, 100, 500, 240),
    )
    private val title = base.copy(
        id = 6, resourceId = "conversations_row_contact_name", text = name, bounds = Bounds(120, 110, 340, 170),
    )
    private val results = listOf(query, section, row, title)

    @Test fun requiresRecognizableSearchControlAndChatContext() {
        assertEquals(AgentAction.Tap(2), WhatsAppSearch.button(listOf(chats, button)))
        val spanish = button.copy(resourceId = "action_search", contentDescription = "Buscar")
        assertEquals(AgentAction.Tap(2), WhatsAppSearch.button(listOf(picker, spanish)))
        for (nodes in listOf(
            listOf(button), listOf(chats.copy(selected = false), button), listOf(chats, button, spanish.copy(id = 9)),
            listOf(chats, button.copy(enabled = false)), listOf(chats, button.copy(resourceId = "action_search_chat")),
            listOf(chats, button.copy(contentDescription = "Ask Meta AI or Search")),
            listOf(chats, button, field), listOf(picker.copy(text = "New call"), spanish),
            listOf(chats, button.copy(windowId = 8)), listOf(chats, button.copy(packageName = "another.app")),
            listOf(chats, button).map { it.copy(packageName = "com.whatsapp.w4b") },
        )) assertNull(WhatsAppSearch.button(nodes))
    }

    @Test fun onlyTheParsedRecipientCanBeTypedIntoOneEmptyVerifiedSearchBox() {
        val request = requireNotNull(WhatsAppDraft.parse("Tell $name on WhatsApp bring lunch at five"))
        val context = base.copy(resourceId = "search_contact_filter")
        assertEquals(AgentAction.Type(3, name), WhatsAppSearch.field(listOf(context, field), request.recipient))
        assertEquals(AgentAction.Type(3, name), WhatsAppSearch.field(listOf(picker, field.copy(resourceId = "search_src_text")), name))
        for (nodes in listOf(
            listOf(field), listOf(context, field.copy(text = "existing")), listOf(context, field.copy(inputValue = " ")),
            listOf(context, field.copy(resourceId = "entry")), listOf(context, field.copy(resourceId = "")),
            listOf(context, field.copy(enabled = false)), listOf(context, field.copy(contentDescription = "Ask Meta AI")),
            listOf(context, field, field.copy(id = 7)),
            listOf(context, field, base.copy(id = 7, resourceId = "conversation_contact_name")),
        )) assertNull(WhatsAppSearch.field(nodes, name))
        for (bad in listOf("", "María\nLee", "María · Hi", "María & Alex", "Family Group", "A".repeat(60))) {
            assertNull(WhatsAppSearch.field(listOf(chats, field), bad))
        }
    }

    @Test fun requiresAnExactFullTitleAndQueryOnTheSameWindow() {
        assertEquals(AgentAction.Tap(row.id), WhatsAppSearch.result(results, name))
        val contacts = section.copy(text = "Contactos en WhatsApp")
        val person = title.copy(resourceId = "contactpicker_row_name")
        val item = row.copy(resourceId = "contactpicker_row_container")
        assertEquals(AgentAction.Tap(item.id), WhatsAppSearch.result(listOf(query, contacts, item, person), name))
        for (bad in listOf(
            results - title, results - query, results + title.copy(id = 7),
            results - row + row.copy(enabled = false), results - title + title.copy(text = "María Lee Jones"),
            results - title + title.copy(text = "Maria Lee"), results - title + title.copy(windowId = 11),
            results - title + title.copy(resourceId = "search_message_text_content"),
            results - title + title.copy(bounds = Bounds(135, 250, 300, 290)),
            results - query + query.copy(inputValue = "María"), results - query + query.copy(text = "María"),
            results - row + row.copy(resourceId = "contact_row_photo"),
            results - section + section.copy(text = "Messages"),
            results - section + section.copy(text = "Groups"),
            results - section + section.copy(text = "Invite to WhatsApp"),
        )) assertNull(WhatsAppSearch.result(bad, name))
    }

    @Test fun blocksGroupsInvitesCallsAndMessageRowsEvenWithMatchingTitle() {
        for (indicator in listOf("msg_from_tv", "group_photo", "invite_button", "call_icon",
            "callsfragment_contactpicker_row_phone_type", "search_result_message", "search_message_container_content")) {
            val marker = title.copy(id = 8, text = "", resourceId = indicator)
            assertNull(indicator, WhatsAppSearch.result(results + marker, name))
        }
        assertNull(WhatsAppSearch.result(results - row + row.copy(contentDescription = "$name, group"), name))
        assertNull(WhatsAppSearch.result(results + section.copy(id = 8, resourceId = "search_loading_state"), name))
    }

    @Test fun rebindsVisibleChatOnlyWhileTheInlineSearchStaysIdle() {
        val before = listOf(chats, field, row, title)
        val tap = AgentAction.Tap(row.id)
        val fresh = before - row + row.copy(id = 15)
        assertEquals(AgentAction.Tap(15), NodeRebind.align(tap, before, fresh))
        for (changed in listOf(
            fresh - field + query, fresh - field + field.copy(inputValue = " "),
            fresh - field + field.copy(focused = true), fresh - field, fresh - chats,
            fresh + section, fresh - title + title.copy(text = "Another person"),
            fresh + base.copy(id = 10, resourceId = "search_loading_state"),
        )) assertNull(NodeRebind.align(tap, before, changed))
        assertNull(NodeRebind.align(tap, before - field, fresh))
        assertEquals(tap, NodeRebind.align(tap, results, results))
        assertNull(NodeRebind.align(tap, results, results - query + field))
    }

    @Test fun idleCombinedPromptAllowsVisibleChatWithoutAllowingSearchOrTyping() {
        val nodes = listOf(chats, inline, row, title)
        val tap = AgentAction.Tap(row.id)
        assertTrue(WhatsAppSearch.canSelectVisible(nodes))
        assertEquals(tap, NodeRebind.align(tap, nodes, nodes))
        assertNull(WhatsAppSearch.button(nodes))
        assertNull(WhatsAppSearch.field(nodes, name))
        assertNull(NodeRebind.align(AgentAction.Type(inline.id, name), nodes, nodes))
        for (changed in listOf(
            nodes - chats, nodes + section, nodes + field.copy(id = 12),
            nodes - inline + inline.copy(focused = true), nodes - inline + inline.copy(inputValue = " "),
            nodes - inline + inline.copy(text = name), nodes - inline + inline.copy(resourceId = "entry"),
            nodes - inline + inline.copy(contentDescription = "Ask Meta AI"),
            nodes - chats + chats.copy(resourceId = "TabBarButton_Calls"),
        )) {
            assertFalse(WhatsAppSearch.canSelectVisible(changed))
            assertNull(NodeRebind.align(tap, nodes, changed))
        }
        assertNull(NodeRebind.align(tap, nodes, nodes - inline + field))
        assertTrue(WhatsAppSearch.canSelectVisible(listOf(row, title)))
        assertFalse(WhatsAppSearch.canSelectVisible(results))
    }

    @Test fun alternateCombinedBarsPermitReadingTheListOnlyWhileIdle() {
        for (resource in listOf("my_search_bar", "persistent_search_bar", "wds_search_bar")) {
            val hint = inline.copy(resourceId = resource, contentDescription = "Pregunta a Meta AI o busca")
            val nodes = listOf(chats, hint, row, title)
            assertTrue(resource, WhatsAppSearch.canSelectVisible(nodes))
            assertEquals(AgentAction.Tap(row.id), NodeRebind.align(AgentAction.Tap(row.id), nodes, nodes))
            assertNull(WhatsAppSearch.button(nodes))
            assertNull(WhatsAppSearch.field(nodes, name))
            assertNull(NodeRebind.align(AgentAction.Type(hint.id, name), nodes, nodes))
            assertNull(NodeRebind.align(AgentAction.Tap(row.id), nodes, nodes - hint + hint.copy(focused = true)))
        }
    }

    @Test fun newChatRequiresIndependentChatsContextAndFreshUniqueButton() {
        val nodes = listOf(chats, inline, newChat)
        val tap = AgentAction.Tap(newChat.id)
        assertEquals(tap, WhatsAppSearch.newChatButton(nodes))
        assertEquals(tap, WhatsAppSearch.newChatButton(listOf(chats, newChat.copy(contentDescription = "Nuevo chat"))))
        assertEquals(AgentAction.Tap(15), NodeRebind.align(tap, nodes, nodes - newChat + newChat.copy(id = 15)))
        for (changed in listOf(
            nodes - chats, nodes - chats + picker, nodes + section, nodes + newChat.copy(id = 15),
            nodes - newChat + newChat.copy(resourceId = "fab"),
            nodes - newChat + newChat.copy(contentDescription = "New call"),
            nodes - newChat + newChat.copy(contentDescription = "New group", text = "New chat"),
            nodes - newChat + newChat.copy(contentDescription = ""),
            nodes - newChat + newChat.copy(enabled = false), nodes - newChat + newChat.copy(clickable = false),
            nodes - newChat + newChat.copy(windowId = 12), nodes.map { it.copy(packageName = "com.whatsapp.w4b") },
            nodes - inline + inline.copy(focused = true), nodes - inline + query,
        )) {
            assertNull(WhatsAppSearch.newChatButton(changed))
            assertNull(NodeRebind.align(tap, nodes, changed))
        }
        assertNull(NodeRebind.align(tap, nodes, nodes - inline))
    }

    @Test fun revalidatesAtDispatchWithoutChangingOrdinaryWhatsAppCommands() {
        val tap = AgentAction.Tap(row.id)
        assertTrue(WhatsAppSearch.sameTarget(tap, results, results - row + row.copy(id = 15)))
        assertFalse(WhatsAppSearch.sameTarget(tap, results, results + title.copy(id = 12)))
        assertFalse(WhatsAppSearch.sameTarget(tap, results, results - query + query.copy(inputValue = "other")))
        val input = listOf(chats, field)
        assertFalse(WhatsAppSearch.sameTarget(AgentAction.Type(3, name), input, input - field + query))
        val start = listOf(chats, button)
        assertFalse(WhatsAppSearch.sameTarget(AgentAction.Tap(2), start, listOf(button)))
        val thread = listOf(field.copy(resourceId = "entry"))
        assertTrue(WhatsAppSearch.sameTarget(AgentAction.Type(3, "hello"), thread, thread))
        assertTrue(WhatsAppSearch.sameTarget(tap, listOf(row, title), listOf(row, title)))
    }
}
