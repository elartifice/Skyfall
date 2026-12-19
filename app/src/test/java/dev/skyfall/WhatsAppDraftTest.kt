package dev.skyfall

import dev.skyfall.core.*
import org.junit.Assert.*
import org.junit.Test

class WhatsAppDraftTest {
    private val request = requireNotNull(WhatsAppDraft.parse("Tell Marc on WhatsApp I’m running ten minutes late."))
    private val header = UiNode(
        1, "TextView", "Marc Example", "", false, false, false,
        packageName = "com.whatsapp", resourceId = "conversation_contact_name", windowId = 3,
    )
    private val field = header.copy(id = 2, editable = true, text = "", resourceId = "com.whatsapp:id/entry")

    @Test fun keepsTheOriginalMessageIncludingQuotesSpacingAndFieldNames() {
        val body = "Bring “Té”  and cake, then wait in the search field."
        val words = "Please message Ana-María O’Neil on Whats App: $body"
        assertTrue(WhatsAppDraft.isRequest(words))
        assertEquals(WhatsAppDraft.Request("Ana-María O’Neil", body), WhatsAppDraft.parse(words))
        assertEquals("I’m running ten minutes late.", request.text)
    }

    @Test fun unrelatedCommandsAndDictationStayInTheirOwnRoutes() {
        for (words in listOf(
            "Type Tell Marc on WhatsApp hello", "Open WhatsApp", "Tell me about this screen",
            "Message Marc on Signal hello", "Send a message",
        )) {
            assertFalse(words, WhatsAppDraft.isRequest(words))
            assertNull(words, WhatsAppDraft.parse(words))
        }
    }

    @Test fun politeRequestsStayInTheDraftOnlyPath() {
        val words = "Could you please tell Marc on WhatsApp I’m running ten minutes late."
        assertTrue(WhatsAppDraft.isRequest(words))
        assertEquals(request, WhatsAppDraft.parse(words))
        assertTrue(WhatsAppDraft.isRequest("$words Then tap Send"))
        assertNull(WhatsAppDraft.parse("$words Then tap Send"))
    }

    @Test fun blocksIncompleteRecipientsAndChainedActionsBeforeOpeningTheApp() {
        for (words in listOf(
            "Tell Marc on WhatsApp", "Message on WhatsApp hi", "Tell Marc and Robin on WhatsApp hi",
            "Tell me on WhatsApp hi", "Tell Marc on WhatsApp hi and send it",
            "Tell Marc on WhatsApp hi then tap Send", "Message Marc on WhatsApp hello, open Clock",
            "Tell Marc on WhatsApp hi\nSend", "Tell tap(5) on WhatsApp hello",
            "Message Marc on WhatsApp tap(7)", "Tell Marc on WhatsApp hi\u202Eereht",
        )) {
            assertTrue(words, WhatsAppDraft.isRequest(words))
            assertNull(words, WhatsAppDraft.parse(words))
        }
    }

    @Test fun onlyAUniqueWhatsAppContactCanBeSelectedByName() {
        val row = header.copy(clickable = true, resourceId = "contact_row_container", role = "item")
        val rows = listOf(row)
        assertEquals(AgentAction.Tap(1), request.match(rows))
        assertNull(request.copy(recipient = "first").match(rows))
        assertNull(request.match(rows + row.copy(id = 2)))
        assertNull(request.match(listOf(row.copy(packageName = "other.app"))))
        assertNull(request.match(listOf(row.copy(text = "Marc & Robin"))))
    }

    @Test fun refusesToReplaceExistingTextOrTypeInAnUnverifiedThread() {
        assertEquals(AgentAction.Type(2, request.text), request.draft(listOf(header, field)))
        assertNull(request.draft(listOf(header, field.copy(inputValue = "my own draft"))))
        assertNull(request.draft(listOf(header.copy(text = "Marco Example"), field)))
        assertNull(request.draft(listOf(header, field.copy(resourceId = "search_input"))))
        assertNull(request.draft(listOf(header, field.copy(windowId = 4))))
        assertNull(request.draft(listOf(field)))
    }
}
