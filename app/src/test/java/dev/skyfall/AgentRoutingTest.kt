package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.AgentAction
import dev.skyfall.core.ActionModel
import dev.skyfall.core.AnswerText
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.NoVision
import dev.skyfall.core.Paths
import dev.skyfall.core.RawLog
import dev.skyfall.core.RoutingConfig
import dev.skyfall.core.RunSignals
import dev.skyfall.core.SettingsIntents
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.core.Ttft
import dev.skyfall.core.TurnText
import dev.skyfall.core.UiNode
import dev.skyfall.core.VisionAnswer
import dev.skyfall.core.VisionFallback
import dev.skyfall.core.VoiceLoop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRoutingTest {
    @Test
    fun routingDefaultsStayOnCpuWithThinkingOff() {
        assertEquals(4, RoutingConfig.THREADS)
        assertEquals(5, RoutingConfig.MAX_MODEL_STEPS)
        assertEquals(4096, RoutingConfig.CONTEXT_TOKENS)
    }

    @Test
    fun multiStepFastPathNeverCallsTheModel() = runBlocking {
        val port = ScriptedPort(
            listOf(
                emptyList(),
                listOf(node(4, "Network & internet")),
                emptyList(),
                emptyList(),
                emptyList(),
                listOf(node(2, "Alarm")),
                emptyList(),
            ),
        )
        val model = BoomModel()
        val agent = SkyfallAgent(port, model, NoVision, ImmediateSignals, settle = false)

        val network = agent.run("Open Settings and tap Network & internet")
        val scroll = agent.run("Scroll down and then scroll up")
        val alarm = agent.run("Open Clock and tap Alarm")
        val back = agent.run("Go back")

        assertEquals(0, model.calls)
        assertTrue(StandardEval.judge("open-network", network))
        assertTrue(StandardEval.judge("scroll-both", scroll))
        assertTrue(StandardEval.judge("open-alarm", alarm))
        assertTrue(StandardEval.judge("go-back", back))
        assertEquals(Paths.FAST, network.first().path)
        assertTrue(network.all { it.totalMs < StandardEval.FAST_PATH_BUDGET_MS })
    }

    @Test
    fun failedFastPathFallsThroughAndSettingsIntentsDoNot() = runBlocking {
        var opens = 0
        val port = object : DevicePort {
            override fun captureTree() = emptyList<UiNode>()
            override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult = when (action) {
                is AgentAction.OpenApp -> {
                    opens++
                    if (opens == 1) ExecResult(false, "no app named ${action.name}") else ExecResult(true, action.name)
                }
                is AgentAction.OpenSettings -> ExecResult(true, action.intentAction)
                else -> ExecResult(true, action.display())
            }
        }
        val model = PreferOpen()
        val missed = SkyfallAgent(port, model, NoVision, ImmediateSignals, settle = false)
            .run("open Not A Real App")
        assertEquals(1, model.calls)
        assertEquals(Paths.ANDY, missed.single().path)
        assertEquals("Not A Real", missed.single().args["name"])
        assertTrue(missed.single().executed)

        val settings = SkyfallAgent(port, BoomModel(), NoVision, ImmediateSignals, settle = false)
            .run("open Bluetooth settings")
        assertEquals(Paths.FAST, settings.single().path)
        assertEquals(SettingsIntents.BLUETOOTH, settings.single().args["action"])
        assertTrue(settings.single().executed)
    }

    @Test
    fun screenQuestionsAreNotSentToAndy() = runBlocking {
        val model = BoomModel()
        val steps = SkyfallAgent(ScriptedPort(listOf(listOf(node(1, "Clock")))), model, NoVision, ImmediateSignals, settle = false)
            .run("What is on this screen?")
        assertEquals(0, model.calls)
        assertEquals(Paths.FAST, steps.single().path)
        assertTrue(StandardEval.judge("screen-qa", steps))
        assertTrue(steps.single().detail.contains("Clock"))
    }

    @Test
    fun thinScreenUsesVisionWhenAKeyIsConfigured() = runBlocking {
        val vision = object : VisionFallback {
            override val configured = true
            override suspend fun ask(question: String, uiTree: String) =
                VisionAnswer("A photo of a map", 400, null)
        }
        val steps = SkyfallAgent(ScriptedPort(listOf(emptyList())), BoomModel(), vision, ImmediateSignals, settle = false)
            .run("What is on this screen?")
        assertEquals(Paths.VLM, steps.single().path)
        assertTrue(StandardEval.judge("screen-qa", steps))
    }

    @Test
    fun typingIsImmediateAndNeverStartsACountdown() = runBlocking {
        var executed = 0
        val port = object : DevicePort {
            override fun captureTree() = listOf(node(1, "Search", editable = true))
            override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
                executed++
                return ExecResult(true, "typed")
            }
        }
        val signals = object : RunSignals {
            override fun stopped() = false
            override suspend fun confirm(action: AgentAction): Boolean = error("Drafting must be immediate")
            override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
        }
        val steps = SkyfallAgent(port, BoomModel(), NoVision, signals, settle = false)
            .run("type hello in Search")
        assertEquals(1, executed)
        assertTrue(steps.single().executed)
    }

    @Test
    fun slowFastPathFailsTheBudget() {
        val slow = StepLog(
            command = "Go back",
            step = 1,
            path = Paths.FAST,
            action = "back()",
            tool = "back",
            args = emptyMap(),
            ttftMs = 0,
            totalMs = 2_000,
            executed = true,
            pass = false,
            detail = "back",
        )
        assertFalse(StandardEval.judge("go-back", listOf(slow)))
    }

    @Test
    fun ttftIgnoresAZeroBenchmarkAndTurnTextKeepsStreamingChunks() {
        assertEquals(1_250L, Ttft.resolveMs(1.25, 0))
        assertEquals(400L, Ttft.resolveMs(0.0, 400))
        assertEquals(400L, Ttft.resolveMs(null, 400))
        assertEquals(0L, Ttft.resolveMs(0.0, 0))
        assertEquals("hello", TurnText.absorb("hel", "lo"))
        assertEquals("hello", TurnText.absorb("hel", "hello"))
        assertEquals("hello", TurnText.absorb("hello", "hello"))
    }

    @Test
    fun voiceLoopStopsOnStopOrParaAndAfterThirtySecondsQuiet() {
        assertTrue(VoiceLoop.isStop("stop"))
        assertTrue(VoiceLoop.isStop("Please stop listening."))
        assertTrue(VoiceLoop.isStop("Deja de escuchar"))
        assertFalse(VoiceLoop.isStop("Type stop listening"))
        assertTrue(VoiceLoop.isStop("Para."))
        assertFalse(VoiceLoop.isStop("stopwatch"))
        assertTrue(VoiceLoop.isSilence(6))
        assertTrue(VoiceLoop.isSilence(7))
        assertFalse(VoiceLoop.isSilence(9))
        assertFalse(VoiceLoop.silenceExceeded(1_000L, 30_000L))
        assertTrue(VoiceLoop.silenceExceeded(1_000L, 31_000L))
        val ignored = VoiceLoop.onRecognizerError(7, accepting = false, silenceSince = 0L, nowMs = 5_000L)
        assertEquals(dev.skyfall.core.ListenNext.IGNORE, ignored.next)
        val retry = VoiceLoop.onRecognizerError(5, accepting = true, silenceSince = 0L, nowMs = 5_000L)
        assertEquals(dev.skyfall.core.ListenNext.RETRY, retry.next)
        val quiet = VoiceLoop.onRecognizerError(7, accepting = true, silenceSince = 1_000L, nowMs = 31_000L)
        assertEquals(dev.skyfall.core.ListenNext.STOP, quiet.next)
    }

    @Test
    fun lowConfidenceAndHandoffDoNotAct() = runBlocking {
        val nodes = listOf(node(1, "Save"))
        val flat = object : ActionModel {
            override val ready = true
            override suspend fun score(prompt: String, continuations: List<String>) =
                DoubleArray(continuations.size) { 0.0 }
        }
        val unsure = SkyfallAgent(ScriptedPort(listOf(nodes)), flat, NoVision, ImmediateSignals, settle = false)
            .run("do something unusual")
        assertFalse(unsure.single().executed)
        assertTrue(unsure.single().detail.contains("isn't sure"))

        val handoff = object : ActionModel {
            override val ready = true
            override suspend fun score(prompt: String, continuations: List<String>) =
                DoubleArray(continuations.size) { index ->
                    if (continuations[index].contains("handoff")) 0.0 else -40.0
                }
        }
        val handed = SkyfallAgent(ScriptedPort(listOf(nodes)), handoff, NoVision, ImmediateSignals, settle = false)
            .run("do something unusual")
        assertFalse(handed.single().executed)
        assertTrue(handed.single().detail.contains("handed this step back"))
    }

    private class BoomModel : ActionModel {
        var calls = 0
        override val ready = true
        override suspend fun score(prompt: String, continuations: List<String>): DoubleArray {
            calls++
            error("model should not run")
        }
    }

    private class PreferOpen : ActionModel {
        var calls = 0
        override val ready = true
        override suspend fun score(prompt: String, continuations: List<String>): DoubleArray {
            calls++
            return DoubleArray(continuations.size) { index ->
                if (continuations[index].contains("open_app")) 0.0 else -40.0
            }
        }
    }

    private class ScriptedPort(private val trees: List<List<UiNode>>) : DevicePort {
        private var index = 0
        override fun captureTree(): List<UiNode> = trees[index++]
        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult = when (action) {
            is AgentAction.Tap -> ExecResult(true, nodes.first { it.id == action.nodeId }.label)
            is AgentAction.OpenApp -> ExecResult(true, action.name)
            is AgentAction.OpenPage -> ExecResult(true, action.name)
            is AgentAction.SearchMaps -> ExecResult(true, "Google Maps")
            is AgentAction.ComposeEvent -> ExecResult(true, "Calendar")
            is AgentAction.OpenSettings -> ExecResult(true, action.intentAction)
            is AgentAction.Scroll -> ExecResult(true, action.direction)
            is AgentAction.Back -> ExecResult(true, "back")
            is AgentAction.Type -> ExecResult(true, action.text)
            is AgentAction.Answer -> ExecResult(true, action.text)
            is AgentAction.Done -> ExecResult(true, "done")
            is AgentAction.Home -> ExecResult(true, "home")
        }
    }

    private fun node(id: Int, text: String, editable: Boolean = false) = UiNode(
        id = id,
        className = "TextView",
        text = text,
        contentDescription = "",
        clickable = true,
        editable = editable,
        scrollable = false,
    )
}

private object ImmediateSignals : RunSignals {
    override fun stopped() = false
    override suspend fun confirm(action: AgentAction) = true
    override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
}
