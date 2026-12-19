package dev.skyfall

import dev.skyfall.core.*
import org.junit.Assert.*
import org.junit.Test

class WhatsAppRebindTest {
    private val header = UiNode(
        1, "TextView", "Marc Example", "", false, false, false,
        packageName = "com.whatsapp", resourceId = "conversation_contact_name", windowId = 3,
    )
    private val field = header.copy(id = 2, resourceId = "entry", className = "EditText", editable = true, text = "")
    private val send = header.copy(id = 3, resourceId = "send", text = "Send", clickable = true)

    @Test fun focusingCanChangeTheFieldIndexButCannotReplaceASavedDraft() {
        val type = AgentAction.Type(2, "Hello")
        val before = listOf(header, field)
        val focused = field.copy(id = 5, focused = true)
        assertEquals(AgentAction.Type(5, "Hello"), NodeRebind.align(type, before, listOf(header, focused)))
        for (text in listOf("Previously saved", "   ")) {
            val restored = listOf(header, focused.copy(inputValue = text))
            assertNull(NodeRebind.align(type, before, restored))
            assertNull(NodeRebind.align(type.copy(nodeId = 5), restored, restored))
        }
        assertNull(NodeRebind.align(type, before, listOf(header.copy(text = "Marc Other"), focused)))
        assertNull(NodeRebind.align(type, before, listOf(header.copy(windowId = 4), focused)))
    }

    @Test fun aSendButtonMustStillBelongToTheVerifiedConversation() {
        val draft = field.copy(text = "Hello", inputValue = "Hello")
        val before = listOf(header, draft, send)
        val tap = AgentAction.Tap(3)
        assertEquals(tap, NodeRebind.align(tap, before, before))
        assertNull(NodeRebind.align(tap, before, listOf(header, draft.copy(inputValue = "Hello "), send)))
        assertNull(NodeRebind.align(tap, before, listOf(header.copy(windowId = 4), draft.copy(windowId = 4), send)))
        assertNull(NodeRebind.align(tap, listOf(draft, send), listOf(draft, send)))
    }

    @Test fun aRecycledParentCannotHideAChangedOrNewlyAmbiguousTitle() {
        val row = header.copy(
            id = 4, text = "Pinned", resourceId = "contact_row_container", clickable = true,
            bounds = Bounds(0, 0, 400, 100),
        )
        val title = header.copy(resourceId = "conversations_row_contact_name", bounds = Bounds(40, 20, 350, 60))
        val before = listOf(row, title)
        val tap = AgentAction.Tap(4)
        assertEquals(tap, NodeRebind.align(tap, before, before))
        assertNull(NodeRebind.align(tap, before, listOf(row, title.copy(text = "Robin Lake"))))
        val another = listOf(
            row.copy(id = 5, bounds = Bounds(0, 100, 400, 200)),
            title.copy(id = 6, text = "Mark Winter", bounds = Bounds(40, 120, 350, 160)),
        )
        assertNull(NodeRebind.align(tap, before, before + another))
    }

    @Test fun rawWhatsAppDraftSurvivesCompactionWhileOtherLabelsStillTrim() {
        val raw = "  Hello   "
        val (text, _) = NodeLabels.textAndDescription(raw, "", preserveInput = ChatTargets.isEntry("com.whatsapp", "entry"))
        val editor = RawNode(className = "EditText", text = text, contentDescription = "", clickable = true,
            editable = true, scrollable = false, packageName = "com.whatsapp", resourceId = "entry")
        val compact = UiTreeCompactor.compact(editor).single()
        assertEquals(raw, compact.inputValue)
        assertEquals("Hello", compact.text)
        assertEquals("Hello", NodeLabels.textAndDescription(raw, "").first)
        assertFalse(ChatTargets.isEntry("other.app", "entry"))
        assertFalse(ChatTargets.isEntry("com.whatsapp", "search_input"))
    }
}
