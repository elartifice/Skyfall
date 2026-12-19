package dev.skyfall

import dev.skyfall.core.*
import dev.skyfall.core.WhatsAppComposer.Editor
import org.junit.Assert.*
import org.junit.Test

class WhatsAppComposerTest {
    private val header = UiNode(1, "TextView", "Example Person", "", false, false, false,
        packageName = "com.whatsapp", resourceId = "conversation_contact_name", windowId = 7)
    private val field = header.copy(id = 2, className = "EditText", text = "Message", inputValue = "Message",
        editable = true, clickable = true, resourceId = "entry", bounds = Bounds(126, 1225, 645, 1309))
    // The Pixel's ImageButton is visible but is not marked clickable.
    private val mic = header.copy(id = 3, className = "ImageButton", text = "", resourceId = "voice_note_btn",
        bounds = Bounds(879, 1211, 987, 1319))
    private val send = mic.copy(id = 4, resourceId = "send", text = "Send", clickable = true)
    private val empty = Editor("Message", "", -1, -1)
    private val literal = Editor("Message", "Message", 7, 7)
    private val screen = listOf(header, field, mic)
    private val write = AgentAction.Type(2, "Remember the demo")

    @Test fun pixelEmptyBeforeAndAfterFocusRebindsWithTheVisibleLabelPreserved() {
        val before = WhatsAppComposer.capture(screen, empty)
        val after = WhatsAppComposer.capture(listOf(header, field.copy(focused = true), mic), empty)
        assertEquals("Message", before[1].text)
        assertEquals("", before[1].inputValue)
        assertEquals(write, WhatsAppDraft.Request(header.text, write.text).draft(before))
        assertEquals(write, NodeRebind.align(write, before, after))
        assertEquals(mic, WhatsAppComposer.emptyIndicator(after, empty))
        assertFalse(WhatsAppComposer.canSend(after, empty))
        assertNull(NodeRebind.align(write, before, after - header + header.copy(text = "Another person")))
    }

    @Test fun literalMessageIsADraftEvenWhenItEqualsTheHintAndSelectionChanges() {
        val original = WhatsAppComposer.capture(screen, empty)
        val occupied = WhatsAppComposer.capture(listOf(header, field, send), literal)
        assertEquals("Message", occupied[1].inputValue)
        assertNull(WhatsAppDraft.Request(header.text, write.text).draft(occupied))
        assertNull(NodeRebind.align(write, original, occupied))
        assertNull(NodeRebind.align(write, occupied, occupied))
        assertTrue(WhatsAppComposer.canSend(occupied, literal))
        assertFalse(WhatsAppComposer.canSend(occupied, empty))
        assertFalse(WhatsAppComposer.canSend(occupied, literal.copy(text = "Changed")))
        assertTrue(WhatsAppComposer.needsReadback("Message"))
    }

    @Test fun eachIndependentFactIsRequiredAtCaptureAndAtDispatch() {
        for (nodes in listOf(
            screen - mic, screen + send, screen + mic.copy(id = 9),
            screen - mic + mic.copy(windowId = 8), screen - mic + mic.copy(enabled = false),
            screen - mic + mic.copy(bounds = Bounds(879, 500, 987, 610)),
            screen - header, screen + field.copy(id = 5), screen.map { it.copy(packageName = "other.app") },
        )) {
            assertNull(WhatsAppComposer.emptyIndicator(nodes, empty))
            assertEquals("Message", WhatsAppComposer.capture(nodes, empty).single { it.id == 2 }.inputValue)
        }
        for (editor in listOf(empty.copy(start = 0), empty.copy(end = 0), empty.copy(hint = "Message"),
            empty.copy(text = "Message "), empty.copy(text = " "), empty.copy(text = "Already typed"))) {
            assertNull(WhatsAppComposer.emptyIndicator(screen, editor))
            assertEquals(screen, WhatsAppComposer.capture(screen, editor))
        }
    }
}
