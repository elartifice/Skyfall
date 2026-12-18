package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.Screen
import dev.skyfall.core.UiNode
import dev.skyfall.core.WriteActionSafeguard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WriteActionSafeguardTest {
    private val screen = Screen(
        listOf(
            node(1, "Send"),
            node(2, "Delete"),
            node(3, "Pay now"),
            node(4, "Confirm"),
            node(5, "Submit"),
            node(6, "Send message"),
            node(7, "Settings"),
            node(8, "Submitted"),
            node(9, "paypal"),
            node(10, "Search", editable = true),
            node(11, "Post"),
            node(12, "New post"),
            node(13, "Reply"),
            node(14, "", description = "Enviar"),
            node(15, "", viewId = "com.whatsapp:id/send"),
            node(16, "Post", viewId = "com.twitter.android:id/composer_write"),
            node(17, "Dad", parts = listOf("Dad", "I'll pay you back, send me the total")),
            node(18, "Posts"),
        ),
    )

    private fun held(id: Int): Boolean = WriteActionSafeguard.requiresConfirm(AgentAction.Tap(id), screen)

    @Test
    fun whatLeavesThePhoneOrIsLostWaits() {
        listOf(1, 2, 3, 4, 5, 6, 11, 13, 14, 15).forEach { id -> assertTrue("node $id", held(id)) }
    }

    @Test
    fun ordinaryTapsDoNotWait() {
        listOf(7, 8, 9, 12, 18, 99).forEach { id -> assertFalse("node $id", held(id)) }
    }

    @Test
    fun aKnownControlIsJudgedByItsJobNotItsLabel() {
        assertTrue("WhatsApp's send button has no text at all", held(15))
        assertFalse("X's compose button may be labelled Post; it opens an editor", held(16))
    }

    @Test
    fun aRowIsJudgedByItsTitleNotByTheMessageInIt() {
        assertFalse(held(17))
    }

    @Test
    fun typingFillsAFieldAndIsNotHeld() {
        // HOLD_TYPING is the one switch that puts the old behaviour back.
        assertEquals(WriteActionSafeguard.HOLD_TYPING, WriteActionSafeguard.requiresConfirm(AgentAction.Type(10, "hello"), screen))
        assertFalse(WriteActionSafeguard.HOLD_TYPING)
    }

    @Test
    fun aTapWithNoElementUnderItIsAlwaysHeld() {
        assertTrue(WriteActionSafeguard.requiresConfirm(AgentAction.TapPoint(10, 10), screen))
    }

    @Test
    fun navigationDoesNotWait() {
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Back, screen))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Scroll("down"), screen))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.OpenApp("Settings"), screen))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Answer("hello"), screen))
    }

    @Test
    fun matchesLabelsCaseInsensitively() {
        assertTrue(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(1), Screen(listOf(node(1, "SEND")))))
    }

    @Test
    fun thePreviewNamesTheButtonAndTheWords() {
        val draft = Screens.load("whatsapp_chat_draft.tree")
        val send = draft.nodes.first { it.idName == "send" }
        assertEquals("Send: “how are you”", WriteActionSafeguard.preview(AgentAction.Tap(send.id), draft))
        assertEquals("Delete", WriteActionSafeguard.preview(AgentAction.Tap(2), Screen(listOf(node(2, "Delete")))))
        assertEquals("Type “hello”", WriteActionSafeguard.preview(AgentAction.Type(10, "hello"), screen))
    }

    private fun node(
        id: Int,
        text: String,
        editable: Boolean = false,
        description: String = "",
        viewId: String = "",
        parts: List<String>? = null,
    ) = UiNode(
        id = id,
        className = "Button",
        text = parts?.joinToString(" ") ?: text,
        contentDescription = description,
        clickable = true,
        editable = editable,
        scrollable = false,
        parts = parts ?: if (text.isBlank()) emptyList() else listOf(text),
        viewId = viewId,
    )
}
