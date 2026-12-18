package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.ActionSelector
import dev.skyfall.core.AgentAction
import dev.skyfall.core.CommandRun
import dev.skyfall.core.Decision
import dev.skyfall.core.DevicePort
import dev.skyfall.core.LogExport
import dev.skyfall.core.NoVision
import dev.skyfall.core.Observation
import dev.skyfall.core.RunSignals
import dev.skyfall.core.SelectionPrompt
import dev.skyfall.core.SelectionRun
import dev.skyfall.core.SelectorBenchmark
import dev.skyfall.core.UiNode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectorTest {
    private val controls = listOf(
        UiNode(7, "Button", "Search", "", true, false, false),
        UiNode(8, "TextView", "Delete", "", false, false, false),
        UiNode(11, "Button", "Send", "", true, false, false),
        UiNode(12, "EditText", "Message", "", true, true, false),
    )

    @Test fun constrainedChoicePreservesIdsAndOnlyUsesUserText() {
        val observation = Observation("type hello", controls, keyboardUp = true, dictation = "hello")
        val prompt = SelectionPrompt(observation)
        val tap = """{"op":"tap","id":7}"""
        val type = """{"op":"type","id":12}"""
        assertTrue(prompt.user.contains("[7] Button"))
        assertTrue(prompt.user.contains("keyboard true"))
        assertEquals(AgentAction.Tap(7), prompt.parse(tap).action)
        assertEquals(AgentAction.Type(12, "hello"), prompt.parse(type).action)
        assertNull(SelectionPrompt(observation.copy(dictation = null)).parse(type).action)
        for (invalid in listOf(
            """{"op":"tap","id":1}""", """{"op":"tap","id":8}""", """{"op":"tap","id":11}""",
            """{"op":"type","id":12,"text":"not mine"}""", """{"op":"open_app","app":"Maps"}""",
            tap + type, "tap", "",
        )) {
            assertFalse(Regex(prompt.pattern).matches(invalid))
            assertNull(prompt.parse(invalid).action)
        }
        assertEquals("abstained", prompt.parse("""{"op":"handoff"}""").detail)
    }

    @Test fun dryRunAsksTheModelEveryTimeAndRequiresSevenCorrectWithinBudget() = runBlocking {
        var calls = 0
        val selector = object : ActionSelector {
            override val ready = true
            override val id = "fake-selector"
            override suspend fun select(input: Observation): Decision {
                val case = SelectorBenchmark.cases[calls++]
                assertEquals(case.input, input)
                val prompt = SelectionPrompt(input)
                val answers = prompt.user.substringAfter("Allowed actions:\n").lines()
                assertTrue(answers.all { Regex(prompt.pattern).matches(it) })
                val expected = answers.map { prompt.parse(it) }.single { it.action == case.expected }
                return if (calls <= 7) expected.copy(ttftMs = 5, prefillMs = 4, decodeMs = 12) else Decision(null)
            }
        }
        val run = SelectorBenchmark.run(selector, "CPU")
        assertEquals(10, calls)
        assertEquals(7, run.correctInBudget)
        assertTrue(run.meetsTarget)
        val slower = run.trials.toMutableList()
        slower[0] = slower[0].copy(totalMs = 3001)
        assertFalse(run.copy(trials = slower).meetsTarget)
        slower[0] = slower[0].copy(totalMs = 3000)
        assertTrue(run.copy(trials = slower).meetsTarget)
        assertFalse(SelectionRun(selector.id, "CPU", slower.take(7)).meetsTarget)
        assertFalse(SelectorBenchmark.run(selector, "CPU") { true }.meetsTarget)
        val export = LogExport.toJson(
            listOf(CommandRun("adhoc", "private draft", emptyList(), null, 0)),
            emptyList(), "CPU", listOf(run),
        )
        assertFalse(export.contains("private draft"))
        assertTrue(export.contains("fake-selector"))
        assertTrue(export.contains("prefillMs"))
        assertTrue(export.contains("decodeMs"))
    }

    @Test fun evenAMisbehavingAdapterCannotWriteOrReuseAStaleId() = runBlocking {
        var screen = controls
        val device = object : DevicePort {
            override fun captureTree() = screen
            override suspend fun execute(action: AgentAction, nodes: List<UiNode>) = error("unexpected execution")
        }
        val signals = object : RunSignals {
            override fun stopped() = false
            override suspend fun confirm(action: AgentAction, preview: String) = error("unexpected write")
            override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
        }
        var attempt = 0
        val selector = object : ActionSelector {
            override val id = "untrusted"
            override val ready = true
            override suspend fun select(input: Observation): Decision = when (++attempt) {
                1 -> Decision(AgentAction.Type(12, "surprise"))
                2 -> Decision(AgentAction.Tap(11))
                3 -> Decision(AgentAction.Tap(99))
                else -> {
                    screen = listOf(controls.first().copy(text = "Send"))
                    Decision(AgentAction.Tap(7))
                }
            }
        }
        val agent = SkyfallAgent(device, selector, NoVision, signals)
        repeat(4) { assertFalse(agent.run("find something").single().executed) }
        assertEquals(4, attempt)
    }
}
