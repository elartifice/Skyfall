package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.UiNode
import dev.skyfall.core.WriteActionSafeguard
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WriteActionSafeguardTest {
    private val nodes = listOf(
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
    )

    @Test
    fun typingSkipsTheTimerButStillRequiresAnExplicitCommand() {
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Type(10, "hello"), nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Type(10, ""), nodes))
        assertTrue(WriteActionSafeguard.requiresExplicitRequest(AgentAction.Type(10, "hello"), nodes))
    }

    @Test
    fun onlyOutboundTapsWait() {
        listOf(1, 5, 6).forEach { id ->
            assertTrue("node $id", WriteActionSafeguard.requiresConfirm(AgentAction.Tap(id), nodes))
        }
        assertTrue(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(11), nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(12), nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(7), nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(8), nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(9), nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(99), nodes))
    }

    @Test
    fun skipsTimerWithoutAuthorizingGuessedActions() {
        for (id in listOf(2, 3, 4)) {
            assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(id), nodes))
            assertTrue(WriteActionSafeguard.requiresExplicitRequest(AgentAction.Tap(id), nodes))
        }
        assertTrue(WriteActionSafeguard.isPayment(nodes[2]))
        assertTrue(WriteActionSafeguard.unnamedChange(nodes[1], "tap the second one"))
        assertFalse(WriteActionSafeguard.unnamedChange(nodes[1], "tap Delete"))
        assertTrue(WriteActionSafeguard.unnamedChange(nodes[3], "tap OK"))
        assertTrue(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(1), listOf(node(1, "Confirm upload"))))
        assertTrue(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(1), listOf(node(1, "Compartir"))))
    }

    @Test
    fun navigationDoesNotWait() {
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Back, nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Scroll("down"), nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.OpenApp("Settings"), nodes))
        assertFalse(WriteActionSafeguard.requiresConfirm(AgentAction.Answer("hello"), nodes))
    }

    @Test
    fun matchesLabelsCaseInsensitively() {
        assertTrue(WriteActionSafeguard.requiresConfirm(AgentAction.Tap(1), listOf(node(1, "SEND"))))
    }

    private fun node(id: Int, text: String, editable: Boolean = false) = UiNode(
        id = id,
        className = "Button",
        text = text,
        contentDescription = "",
        clickable = true,
        editable = editable,
        scrollable = false,
    )
}
