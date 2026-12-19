package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MapsAgentTest {
    private val command = "Find the Eiffel Tower in Paris on Maps"
    private val search = AgentAction.SearchMaps("the Eiffel Tower in Paris")
    private val dentist = "Put Dentist on my calendar tomorrow from 9 to 9:30 AM. Let me review it first."

    @Test fun confirmsBeforeDispatchingOneLiteralSearchFromHome() = runBlocking {
        val phone = Phone()
        val step = phone.agent.run(command).single()
        assertTrue(step.executed)
        assertEquals(Paths.FAST, step.path)
        assertEquals(listOf("confirm" to search, "execute" to search), phone.events)
    }

    @Test fun mapsSearchInsideWhatsAppIsNotAContactLookup() = runBlocking {
        val phone = Phone(pkg = "com.whatsapp")
        assertTrue(phone.agent.run(command).single().executed)
        assertEquals(listOf("confirm" to search, "execute" to search), phone.events)
    }

    @Test fun cancellingTheSearchNeverDispatches() = runBlocking {
        val phone = Phone(allow = false)
        val step = phone.agent.run(command).single()
        assertFalse(step.executed)
        assertEquals("cancelled", step.detail)
        assertEquals(listOf("confirm" to search), phone.events)
    }

    @Test fun refusesTheEntireChainEvenWithAVisibleStartButton() = runBlocking {
        val phone = Phone()
        val step = phone.agent.run("Find Paris on Maps and tap Start").single()
        assertFalse(step.executed)
        assertTrue(phone.events.isEmpty())
    }

    @Test fun refusesNestedSearchBeforeOpeningAnotherApp() = runBlocking {
        val phone = Phone()
        assertFalse(phone.agent.run("Open Clock then find Paris on Maps and tap Start").single().executed)
        assertTrue(phone.events.isEmpty())
    }

    @Test fun unknownOrChangedForegroundStopsDispatch() = runBlocking {
        val unknown = Phone(pkg = "")
        assertFalse(unknown.agent.run(command).single().executed)
        assertTrue(unknown.events.isEmpty())
        val changed = Phone(switchApp = true)
        assertFalse(changed.agent.run(command).single().executed)
        assertEquals(listOf("confirm" to search), changed.events)
    }

    @Test fun permissionPromptBlocksTheSearchBeforeConfirmation() = runBlocking {
        val phone = Phone(manual = true)
        val step = phone.agent.run(command).single()
        assertFalse(step.executed)
        assertTrue(phone.events.isEmpty())
    }

    @Test fun reviewsOneLocalCalendarDraftAndKeepsItsContentsOutOfDiagnostics() = runBlocking {
        val phone = Phone()
        val step = phone.agent.run(dentist).single()
        assertTrue(step.executed)
        assertTrue(step.forReview)
        assertEquals(StepCopy.Answer(step.detail), StepPhrase.of(step))
        assertEquals(Paths.FAST, step.path)
        val preview = phone.previews.single()
        assertEquals(5, preview.first)
        assertTrue(preview.second.contains("Dentist"))
        val proposal = phone.events.first().second as AgentAction.ComposeEvent
        assertEquals(listOf("confirm" to proposal, "execute" to proposal), phone.events)
        assertEquals("Dentist", proposal.event.title)
        assertEquals(30 * 60_000L, proposal.event.endMillis - proposal.event.startMillis)

        val run = CommandRun("test", dentist, listOf(step), null, 0)
        val json = LogExport.toJson(listOf(run), emptyList(), "CPU")
        val diagnostics = listOf(step.prompt, step.raw, step.action, step.parsed, step.args.toString(), json)
        for (value in listOf("Dentist", "9:30", proposal.event.startMillis.toString(), proposal.event.endMillis.toString())) {
            assertTrue("A draft field leaked into diagnostics", diagnostics.none { it.contains(value) })
        }
    }

    @Test fun cancellingCalendarReviewNeverDispatchesOrRetries() = runBlocking {
        val phone = Phone(allow = false)
        val step = phone.agent.run(dentist).single()
        assertFalse(step.executed)
        assertEquals("cancelled", step.detail)
        assertEquals("confirm", phone.events.single().first)
        assertTrue(phone.events.single().second is AgentAction.ComposeEvent)
    }

    @Test fun calendarRequiresTheSameKnownForegroundBeforeAndAfterReview() = runBlocking {
        for (phone in listOf(Phone(pkg = ""), Phone(manual = true))) {
            assertFalse(phone.agent.run(dentist).single().executed)
            assertTrue(phone.events.isEmpty())
            assertTrue(phone.previews.isEmpty())
        }
        val changed = Phone(switchApp = true)
        assertFalse(changed.agent.run(dentist).single().executed)
        assertEquals("confirm", changed.events.single().first)
        assertTrue(changed.events.single().second is AgentAction.ComposeEvent)
    }

    @Test fun declinesEntireCalendarRequestBeforeAnyOtherAction() = runBlocking {
        for (request in listOf(
            "Put Dentist on my calendar tomorrow at 9",
            "Put Dentist on my calendar tomorrow from 9 to 9:30 AM and invite Alex",
            "Don't put Dentist on my calendar tomorrow from 9 to 9:30 AM",
            "Put Dentist on my calendar tomorrow from 9 to 9:30 AM then tap Start",
            "Open Clock then put Dentist on my calendar tomorrow from 9 to 9:30 AM",
            "Create a calendar event and then tap Save",
        )) {
            val phone = Phone()
            val step = phone.agent.run(request).single()
            assertFalse(request, step.executed)
            assertTrue(request, phone.events.isEmpty())
            assertTrue(request, phone.previews.isEmpty())
        }
    }

    @Test fun wifiQuestionUsesLocalDeviceStatusEvenWhenBothModelsAreReady() = runBlocking {
        val phone = Phone()
        val step = phone.agent.run("Which Wi-Fi network am I connected to?").single()
        assertTrue(step.executed)
        assertEquals(Paths.FAST, step.path)
        assertEquals("answer", step.tool)
        assertEquals(phone.wifiAnswer(phone.captureTree()), step.args["text"])
        assertTrue(phone.events.isEmpty())
        assertTrue(phone.previews.isEmpty())
    }

    /** Both model paths are available so accidental fallback is visible in the event sequence. */
    private class Phone(
        private val allow: Boolean = true,
        private val manual: Boolean = false,
        private val switchApp: Boolean = false,
        private var pkg: String = if (manual) "com.google.android.permissioncontroller" else "com.google.android.apps.nexuslauncher",
    ) : DevicePort, RunSignals, ActionModel, VisionFallback {
        val agent = SkyfallAgent(this, this, this, this, settle = false)
        val events = mutableListOf<Pair<String, AgentAction?>>()
        val previews = mutableListOf<Pair<Int, String>>()

        override fun captureScreen() = ScreenSnap(captureTree(), ScreenHeader(packageName = pkg, manual = manual))
        override fun captureTree() = (if (manual) listOf("Allow") else listOf("Maps", "Start")).mapIndexed { i, label ->
            UiNode(i + 1, "Button", label, "", true, false, false, packageName = pkg, role = "button")
        }

        override fun stopped() = false
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) {
            if (countdownSec != null) previews += countdownSec to subtitle
        }
        override suspend fun confirm(action: AgentAction): Boolean {
            events += "confirm" to action
            if (switchApp) pkg = "com.android.settings"
            return allow
        }
        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            events += "execute" to action
            return ExecResult(true, "ok")
        }

        override val ready = true
        override val configured = true
        override val navigationAdvice = true
        override suspend fun score(prompt: String, continuations: List<String>): DoubleArray {
            events += "model" to null
            return DoubleArray(continuations.size)
        }
        override suspend fun ask(question: String, uiTree: String): VisionAnswer {
            events += "cloud" to null
            return VisionAnswer("Maps", 0)
        }
    }
}
