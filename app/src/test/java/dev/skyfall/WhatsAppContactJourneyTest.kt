package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.*
import dev.skyfall.core.SpokenContacts.Person
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WhatsAppContactJourneyTest {
    private val saved = Person(134, "Marc Sanz López")
    private val spoken = "Mark San Lopez"
    private val open = "Open $spoken on WhatsApp"
    private val body = "I’ll be there at 5."
    private val message = "Tell $spoken on WhatsApp $body"
    private val correction = AgentAction.OpenApp("WhatsApp")
    private val search = AgentAction.Type(3, saved.name)
    private val write = AgentAction.Type(8, body)

    @Test fun tapByNameUsesContactsAndMalformedLookupsStayLocal() = runBlocking {
        val phone = Phone()
        assertTrue(phone.run("Open WhatsApp and tap $spoken").single().executed)
        assertEquals(listOf(saved), phone.profiles)
        for (command in listOf("Find Marc and Ana on WhatsApp", "Search for Marc or Ana in WhatsApp",
            "Open WhatsApp and search for Mark and Ana", "Open WhatsApp Mark 123")) {
            val invalid = Phone()
            assertFalse(invalid.run(command).last().executed)
            assertTrue(invalid.actions.isEmpty() && invalid.lookups.isEmpty() && invalid.profiles.isEmpty())
        }
    }

    @Test fun confirmsTheResolvedNameBeforeOpeningItsProfileFromHome() = runBlocking {
        val phone = Phone()
        val step = phone.run(open).single()
        assertTrue(step.executed && step.pass)
        assertEquals("openApp", step.tool)
        assertEquals(spoken.lowercase(), phone.lookups.single().lowercase())
        assertEquals(listOf(correction), phone.holds)
        assertTrue(phone.previews.single().contains(saved.name))
        assertEquals(listOf(saved), phone.profiles)
        assertEquals(saved.name, phone.thread)
        assertTrue(phone.actions.isEmpty())
    }

    @Test fun withoutAProfileSearchesForTheSavedNameThenLeavesOnlyTheLiteralDraft() = runBlocking {
        // A visible row matching the transcript is not the corrected contact the user accepted.
        val phone = Phone(profile = false, visible = listOf(spoken))
        val steps = phone.run(message)
        assertEquals(listOf(saved), phone.profiles)
        assertEquals(listOf(correction, AgentAction.Tap(2), search, AgentAction.Tap(20), write), phone.actions)
        assertEquals(listOf(correction, search, write), phone.holds)
        assertEquals(saved.name, phone.query)
        assertEquals(saved.name, phone.thread)
        assertEquals(body, phone.draft)
        assertTrue(steps.all { it.executed })
        assertTrue(steps.last().forReview)
        assertTrue(phone.previews.last().contains(saved.name))
    }

    @Test fun aVisibleChatOpensButItsHeaderAloneCannotAuthorizeALaterDraft() = runBlocking {
        val phone = Phone(profile = false, visible = listOf(saved.name), launched = true)
        assertTrue(phone.run("Open ${saved.name} on WhatsApp").single().executed)
        assertEquals(listOf(AgentAction.Tap(10)), phone.actions)
        assertTrue(phone.holds.isEmpty())
        assertFalse(phone.run(message).last().executed)
        assertEquals(listOf(saved, saved), phone.profiles)
        assertEquals(listOf(AgentAction.Tap(10)), phone.actions)
        assertEquals("", phone.draft)
    }

    @Test fun aTypoOrUnavailableContactsNeverTypesAnUnresolvedNameIntoSearch() = runBlocking {
        for (people in listOf(null, emptyList(), listOf(saved))) {
            val phone = Phone(people = people, visible = listOf(saved.name), launched = true)
            assertFalse(phone.run("Open Mark Sand Lopez on WhatsApp").last().executed)
            assertTrue(phone.actions.isEmpty() && phone.profiles.isEmpty() && phone.holds.isEmpty())
        }
        val visibleOnly = Phone(people = null, visible = listOf(saved.name), launched = true)
        assertTrue(visibleOnly.run("Open ${saved.name} on WhatsApp").single().executed)
        assertEquals(listOf(AgentAction.Tap(10)), visibleOnly.actions)
    }

    @Test fun aSingleVisibleRowCannotBreakAnAddressBookTie() = runBlocking {
        for (other in listOf(Person(156, spoken), saved.copy(id = 157))) {
            val phone = Phone(people = listOf(saved, other), visible = listOf(spoken), launched = true)
            assertFalse(phone.run(open).single().executed)
            assertTrue(phone.actions.isEmpty() && phone.profiles.isEmpty() && phone.holds.isEmpty())
            assertNull(phone.thread)
        }
    }

    @Test fun refusesDuplicateSearchResultsAndLongerNamesWithTheSamePrefix() = runBlocking {
        for (results in listOf(listOf(saved.name, saved.name), listOf("${saved.name} Díaz"))) {
            val phone = Phone(profile = false, results = results)
            assertFalse(phone.run(message).last().executed)
            assertEquals(listOf(correction, AgentAction.Tap(2), search), phone.actions)
            assertNull(phone.thread)
            assertEquals("", phone.draft)
        }
    }

    @Test fun cancellationAndStaleIdentityStopAtEachConfirmation() = runBlocking {
        for (hold in listOf(correction, search, write)) {
            for (cancel in listOf(true, false)) {
                val phone = Phone(profile = hold != search)
                phone.onConfirm = { action ->
                    if (action == hold && !cancel) phone.current = false
                    action != hold || !cancel
                }
                val last = phone.run(message).last()
                assertFalse(last.executed)
                if (cancel) assertEquals("cancelled", last.detail)
                assertEquals(hold, phone.holds.last())
                if (hold == correction) assertTrue(phone.profiles.isEmpty())
                if (hold == search) assertEquals(listOf(correction, AgentAction.Tap(2)), phone.actions)
                else assertTrue(phone.actions.isEmpty())
                assertEquals("", phone.draft)
            }
        }
    }

    @Test fun aDifferentHeaderAfterProfileOrRowNavigationBlocksTyping() = runBlocking {
        for (profile in listOf(true, false)) {
            val phone = Phone(profile = profile, visible = listOf(saved.name))
            phone.arrivalTitle = "${saved.name} Díaz"
            assertFalse(phone.run(message).last().executed)
            assertEquals(listOf(correction), phone.holds)
            assertTrue(phone.actions.none { it is AgentAction.Type })
        }
    }

    @Test fun anExistingDraftOrAThreadSwitchDuringTheWriteHoldCannotBeOverwritten() = runBlocking {
        val occupied = Phone().apply { draft = "My note" }
        assertFalse(occupied.run(message).last().executed)
        assertEquals("My note", occupied.draft)
        assertTrue(occupied.actions.isEmpty())

        val switched = Phone()
        switched.onConfirm = { action ->
            if (action == write) switched.thread = "Another person"
            true
        }
        assertFalse(switched.run(message).last().executed)
        assertTrue(switched.actions.isEmpty())
    }

    @Test fun aChainedSendRequestStopsBeforeLookingAnyoneUp() = runBlocking {
        val phone = Phone()
        assertFalse(phone.run("Tell $spoken on WhatsApp hello and send it").single().executed)
        assertTrue(phone.lookups.isEmpty() && phone.actions.isEmpty() && phone.profiles.isEmpty())
    }

    /** Android returns aggregate IDs. WhatsApp has its own search controls, row IDs and thread title. */
    private inner class Phone(
        val people: List<Person>? = listOf(saved),
        val profile: Boolean = true,
        val visible: List<String> = emptyList(),
        val results: List<String> = listOf(saved.name),
        var launched: Boolean = false,
    ) : DevicePort, RunSignals, ActionModel {
        val lookups = mutableListOf<String>()
        val profiles = mutableListOf<Person>()
        val actions = mutableListOf<AgentAction>()
        val holds = mutableListOf<AgentAction>()
        val previews = mutableListOf<String>()
        var onConfirm: (AgentAction) -> Boolean = { true }
        var current = true
        var arrivalTitle: String? = null
        var thread: String? = null
        var query = ""
        var draft = ""
        private var searching = false
        private val agent = SkyfallAgent(this, this, NoVision, this, settle = false)

        suspend fun run(words: String) = agent.run(words).also { steps ->
            assertTrue(steps.isNotEmpty() && steps.all { it.path == Paths.FAST })
        }

        override suspend fun findContacts(spoken: String): List<Person>? {
            lookups += spoken
            return people?.let { SpokenContacts.candidates(spoken, it) }
        }

        override suspend fun currentContact(person: Person) = current && person == saved

        override suspend fun openProfile(person: Person): Boolean {
            profiles += person
            assertEquals(saved, person)
            if (profile) {
                launched = true
                thread = arrivalTitle ?: person.name
            }
            return profile
        }

        private fun node(id: Int, resource: String, text: String) = UiNode(
            id, "TextView", text, "", false, false, false, packageName = "com.whatsapp",
            resourceId = resource, windowId = 31,
        )

        private fun field(id: Int, resource: String, value: String) = node(id, resource, value).copy(
            className = "EditText", role = "field", editable = true, focused = true, inputValue = value,
        )

        override fun captureScreen() = ScreenSnap(captureTree(),
            ScreenHeader(packageName = if (launched) "com.whatsapp" else "com.android.launcher3"))

        override fun captureTree(): List<UiNode> {
            if (!launched) return emptyList()
            thread?.let { title ->
                return listOf(
                    node(7, "conversation_contact_name", title), field(8, "entry", draft),
                    node(9, "send", "Send").copy(clickable = true),
                )
            }
            return buildList {
                add(node(1, "TabBarButton_Chats", "Chats").copy(selected = true))
                if (searching) add(field(3, "search_input", query))
                else add(node(2, "menuitem_conversations_search", "Search").copy(clickable = true))
                if (searching && query.isEmpty()) return@buildList
                val rows = if (searching) results else visible
                rows.forEachIndexed { index, title ->
                    val id = (if (searching) 20 else 10) + 2 * index
                    val y = 100 + 100 * index
                    add(node(id, "contact_row_container", "").copy(
                        clickable = true, bounds = Bounds(0, y, 400, y + 90), role = "item"))
                    add(node(id + 1, "conversations_row_contact_name", title).copy(
                        bounds = Bounds(50, y + 10, 350, y + 60)))
                }
            }
        }

        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            // Use the same last-moment check as the accessibility service.
            val fresh = NodeRebind.align(action, nodes, captureTree()) ?: return ExecResult(false, "changed")
            actions += fresh
            when (fresh) {
                correction -> launched = true
                AgentAction.Tap(2) -> searching = true
                AgentAction.Tap(10) -> thread = arrivalTitle ?: visible.first()
                AgentAction.Tap(20) -> thread = arrivalTitle ?: results.first()
                search -> query = search.text
                write -> draft = write.text
                AgentAction.Tap(9) -> error("A contact request must never press Send")
                else -> error("Unexpected action $fresh")
            }
            return ExecResult(true, "ok", pendingReadback = fresh is AgentAction.Type)
        }

        override fun stopped() = false
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) {
            if (countdownSec != null) {
                assertEquals(5, countdownSec)
                previews += subtitle
            }
        }
        override suspend fun confirm(action: AgentAction): Boolean {
            holds += action
            return onConfirm(action)
        }

        override val ready = false
        override suspend fun score(prompt: String, continuations: List<String>): DoubleArray =
            error("A named WhatsApp journey must stay local and deterministic")
    }
}
