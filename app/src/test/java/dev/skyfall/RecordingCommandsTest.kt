package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Synthetic screens and messages only. The private recording is never part of the test suite. */
class RecordingCommandsTest {
    private val x = "com.twitter.android"
    private val whatsapp = "com.whatsapp"
    private fun control(id: Int, label: String, pkg: String = x, resource: String = "") = UiNode(
        id, "Button", label, "", clickable = true, editable = false, scrollable = false,
        packageName = pkg, resourceId = resource, windowId = 22,
    )
    private val field = control(5, "What’s happening?", resource = "tweet_text").copy(
        editable = true, focused = true, role = "field", className = "EditText",
    )
    private val post = control(6, "Post")
    private val chatField = field.copy(packageName = whatsapp, resourceId = "entry", text = "Message")
    private val send = control(7, "Send", whatsapp, "send")

    @Test fun launcherIgnoresTheCommandFieldAndOldChatBubbles() {
        val chat = listOf(
            control(1, "Open Clock and tap Alarm", "dev.skyfall").copy(editable = true, focused = true),
            control(2, "Open Clock and then what is on my screen", "dev.skyfall"),
        )
        assertEquals(AgentAction.OpenApp("Clock"), FastPath.match("Open Clock", chat))
        assertNull(FastPath.visibleTap("Clock", chat))
        val elsewhere = listOf(field.copy(text = "open clock and tap alarm"))
        assertEquals(AgentAction.OpenApp("clock"), FastPath.match("open clock", elsewhere))
        val tab = control(5, "Clock", "com.google.android.deskclock").copy(role = "tab")
        assertEquals(AgentAction.Tap(5), FastPath.match("open Clock", listOf(tab)))
    }

    @Test fun permissionAndInstallPromptsCannotBeDelegated() = runBlocking {
        for (pkg in listOf("com.android.packageinstaller", "com.google.android.permissioncontroller", "com.android.vending", "dev.skyfall")) {
            val fixture = Fixture(listOf(control(1, "Allow", pkg)), true, true, manualPackage = pkg)
            for (request in listOf("tap Allow", "what color is that icon?", "scroll down", "type hello")) {
                assertFalse(request, fixture.agent.run(request).single().executed)
            }
            assertTrue(fixture.dispatched.isEmpty())
            assertEquals(0, fixture.models)
            assertEquals(0, fixture.queries)
        }
        val settings = Fixture(listOf(control(2, "Allow from this source", "com.android.settings")), true, true)
        assertFalse(settings.agent.run("tap Allow from this source").single().executed)
        assertTrue(settings.dispatched.isEmpty())
    }

    @Test fun clockAndCalendarUseDedicatedAndroidScreens() {
        assertEquals(AgentAction.OpenPage(AgentAction.Page.ALARMS), FastPath.match("open the alarm clock", listOf(field)))
        for (words in listOf("create new event", "add new event", "create a new calendar event")) {
            assertEquals(AgentAction.OpenPage(AgentAction.Page.EVENT), FastPath.match(words, emptyList()))
        }
        val clock = control(4, "Clock", "com.google.android.deskclock", "tab_menu_clock").copy(role = "tab")
        assertEquals(AgentAction.Tap(4), FastPath.match("change to work lock", listOf(clock)))
    }

    @Test fun keepsDictationLiteralAndSeparatesOnlyExplicitSend() {
        assertEquals(listOf("type how are you doing", "send message"),
            FastPath.splitClauses("type how are you doing and send a message"))
        for (phrase in listOf("meet in the park", "click then open settings", "stop!", "How are you?")) {
            assertEquals(listOf("type $phrase"), FastPath.splitClauses("type $phrase"))
            assertEquals(AgentAction.Type(5, phrase), FastPath.match("type $phrase", listOf(chatField)))
        }
        val quoted = """type "meet in the park and send it""" + '"'
        assertEquals(listOf(quoted), FastPath.splitClauses(quoted))
        assertEquals("meet in the park and send it", FastPath.draftText(quoted))
        assertEquals("meet me in the park", FastPath.draftText("type meet me in the park in message field"))
        assertEquals(listOf("what is on this screen and tap Send"), FastPath.splitClauses("what is on this screen and tap Send"))
    }

    @Test fun xTimelineAndDraftAreImmediateButOnlyExplicitPublicationStartsTheTimer() = runBlocking {
        val home = Fixture(listOf(control(1, "For you"), control(2, "Following"), post), false, false)
        home.agent.run("start a new post")
        assertEquals(listOf(AgentAction.Tap(6)), home.dispatched)
        assertTrue(home.approvals.isEmpty())
        val editor = Fixture(listOf(field, post), false, false)
        editor.agent.run("type today's notes in the X post")
        assertEquals(listOf(AgentAction.Type(5, "today's notes")), editor.dispatched)
        assertTrue(editor.approvals.isEmpty())
        val filled = Fixture(listOf(field.copy(text = "draft", inputValue = "draft"), post), false, false)
        filled.agent.run("publish")
        assertEquals(listOf(AgentAction.Tap(6)), filled.approvals)
    }

    @Test fun xDraftDoesNotPublishAndNeverFillsADirectMessage() {
        val composer = listOf(field, post)
        assertEquals(AgentAction.Tap(3), FastPath.match("start a new post", listOf(control(3, "New post"))))
        for (words in listOf("say Skyfall is amazing", "type Skyfall is amazing", "type Skyfall is amazing in the ex post")) {
            assertEquals(AgentAction.Type(5, "Skyfall is amazing"), FastPath.match(words, composer))
        }
        assertEquals(AgentAction.Tap(6), FastPath.match("tap post", composer))
        val dm = listOf(field.copy(text = "Message", resourceId = "dm_entry"), control(8, "Send"))
        assertNull(FastPath.match("start a new post", dm))
        assertNull(FastPath.match("type hello in the X post", dm))
        assertNull(FastPath.match("click send", listOf(send)))
        assertNull(FastPath.match("click send", listOf(chatField, send.copy(enabled = false))))
    }

    @Test fun genericTapsCannotSubmitAndFuzzyMatchesDoNotSend() = runBlocking {
        val chat = Fixture(listOf(chatField, send), ready = true, hints = true)
        for (command in listOf("tap sand", "show me Send", "go to Send")) {
            assertFalse(command, chat.agent.run(command).single().executed)
        }
        assertTrue(chat.dispatched.isEmpty())
        assertNull(FastPath.match("press the Send button", listOf(send)))
        assertNull(FastPath.match("tap Post button", listOf(post)))
        assertEquals(AgentAction.Tap(7), FastPath.match("press the Send button", listOf(chatField, send)))
        assertEquals(AgentAction.Tap(6), FastPath.match("tap Post button", listOf(field, post)))
    }

    @Test fun timelinePlusAndExactNavigationLabels() {
        val timeline = listOf(control(1, "For you"), control(2, "Following"), post)
        assertEquals(AgentAction.Tap(6), FastPath.match("start a new post", timeline))
        assertNull(FastPath.match("start a new post", listOf(post)))
        assertEquals(AgentAction.Done, FastPath.match("start a new post", timeline + field))
        val menu = listOf(control(1, "Menu"), control(2, "Photos"))
        assertEquals(AgentAction.Tap(1), FastPath.match("tap Menu", menu))
        assertEquals(AgentAction.Tap(2), FastPath.match("show me the photos", menu))
        assertNull(FastPath.match("show me photos", menu + control(3, "Photos")))
    }

    @Test fun longScreensKeepTheBottomComposerAndVisibleContactNames() {
        val children = (1..200).map { RawNode(it, "TextView", "Line $it", "", false, false, false) }
        val root = RawNode(0, "FrameLayout", "", "", false, false, false, children = children + listOf(
            RawNode(205, "EditText", "", "Message", true, true, false, focused = true, resourceId = "entry"),
            RawNode(206, "Button", "Send", "", true, false, false, resourceId = "send"),
        ))
        val visible = UiTreeCompactor.compact(root)
        assertTrue(FastPath.match("type how are you", visible) is AgentAction.Type)
        assertTrue(FastPath.match("send message", visible) is AgentAction.Tap)
        assertTrue(AndySelect.modelNodes(visible).size <= 40)
    }

    @Test fun sameBoundsAndIndexCannotRedirectAWrite() {
        val header = control(8, "Example contact", whatsapp, "conversation_contact_name")
        val original = listOf(header, chatField, send)
        val tap = AgentAction.Tap(send.id)
        assertNull(NodeRebind.align(tap, original, listOf(header.copy(text = "Other contact"), chatField, send)))
        assertNull(NodeRebind.align(tap, original, listOf(header, chatField, send.copy(text = "Pay"))))
        assertNull(NodeRebind.align(tap, original, listOf(header, chatField, send.copy(windowId = 23))))
        assertNull(NodeRebind.align(AgentAction.Type(5, "draft"), original, listOf(header, field, send)))
    }

    @Test fun noRetryOrFallbackOnFailedWritesOrAmbiguousRequests() = runBlocking {
        val fixture = Fixture(listOf(chatField, send), ready = true, hints = true)
        val steps = fixture.agent.run("type hello and send it")
        assertEquals(1, steps.size)
        assertFalse(steps.single().executed)
        assertEquals(listOf(AgentAction.Type(5, "hello")), fixture.dispatched)
        assertFalse(fixture.agent.run("open Taylor's chat").single().executed)
        assertFalse(fixture.agent.run("activate the 5:20 alarm").single().executed)
        assertEquals(0, fixture.models)
        assertEquals(0, fixture.queries)
    }

    @Test fun optInAdviceIsTerminalAndBoundToTheSameScreen() = runBlocking {
        val visible = listOf(control(1, "Timer", "com.google.android.deskclock"))
        val optOut = Fixture(visible, ready = true, hints = false)
        val query = "find the stopwatch"
        assertFalse(optOut.agent.run(query).single().executed)
        assertEquals(0, optOut.queries)
        for (ready in listOf(true, false)) {
            val fixture = Fixture(visible, ready, true)
            val answer = fixture.agent.run("$query and tap Timer").single()
            assertEquals("answer", answer.tool)
            assertEquals(Paths.VLM, answer.path)
            assertTrue(answer.detail.contains("Timer"))
            assertTrue(fixture.dispatched.isEmpty())
            assertEquals(1, fixture.queries)
        }
        val changed = Fixture(visible, ready = true, hints = true, changed = true)
        assertFalse(changed.agent.run(query).single().executed)
        assertEquals(0, changed.queries)
    }

    private class Fixture(
        private val nodes: List<UiNode>,
        override val ready: Boolean,
        hints: Boolean,
        private val changed: Boolean = false,
        private val manualPackage: String? = null,
    ) : DevicePort, ActionModel, RunSignals, VisionFallback {
        val agent = SkyfallAgent(this, this, this, this, settle = false)
        val dispatched = mutableListOf<AgentAction>()
        var queries = 0
        var models = 0
        override val configured = true
        override val navigationAdvice = hints
        override fun captureScreen() = manualPackage?.let {
            ScreenSnap(emptyList(), ScreenHeader(packageName = it, manual = true))
        } ?: ScreenSnap(captureTree())
        override fun captureTree() = if (changed && models > 0) nodes.map { it.copy(windowId = 66) } else nodes
        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            dispatched += action
            return ExecResult(false, "not accepted")
        }
        override suspend fun score(prompt: String, continuations: List<String>): DoubleArray {
            models++
            return DoubleArray(continuations.size) { 0.0 }
        }
        override suspend fun ask(question: String, uiTree: String): VisionAnswer {
            queries++
            return VisionAnswer("Timer", 10)
        }
        override fun stopped() = false
        val approvals = mutableListOf<AgentAction>()
        override suspend fun confirm(action: AgentAction): Boolean {
            approvals += action
            return true
        }
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
    }
}
