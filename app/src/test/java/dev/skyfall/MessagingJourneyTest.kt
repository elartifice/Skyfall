package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Only executing a control advances these synthetic screens. Captures can repeat freely. */
class MessagingJourneyTest {
    @Test fun naturalWhatsAppRequestIgnoresPreviewMentionsAndLeavesTheExactDraft() = runBlocking {
        for ((words, body) in listOf(
            "Tell Marc on WhatsApp I’m running ten minutes late." to "I’m running ten minutes late.",
            "Message Mark on WhatsApp See you at 5,  then wait in the search field!" to
                "See you at 5,  then wait in the search field!",
        )) {
            val phone = WhatsApp()
            val steps = phone.agent.run(words)
            assertEquals(listOf("openApp", "tap", "type"), steps.map { it.tool })
            assertTrue(steps.all { it.executed && it.path == Paths.FAST })
            assertEquals("Marc Example", phone.recipient)
            assertEquals(listOf(AgentAction.Type(6, body)), phone.holds)
            assertEquals(body, phone.draft)
            assertTrue(steps.last().forReview)
            assertEquals(StepCopy.Answer("Draft ready in WhatsApp. Review before sending."), StepPhrase.of(steps.last()))
            assertTrue(phone.outbox.isEmpty())
        }
    }

    @Test fun naturalWhatsAppRequestRefusesAmbiguousNamesAndSendChains() = runBlocking {
        for (words in listOf(
            "Tell Marc on WhatsApp I’m running ten minutes late.",
            "Message Marc Example on WhatsApp hello and send it",
        )) {
            val phone = WhatsApp(firstName = "Mark Winter")
            assertFalse(phone.agent.run(words).last().executed)
            assertNull(phone.recipient)
            assertTrue(phone.holds.isEmpty())
            assertEquals("", phone.draft)
            assertTrue(phone.outbox.isEmpty())
        }
    }

    @Test fun opensTheNamedRecipientAndSendsExactlyWhatWasDictatedOnce() = runBlocking {
        val phone = WhatsApp()
        val steps = phone.agent.run(
            """Open WhatsApp and open Mark’s chat and type "See you at 5, then call me!" and send a message"""
        )

        assertEquals(listOf("openApp", "tap", "type", "tap"), steps.map { it.tool })
        assertTrue(steps.all { it.executed && it.path == Paths.FAST })
        assertEquals(listOf("type", "tap"), phone.holds.map { it.tool })
        assertEquals(listOf("Marc Example" to "See you at 5, then call me!"), phone.outbox)
        assertEquals("", phone.draft)
    }

    @Test fun cancellingAtSendLeavesTheDraftInTheSecondChat() = runBlocking {
        val phone = WhatsApp(cancelSend = true)
        phone.agent.run("Open WhatsApp")
        phone.agent.run("Open the second chat")
        val steps = phone.agent.run("Type how are you doing and send a message")

        assertEquals("Marc Example", phone.recipient)
        assertEquals(listOf(AgentAction.Type(6, "how are you doing"), AgentAction.Tap(7)), phone.holds)
        assertEquals("cancelled", steps.last().detail)
        assertFalse(steps.last().executed)
        assertEquals("how are you doing", phone.draft)
        assertTrue(phone.outbox.isEmpty())
    }

    @Test fun ambiguousSpokenNameStopsBeforeOpeningEitherChat() = runBlocking {
        val phone = WhatsApp(firstName = "Mark Winter")
        phone.agent.run("Open WhatsApp")
        val refusal = phone.agent.run("Open Mark's chat and type hello and send it").single()

        assertFalse(refusal.executed)
        assertTrue(refusal.detail.contains("one chat"))
        assertNull(phone.recipient)
        assertTrue(phone.holds.isEmpty())
        assertEquals("", phone.draft)
        assertTrue(phone.outbox.isEmpty())
    }

    private class WhatsApp(
        firstName: String = "Robin Lake",
        private val cancelSend: Boolean = false,
    ) : DevicePort, RunSignals, ActionModel {
        val agent = SkyfallAgent(this, this, NoVision, this, settle = false)
        private val chats = mapOf(2 to firstName, 3 to "Marc Example")
        private var launched = false
        var recipient: String? = null
        var draft = ""
        val outbox = mutableListOf<Pair<String, String>>()
        val holds = mutableListOf<AgentAction>()

        private fun node(id: Int, text: String, resource: String) = UiNode(
            id, "Button", text, "", clickable = true, editable = false, scrollable = false,
            packageName = "com.whatsapp", resourceId = resource, windowId = 42,
        )

        override fun captureTree(): List<UiNode> {
            if (!launched) return emptyList()
            val name = recipient ?: return listOf(
                node(1, "Archived", "archived_chats"),
                node(2, "${chats.getValue(2)} · Ask Marc about tomorrow", "contact_row_container"),
                node(3, "${chats.getValue(3)} · See you soon", "contact_row_container"),
            )
            return buildList {
                add(node(5, name, "conversation_contact_name").copy(clickable = false))
                add(node(6, draft.ifEmpty { "Message" }, "entry").copy(
                    className = "EditText", role = "field", editable = true, focused = true, inputValue = draft,
                ))
                if (draft.isNotEmpty()) add(node(7, "Send", "send"))
            }
        }

        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            assertEquals(captureTree(), nodes)
            when (action) {
                AgentAction.OpenApp("WhatsApp") -> launched = true
                is AgentAction.Tap -> if (action.nodeId == 7) {
                    outbox += checkNotNull(recipient) to draft
                    draft = ""
                } else recipient = chats.getValue(action.nodeId)
                is AgentAction.Type -> {
                    assertEquals(6, action.nodeId)
                    draft = action.text
                }
                else -> error("Unexpected action $action")
            }
            return ExecResult(true, "ok", pendingReadback = action is AgentAction.Type)
        }

        override suspend fun confirm(action: AgentAction): Boolean {
            holds += action
            return !(cancelSend && action == AgentAction.Tap(7))
        }

        override fun stopped() = false
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
        override val ready = true
        override suspend fun score(prompt: String, continuations: List<String>): DoubleArray =
            error("Messaging should not need model inference")
    }
}
