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
    private val newChat = AgentAction.Tap(4)
    private val search = AgentAction.Type(3, saved.name)
    private val write = AgentAction.Type(8, body)

    @Test fun oneOrBothSurnamesOrOnlyTheFirstNameResolveLocallyAndStopAtTheThread() = runBlocking {
        for (command in listOf(
            "Open Marc", "Open Marc Sanz", "Abre Marc López", "Open Mark San Lopez", "Open Mark San’s chat",
            "Open Marc Sanz López on WhatsApp", "Open WhatsApp and open Marc",
        )) {
            val phone = Phone(launched = true, visible = listOf(saved.name))
            val steps = phone.run(command)
            assertTrue(command, steps.all { it.executed })
            assertEquals(command, listOf(saved), phone.profiles)
            assertEquals(command, saved.name, phone.thread)
            assertEquals(CommandKind.CHAT_NAME, phone.kind)
            assertTrue(phone.actions.isEmpty() && phone.draft.isEmpty() && phone.query.isEmpty())
        }
        val tied = Phone(launched = true, visible = listOf(saved.name), people = listOf(saved, Person(7, "Mark Lopez")))
        assertEquals(Failure.CONTACT_AMBIGUOUS, tied.run("Open Marc López").single().failure)
        assertTrue(tied.actions.isEmpty() && tied.profiles.isEmpty())
    }

    @Test fun secondAndThirdUseOnlyVisibleChatsAndNeverQueryContacts() = runBlocking {
        for ((command, initial, index) in listOf(
            Triple("Open the second chat", true, 1),
            Triple("Open the third chat on WhatsApp", false, 2),
            Triple("Open WhatsApp and open chat number two", false, 1),
            Triple("Abre el tercer chat", true, 2),
        )) {
            val titles = listOf("Lee", "Hiking group", saved.name)
            val phone = Phone(launched = initial, inlinePrompt = true, visible = titles)
            val steps = phone.run(command)
            assertTrue(command, steps.all { it.executed })
            assertEquals(titles[index], phone.thread)
            assertEquals(CommandKind.CHAT_POSITION, phone.kind)
            assertEquals(index + 1, phone.requestedPosition)
            assertTrue(phone.lookups.isEmpty() && phone.profiles.isEmpty() && phone.holds.isEmpty())
            assertEquals((if (initial) emptyList() else listOf(correction)) + AgentAction.Tap(10 + 2 * index), phone.actions)
            assertTrue(phone.draft.isEmpty() && phone.query.isEmpty())
            val exported = LogExport.toJson(listOf(CommandRun("id", command, steps, false, 1L)), emptyList(), "CPU")
            for (name in titles) assertFalse(exported.contains(name))
        }
    }

    @Test fun absentOrReorderedPositionNeverTapsAndWrongThreadNeverCountsAsSuccess() = runBlocking {
        val titles = listOf("Lee", saved.name, "Robin")
        val missing = Phone(launched = true, visible = titles.take(1))
        assertFalse(missing.run("Open the third chat").single().executed)
        assertTrue(missing.actions.isEmpty() && missing.lookups.isEmpty())

        val limited = Phone(launched = true, visible = titles).apply { treeLimited = true }
        assertFalse(limited.run("Open the second chat").single().executed)
        assertTrue(limited.actions.isEmpty() && limited.lookups.isEmpty())

        val moved = Phone(launched = true, visible = titles).apply { beforeDispatch = { visible = titles.reversed() } }
        assertFalse(moved.run("Open the second chat").single().executed)
        assertTrue(moved.actions.isEmpty() && moved.lookups.isEmpty())

        val wrong = Phone(launched = true, visible = titles).apply { arrivalTitle = "Another person" }
        assertEquals(Failure.WHATSAPP_THREAD_UNVERIFIED, wrong.run("Open the second chat").single().failure)
        assertEquals(listOf(AgentAction.Tap(12)), wrong.actions)
        assertTrue(wrong.draft.isEmpty() && wrong.holds.isEmpty())
    }

    @Test fun uniqueVisibleSelfLabelCanOpenWithoutAddressBookOrDraftAccess() = runBlocking {
        for (suffix in listOf(" (You)", " (Tú)")) {
            val phone = Phone(launched = true, people = null, visible = listOf(saved.name + suffix))
            assertTrue(phone.run("Open Marc López").single().executed)
            assertEquals(listOf(AgentAction.Tap(10)), phone.actions)
            assertTrue(phone.query.isEmpty() && phone.draft.isEmpty() && phone.profiles.isEmpty())
        }
    }

    @Test fun existingConversationNeedsTheUserToReturnToChatsWithoutChangingTheDraft() = runBlocking {
        for (command in listOf(open, "Open the third chat")) {
            val phone = Phone(launched = true, people = null).apply {
                thread = "Another person"
                draft = "Unsent"
            }
            val failure = phone.run(command).single()
            assertEquals(Failure.WHATSAPP_NOT_READY, failure.failure)
            assertTrue(failure.detail.contains("Go back to WhatsApp Chats"))
            assertFalse(failure.detail.contains("Another person"))
            assertEquals("Unsent", phone.draft)
            assertTrue(phone.actions.isEmpty() && phone.profiles.isEmpty())
        }
    }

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

    @Test fun diagnosticsIdentifyWhichLocalContactCheckFailed() = runBlocking {
        val denied = Phone(people = null, launched = true)
        val missing = Phone(people = emptyList(), launched = true)
        val ambiguous = Phone(people = listOf(saved, saved.copy(id = 123)), launched = true)
        val invalid = Phone(launched = true)
        val steps = listOf(
            denied.run(open).single(), missing.run(open).single(), ambiguous.run(open).single(),
            invalid.run("Search for Marc or Ana").single(),
        )
        assertEquals(listOf(Failure.CONTACTS_UNAVAILABLE, Failure.CONTACT_NOT_FOUND,
            Failure.CONTACT_AMBIGUOUS, Failure.CONTACT_REQUEST), steps.map { it.failure })
        val exported = LogExport.toJson(listOf(CommandRun("id", open, steps, false, 1L)), emptyList(), "CPU")
        for (step in steps) assertTrue(exported.contains(requireNotNull(step.failure).name))
        for (privateText in listOf("Marc", "Mark", "Ana", "Lopez", "López")) assertFalse(exported.contains(privateText))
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

    @Test fun profileLandingOnChatsOpensTheVisiblePersonBesideAnIdleAiPrompt() = runBlocking {
        val phone = Phone(profileOnChats = true, inlinePrompt = true, visible = listOf(saved.name))
        val steps = phone.run(open)
        assertTrue(steps.all { it.executed })
        assertEquals(listOf(saved), phone.profiles)
        assertEquals(listOf(correction), phone.holds)
        assertEquals(listOf(AgentAction.Tap(10)), phone.actions)
        assertEquals(saved.name, phone.thread)
        assertEquals("", phone.query)
        assertEquals("", phone.draft)
    }

    @Test fun newChatPickerSearchesOnlyTheConfirmedNameBeforeOpeningOrDrafting() = runBlocking {
        for (profileOnChats in listOf(false, true)) {
            val phone = Phone(profile = profileOnChats, profileOnChats = profileOnChats, inlinePrompt = true)
            val steps = phone.run(if (profileOnChats) open else message)
            val navigation = listOf(newChat, AgentAction.Tap(2), search, AgentAction.Tap(20))
            assertEquals(listOf(saved), phone.profiles)
            assertTrue(steps.all { it.executed })
            assertEquals(saved.name, phone.query)
            assertEquals(saved.name, phone.thread)
            if (profileOnChats) {
                assertEquals(navigation, phone.actions)
                assertEquals(listOf(correction, search), phone.holds)
                assertEquals("", phone.draft)
                assertFalse(steps.last().forReview)
            } else {
                assertEquals(listOf(correction) + navigation + write, phone.actions)
                assertEquals(listOf(correction, search, write), phone.holds)
                assertEquals(body, phone.draft)
                assertTrue(steps.last().forReview)
            }
        }
    }

    @Test fun pickerRejectsUnverifiedNavigationAndNonSearchPrompts() = runBlocking {
        for (wrongScreen in listOf(true, false)) {
            val phone = Phone(profileOnChats = true, inlinePrompt = true)
            if (wrongScreen) phone.pickerTitle = "New call" else phone.pickerHint = "Ask Meta AI or Search"
            val last = phone.run(message).last()
            assertFalse(last.executed)
            assertEquals(Failure.WHATSAPP_SEARCH_UNAVAILABLE, last.failure)
            assertEquals(if (wrongScreen) listOf(newChat) else listOf(newChat, AgentAction.Tap(2)), phone.actions)
            assertEquals(listOf(correction), phone.holds)
            assertNull(phone.thread)
            assertEquals("", phone.query)
            assertEquals("", phone.draft)
        }
    }

    @Test fun ambiguousPickerResultsOrChangedThreadCannotReceiveTheDraft() = runBlocking {
        val duplicate = Phone(profileOnChats = true, inlinePrompt = true, results = listOf(saved.name, saved.name))
        val searched = listOf(newChat, AgentAction.Tap(2), search)
        assertEquals(Failure.WHATSAPP_RESULT_UNVERIFIED, duplicate.run(message).last().failure)
        assertEquals(searched, duplicate.actions)
        assertNull(duplicate.thread)
        assertEquals("", duplicate.draft)

        val changed = Phone(profileOnChats = true, inlinePrompt = true).apply { arrivalTitle = "Other person" }
        assertEquals(Failure.WHATSAPP_THREAD_UNVERIFIED, changed.run(message).last().failure)
        assertEquals(searched + AgentAction.Tap(20), changed.actions)
        assertEquals(listOf(correction, search), changed.holds)
        assertEquals("", changed.draft)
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
        var visible: List<String> = emptyList(),
        val results: List<String> = listOf(saved.name),
        var launched: Boolean = false,
        val profileOnChats: Boolean = false,
        val inlinePrompt: Boolean = false,
    ) : DevicePort, RunSignals, ActionModel {
        val lookups = mutableListOf<String>()
        val profiles = mutableListOf<Person>()
        val actions = mutableListOf<AgentAction>()
        val holds = mutableListOf<AgentAction>()
        val previews = mutableListOf<String>()
        var onConfirm: (AgentAction) -> Boolean = { true }
        var beforeDispatch: () -> Unit = {}
        var kind = CommandKind.OTHER
        var requestedPosition: Int? = null
        var treeLimited = false
        var current = true
        var arrivalTitle: String? = null
        var thread: String? = null
        var query = ""
        var draft = ""
        var pickerTitle = "New chat"
        var pickerHint = "Search"
        private var picker = false
        private var searching = false
        private val agent = SkyfallAgent(this, this, NoVision, this, settle = false)

        suspend fun run(words: String) = agent.run(words).also { steps ->
            assertTrue(steps.isNotEmpty() && steps.all { it.path == Paths.FAST })
        }

        override suspend fun findContacts(spoken: String): List<Person>? {
            lookups += spoken
            return people?.let { SpokenContacts.candidates(spoken, it) }
        }

        override suspend fun findOpenContacts(spoken: String): List<Person>? {
            lookups += spoken
            return people?.let { SpokenContacts.openingCandidates(spoken, it) }
        }

        override fun intent(kind: CommandKind) { this.kind = kind }
        override fun position(index: Int) { requestedPosition = index }

        override suspend fun currentContact(person: Person) = current && person == saved

        override suspend fun openProfile(person: Person): Boolean {
            profiles += person
            assertEquals(saved, person)
            if (profile) {
                launched = true
                thread = if (profileOnChats) null else arrivalTitle ?: person.name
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
            ScreenHeader(packageName = if (launched) "com.whatsapp" else "com.android.launcher3", treeLimited = treeLimited))

        override fun captureTree(): List<UiNode> {
            if (!launched) return emptyList()
            thread?.let { title ->
                return listOf(
                    node(7, "conversation_contact_name", title), field(8, "entry", draft),
                    node(9, "send", "Send").copy(clickable = true),
                )
            }
            return buildList {
                if (picker) {
                    add(node(1, "contact_picker_toolbar", pickerTitle))
                    if (searching) add(field(3, "search_src_text", query).copy(contentDescription = pickerHint))
                    else add(node(2, "action_search", "Search").copy(clickable = true))
                    if (!searching) return@buildList
                } else {
                    add(node(1, "TabBarButton_Chats", "Chats").copy(selected = true))
                    if (inlinePrompt) {
                        add(field(5, "search_input", "").copy(focused = false, contentDescription = "Ask Meta AI or Search"))
                        add(node(4, "new_chat_fab", "New chat").copy(clickable = true))
                    } else if (searching) add(field(3, "search_input", query))
                    else add(node(2, "menuitem_conversations_search", "Search").copy(clickable = true))
                }
                if (searching && query.isEmpty()) return@buildList
                val rows = if (searching) results else visible
                rows.forEachIndexed { index, title ->
                    val id = (if (searching) 20 else 10) + 2 * index
                    val y = 100 + 100 * index
                    add(node(id, if (picker) "contactpicker_row_container" else "contact_row_container", "").copy(
                        clickable = true, bounds = Bounds(0, y, 400, y + 90), role = "item"))
                    add(node(id + 1, if (picker) "contactpicker_row_name" else "conversations_row_contact_name", title).copy(
                        bounds = Bounds(50, y + 10, 350, y + 60)))
                }
            }
        }

        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            // Use the same last-moment check as the accessibility service.
            beforeDispatch()
            val fresh = NodeRebind.align(action, nodes, captureTree()) ?: return ExecResult(false, "changed")
            actions += fresh
            when (fresh) {
                correction -> launched = true
                newChat -> picker = true
                AgentAction.Tap(2) -> searching = true
                AgentAction.Tap(10) -> thread = arrivalTitle ?: visible.first()
                AgentAction.Tap(12) -> thread = arrivalTitle ?: visible[1]
                AgentAction.Tap(14) -> thread = arrivalTitle ?: visible[2]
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
