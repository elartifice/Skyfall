package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MapsAgentTest {
    private val command = "Find the Eiffel Tower in Paris on Maps"
    private val search = AgentAction.SearchMaps("the Eiffel Tower in Paris")

    @Test fun confirmsBeforeDispatchingOneLiteralSearchFromHome() = runBlocking {
        val phone = Phone()
        val step = phone.agent.run(command).single()
        assertTrue(step.executed)
        assertEquals(Paths.FAST, step.path)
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

    /** Both model paths are available so accidental fallback is visible in the event sequence. */
    private class Phone(
        private val allow: Boolean = true,
        private val manual: Boolean = false,
        private val switchApp: Boolean = false,
        private var pkg: String = if (manual) "com.google.android.permissioncontroller" else "com.google.android.apps.nexuslauncher",
    ) : DevicePort, RunSignals, ActionModel, VisionFallback {
        val agent = SkyfallAgent(this, this, this, this, settle = false)
        val events = mutableListOf<Pair<String, AgentAction?>>()

        override fun captureScreen() = ScreenSnap(captureTree(), ScreenHeader(packageName = pkg, manual = manual))
        override fun captureTree() = (if (manual) listOf("Allow") else listOf("Maps", "Start")).mapIndexed { i, label ->
            UiNode(i + 1, "Button", label, "", true, false, false, packageName = pkg, role = "button")
        }

        override fun stopped() = false
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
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
