package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AgentModelBackend
import dev.skyfall.core.AnswerText
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.JsonSelfTest
import dev.skyfall.core.ModelResponse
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
        assertFalse(RoutingConfig.DEFAULT_USE_GPU)
        assertFalse(RoutingConfig.THINKING_ENABLED)
        assertEquals(0, RoutingConfig.THINKING_TOKEN_BUDGET)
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
        val model = FakeModel {
            ModelResponse(
                text = "",
                calls = listOf(dev.skyfall.core.ParsedToolCall("openApp", mapOf("name" to "Settings"))),
                jsonValid = true,
                ttftMs = 12,
                totalMs = 40,
            )
        }
        val missed = SkyfallAgent(port, model, NoVision, ImmediateSignals, settle = false)
            .run("open Not A Real App")
        assertEquals(1, model.calls)
        assertEquals(Paths.GEMMA, missed.single().path)
        assertTrue(missed.single().executed)

        val settings = SkyfallAgent(port, BoomModel(), NoVision, ImmediateSignals, settle = false)
            .run("open Bluetooth settings")
        assertEquals(Paths.FAST, settings.single().path)
        assertEquals(SettingsIntents.BLUETOOTH, settings.single().args["action"])
        assertTrue(settings.single().executed)
    }

    @Test
    fun screenQuestionIgnoresAnEchoedQuestionAndKeepsTheAnswer() = runBlocking {
        val echo = FakeModel {
            ModelResponse("What is on this screen?", emptyList(), false, 20, 100)
        }
        val echoed = SkyfallAgent(ScriptedPort(listOf(listOf(node(1, "Clock")))), echo, NoVision, ImmediateSignals, settle = false)
            .run("What is on this screen?")
        assertFalse(echoed.single().pass)
        assertTrue(echoed.single().detail.contains("no tool call"))
        assertTrue(echoed.single().detail.contains("What is on this screen?"))
        assertTrue(echoed.single().detail.length <= "no tool call: ".length + RawLog.LIMIT + 1)

        val mixed = FakeModel {
            ModelResponse("What is on this screen?\nA clock with an Alarm tab", emptyList(), false, 20, 100)
        }
        val answered = SkyfallAgent(ScriptedPort(listOf(listOf(node(1, "Clock")))), mixed, NoVision, ImmediateSignals, settle = false)
            .run("What is on this screen?")
        assertEquals("A clock with an Alarm tab", answered.single().args["text"])
        assertTrue(StandardEval.judge("screen-qa", answered))
        assertFalse(AnswerText.isEcho(answered.single().args.getValue("text"), "What is on this screen?"))
    }

    @Test
    fun screenQuestionUsesGemmaWhenTheTreeHasText() = runBlocking {
        val port = ScriptedPort(listOf(listOf(node(1, "Settings"), node(2, "Search"))))
        val model = FakeModel {
            ModelResponse(
                text = "A settings list",
                calls = emptyList(),
                jsonValid = false,
                ttftMs = 30,
                totalMs = 80,
            )
        }
        val steps = SkyfallAgent(port, model, NoVision, ImmediateSignals, settle = false)
            .run("What is on this screen?")
        assertEquals(1, model.calls)
        assertEquals(Paths.GEMMA, steps.single().path)
        assertEquals("answer", steps.single().tool)
        assertTrue(StandardEval.judge("screen-qa", steps))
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
    fun cancelledTypeDoesNotExecute() = runBlocking {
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
            override suspend fun confirm(action: AgentAction) = false
            override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
        }
        val steps = SkyfallAgent(port, BoomModel(), NoVision, signals, settle = false)
            .run("type hello in Search")
        assertEquals(0, executed)
        assertFalse(steps.single().executed)
        assertEquals("cancelled", steps.single().detail)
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
    fun jsonSelfTestGradesSchemaAndLatencyFields() {
        val probe = JsonSelfTest.probes.first { it.id == "tap" }
        val good = JsonSelfTest.grade(
            probe,
            ModelResponse("""{"name":"tap","arguments":{"nodeId":3}}""", listOf(dev.skyfall.core.ParsedToolCall("tap", mapOf("nodeId" to "3"))), true, 12L, 40L),
            "CPU",
        )
        assertTrue(good.pass)
        assertTrue(good.jsonValid)
        val bad = JsonSelfTest.grade(
            probe,
            ModelResponse("{bad", emptyList(), false, 5L, 9L, null),
            "GPU",
        )
        assertFalse(bad.jsonValid)
        assertFalse(bad.pass)
        assertEquals("GPU", bad.backend)
    }

    private class BoomModel : AgentModelBackend {
        var calls = 0
        override val ready = true
        override suspend fun complete(system: String, user: String): ModelResponse {
            calls++
            error("model should not run")
        }
    }

    private class FakeModel(private val reply: () -> ModelResponse) : AgentModelBackend {
        var calls = 0
        override val ready = true
        override suspend fun complete(system: String, user: String): ModelResponse {
            calls++
            return reply()
        }
    }

    private class ScriptedPort(private val trees: List<List<UiNode>>) : DevicePort {
        private var index = 0
        override fun captureTree(): List<UiNode> = trees[index++]
        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult = when (action) {
            is AgentAction.Tap -> ExecResult(true, nodes.first { it.id == action.nodeId }.label)
            is AgentAction.OpenApp -> ExecResult(true, action.name)
            is AgentAction.OpenSettings -> ExecResult(true, action.intentAction)
            is AgentAction.Scroll -> ExecResult(true, action.direction)
            is AgentAction.Back -> ExecResult(true, "back")
            is AgentAction.Type -> ExecResult(true, action.text)
            is AgentAction.Answer -> ExecResult(true, action.text)
            is AgentAction.Done -> ExecResult(true, "done")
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
