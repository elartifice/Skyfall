package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.Bounds
import dev.skyfall.core.ChatTargets
import dev.skyfall.core.NodeRebind
import dev.skyfall.core.RawNode
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTargetsTest {
    @Test fun communityRowsVerifyByPositionOnlyAndNeverActAsMessageRecipients() {
        val header = UiNode(1, "RelativeLayout", "", "", false, false, false, packageName = "com.whatsapp",
            resourceId = "community_navigation_header", bounds = Bounds(0, 113, 1008, 401), windowId = 21)
        val name = header.copy(id = 2, className = "TextView", text = "Local Walks",
            resourceId = "community_navigation_communityName", bounds = Bounds(225, 239, 586, 310))
        val nodes = listOf(header, name)
        assertTrue(ChatTargets.openedPosition("Local Walks", nodes))
        assertFalse(ChatTargets.opened("Local Walks", nodes))
        assertFalse(ChatTargets.matchesThread("Local Walks", nodes))
        assertFalse(ChatTargets.openedPosition("Other", nodes))
        assertFalse(ChatTargets.openedPosition("Local Walks", nodes + name))
        assertFalse(ChatTargets.openedPosition("Local Walks", listOf(header, name.copy(windowId = 22))))
    }

    private val rows = listOf(
        item(1, "WhatsApp", 0, "title"),
        item(2, "Ask Meta AI or Search", 10, "my_search_bar"),
        item(3, "Archived · 4", 100, ""),
        item(4, "Pinned · Riley Lee · 12:05 · Marc", 200),
        child(5, "Riley Lee", 200, "conversations_row_contact_name"),
        child(6, "Marc", 200, "single_msg_tv"),
        item(7, "Marc Silva · 12:01 · Tomorrow", 300),
        child(8, "Marc Silva", 300, "com.whatsapp:id/conversations_row_contact_name"),
        child(9, "Marc Silva", 300, "contact_photo").copy(clickable = true),
        item(10, "Hiking group", 400),
        child(11, "Hiking group", 400, "conversations_row_contact_name"),
        item(12, "Lee Taylor", 500),
        child(13, "Lee Taylor", 500, "conversations_row_contact_name"),
        item(14, "Chats", 600, "navigation_chats"),
    )

    @Test
    fun spokenNamesMatchTheUniqueTitleAndTapTheRow() {
        for (command in listOf(
            "Open Mark’s chat.", "Open Mark chat", "open marks chat", "Open the chat with Marc",
            "Please open Marc Silva's conversation in WhatsApp", "Abre el chat de Marc",
        )) {
            assertTrue(command, ChatTargets.isChatRequest(command))
            assertEquals(command, AgentAction.Tap(7), ChatTargets.match(command, rows))
        }
        assertEquals("Marc Silva", ChatTargets.titleFor(7, rows))
        assertEquals("Riley Lee", ChatTargets.titleFor(4, rows))
        assertNull(ChatTargets.match("open Tomorrow's chat", rows))
        assertNull(ChatTargets.match("open Marc's chat", rows.filterNot { it.id in 7..9 }))
        assertNull(ChatTargets.match("open Marco's chat", rows))
    }

    @Test
    fun ordinalsFollowScreenOrderAndCountPinnedConversations() {
        for (command in listOf("Open the second chat", "Open the 2nd chat", "Open chat number two", "Abre el segundo chat")) {
            assertEquals(command, AgentAction.Tap(7), ChatTargets.match(command, rows.reversed()))
        }
        assertEquals(AgentAction.Tap(4), ChatTargets.match("Open the first chat", rows))
        assertNull(ChatTargets.match("Open the third chat", rows))
        assertEquals(AgentAction.Tap(12), ChatTargets.match("Open the fourth chat", rows))
        assertNull(ChatTargets.match("Open the fifth chat", rows))
        assertNull(ChatTargets.match("Open the second chat", rows.filterNot { it.id == 5 }))
    }

    @Test fun standalonePositionCountsRealConversationsIncludingGroupsButNeverSelectsTheAvatarOrHeader() {
        val nested = item(15, "More", 300, "conversations_row_content").copy(
            bounds = Bounds(40, 300, 390, 385), depth = 3)
        val wrapper = item(16, "", 300, "conversations_row_header").copy(
            clickable = false, bounds = Bounds(40, 302, 390, 350))
        val partial = item(17, "", 590)
        val screen = (rows + nested + wrapper + partial).reversed()
        assertEquals(4, ChatTargets.visibleCount(screen))
        assertEquals(AgentAction.Tap(7), ChatTargets.visiblePosition(2, screen))
        assertEquals(AgentAction.Tap(10), ChatTargets.visiblePosition(3, screen))
        assertNull(ChatTargets.visiblePosition(5, screen))
        assertNull(ChatTargets.match("Open the third chat", screen))
        assertNull(ChatTargets.openingRow("Marc", false, screen - screen.single { it.id == 8 }))
        val moved = screen.map { if (it.id == 11) it.copy(text = "Another group") else it }
        assertNull(NodeRebind.align(AgentAction.Tap(7), screen, moved))
        assertNull(NodeRebind.align(AgentAction.Tap(10), screen, moved))
    }

    @Test fun ordinalCannotChooseAContactPickerSearchResultOrCallsRow() {
        for (marker in listOf(
            item(15, "Calls", 0, "TabBarButton_Calls").copy(selected = true),
            item(15, "Lee", 0, "search_input").copy(editable = true, focused = true),
            child(15, "Lee", 0, "contactpicker_row_name"),
            child(15, "Messages", 0, "search_section_header"),
        )) {
            assertNull(marker.resourceId, ChatTargets.visiblePosition(2, rows + marker))
            assertNull(marker.resourceId, NodeRebind.align(AgentAction.Tap(7), rows, rows + marker))
        }
        assertNull(ChatTargets.visiblePosition(2, rows.map { it.copy(packageName = "another.app") }))
        assertNull(ChatTargets.visiblePosition(2, rows.filterNot { it.id == 5 }))
        assertNull(ChatTargets.visiblePosition(2, rows + item(15, "Marc Silva", 700) +
            child(16, "Marc Silva", 700, "conversations_row_contact_name")))
        assertNull(ChatTargets.match("Open the 2rd chat", rows))
        assertNull(ChatTargets.match("Open the chat with 2", rows))
    }

    @Test
    fun clickableRowCanWrapNestedNonClickableContainers() {
        fun view(
            id: String,
            text: String = "",
            clickable: Boolean = false,
            children: List<RawNode> = emptyList(),
        ) = RawNode(
            className = if (text.isEmpty()) "FrameLayout" else "TextView",
            text = text, contentDescription = "", clickable = clickable,
            editable = false, scrollable = false, packageName = "com.whatsapp",
            resourceId = id, bounds = Bounds(0, 100, 400, 200), children = children,
        )
        val title = view("conversations_row_contact_name", "Marc Silva")
        val wrapper = view("contact_row_container", "Details", children = listOf(title))
        val child = view("conversations_row", "Pinned", children = listOf(wrapper))
        val parent = view("", "Contact", clickable = true, children = listOf(child))
        val nodes = UiTreeCompactor.compact(parent)
        val row = nodes.single { it.clickable }
        assertTrue(nodes.count { !it.clickable } >= 3)
        assertEquals(AgentAction.Tap(row.id), ChatTargets.match("Open Mark chat", nodes))
        assertEquals("Marc Silva", ChatTargets.titleFor(row.id, nodes))
    }

    @Test
    fun disabledRowsDoNotShiftTheOrdinalAndWindowsCannotBeMixed() {
        val disabled = rows.map { if (it.id == 4) it.copy(enabled = false) else it }
        assertNull(ChatTargets.match("Open the first chat", disabled))
        assertNull(ChatTargets.match("Open Riley chat", disabled))
        assertEquals(AgentAction.Tap(7), ChatTargets.match("Open the second chat", disabled))
        val changedWindow = rows.map { if (it.id == 8) it.copy(windowId = 2) else it }
        assertNull(ChatTargets.match("Open Marc chat", changedWindow))
    }

    @Test
    fun ambiguousNamesAndGroupsAreNeverGuessed() {
        val duplicate = rows + item(15, "Mark Lee", 700) + child(16, "Mark Lee", 700, "conversations_row_contact_name")
        assertNull(ChatTargets.match("Open Mark chat", duplicate))
        assertEquals(AgentAction.Tap(7), ChatTargets.match("Open Marc Silva's chat", duplicate))
        val exactDuplicate = rows + item(15, "Marc Silva", 700) + child(16, "Marc Silva", 700, "conversations_row_contact_name")
        assertNull(ChatTargets.match("Open Marc Silva chat", exactDuplicate))
        assertNull(ChatTargets.match("Open the second chat", exactDuplicate))
        assertNull(ChatTargets.match("Open Hiking chat", rows))
        val withSender = rows + child(15, "Dana", 300, "msg_from_tv")
        assertNull(ChatTargets.match("Open Marc chat", withSender))
        assertNull(ChatTargets.match("Open Marc chat", rows.map { it.copy(packageName = "other.app") }))
    }

    @Test
    fun mergedRowsOnlyUseTheFirstSegmentAndIgnoreUnrelatedCommands() {
        val merged = listOf(
            item(1, "Riley · Marc called me", 0, ""),
            item(2, "Marc Silva · Riley", 100, ""),
        )
        assertEquals(AgentAction.Tap(2), ChatTargets.match("Open Marc chat", merged))
        assertNull(ChatTargets.match("Open Marc chat", merged.take(1)))
        for (command in listOf("open WhatsApp", "open ChatGPT", "tap Chats", "type open Marc chat", "Open new chat")) {
            assertFalse(command, ChatTargets.isChatRequest(command))
        }
    }

    @Test
    fun chainedWritesRequireTheFullVerifiedThreadAndComposer() {
        val title = child(1, "Marc Silva", 10, "conversation_contact_name")
        val field = child(2, "Message", 800, "entry").copy(editable = true)
        val message = child(3, "Marc Silva", 400, "message_text")
        val thread = listOf(title, field, message)
        assertTrue(ChatTargets.matchesThread("Marc Silva", thread))
        assertFalse(ChatTargets.matchesThread("Marc", thread))
        assertFalse(ChatTargets.matchesThread("Mark Silva", thread))
        assertFalse(ChatTargets.matchesThread("Marc Silva", listOf(field, message)))
        assertFalse(ChatTargets.matchesThread("Marc Silva", listOf(title.copy(text = "Riley"), field, message)))
        assertFalse(ChatTargets.matchesThread("Marc Silva", listOf(title, field.copy(resourceId = "search_input"))))
        assertFalse(ChatTargets.matchesThread("Marc Silva", thread + title.copy(id = 9)))
        assertFalse(ChatTargets.matchesThread("Marc Silva", listOf(title, field.copy(packageName = "other.app"))))
        assertFalse(ChatTargets.matchesThread("Marc Silva", listOf(title, field.copy(windowId = 2))))
        assertFalse(ChatTargets.matchesThread("Marc Silva", listOf(title, field.copy(enabled = false))))
        assertFalse(ChatTargets.matchesThread("Marc Silva", rows + field))
        assertNull(ChatTargets.match("Open Marc chat", thread))
    }

    private fun item(id: Int, label: String, top: Int, resource: String = "contact_row_container") =
        UiNode(
            id, "FrameLayout", label, "", clickable = true, editable = false, scrollable = false,
            packageName = "com.whatsapp", role = "item", bounds = Bounds(0, top, 400, top + 90),
            resourceId = resource,
        )

    private fun child(id: Int, label: String, top: Int, resource: String) =
        UiNode(
            id, "TextView", label, "", clickable = false, editable = false, scrollable = false,
            packageName = "com.whatsapp", role = "text", bounds = Bounds(60, top + 8, 320, top + 40),
            resourceId = resource,
        )
}
