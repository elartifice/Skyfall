package dev.skyfall

import com.google.gson.JsonParser
import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.*
import dev.skyfall.runtime.ReportHistory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RunTraceTest {
    private val secret = "PRIVATE_PHRASE"
    private val row = UiNode(1, secret, secret, secret, true, false, false,
        packageName = "com.whatsapp", resourceId = "conversations_row_contact_name", inputValue = secret)
    private val header = ScreenHeader(secret, secret, packageName = "com.whatsapp", inspectedNodes = 138)
    private fun sample(): CommandRun {
        val recorder = RunRecorder(23, 35, true)
        recorder.kind = CommandKind.CHAT_NAME
        recorder.contacts("$secret $secret", 2)
        repeat(24) { recorder.observe(ScreenSnap(listOf(row), header)) }
        val step = StepLog(secret, 1, Paths.FAST, secret, "", mapOf(secret to secret), 0, 40,
            false, false, secret, prompt = secret, parsed = secret, raw = secret, failure = Failure.CONTACT_AMBIGUOUS)
        return CommandRun(secret, secret, listOf(step), false, 7777777, recorder.finish(50))
    }

    @Test fun privateInputAndScreenContentNeverEnterTheFile() {
        val history = ReportHistory.open()
        history.add(sample())
        val raw = history.toString()
        listOf(secret, "7777777", "com.whatsapp", "conversations_row_contact_name", "inputValue",
            "utterance", "prompt").forEach { assertFalse(it, raw.contains(it)) }
        val command = JsonParser.parseString(raw).asJsonObject["commands"].asJsonArray.single().asJsonObject
        val trace = command["trace"].asJsonObject
        assertEquals("CHAT_NAME", trace["kind"].asString)
        assertEquals(2, trace["contactWords"].asInt)
        assertEquals("MULTIPLE", trace["contactMatch"].asString)
        assertEquals(24, trace["captureCount"].asInt)
        val screen = trace["screens"].asJsonArray.single().asJsonObject
        assertEquals(1, screen["kept"].asInt)
        assertEquals(138, screen["inspected"].asInt)
        assertEquals(1, screen["chat"].asJsonObject["titleNodes"].asInt)
        assertFalse(trace["requestStarted"].asBoolean)
        assertEquals("none", command["steps"].asJsonArray.single().asJsonObject["tool"].asString)
    }

    @Test fun sessionSurvivesProcessRestartWithOnlyTheMostRecentHundredResults() {
        val history = ReportHistory.open()
        val run = sample()
        repeat(100) { history.add(run) }
        val restored = ReportHistory.open(history.toString())
        restored.add(run)
        val saved = JsonParser.parseString(restored.toString()).asJsonObject.getAsJsonArray("commands")
        assertEquals(100, saved.size())
        assertEquals(2, saved.first().asJsonObject["run"].asInt)
        assertEquals(101, saved.last().asJsonObject["run"].asInt)
        assertEquals(0, ReportHistory.open().count)
    }

    @Test fun appAliasesAreIndependentOfScreenLabels() {
        for (query in listOf("Open my calendar", "Show my calendar", "abre el calendario", "Open Google Calendar")) {
            assertEquals(AgentAction.OpenApp("Calendar"), FastPath.match(query, emptyList()))
        }
    }

    @Test fun fullScreenAndDisabledScreenAreDistinctFromAnActualModelCall() = runBlocking {
        val caller = object : ActionModel {
            override val ready = true
            var scored = false
            override suspend fun score(prompt: String, continuations: List<String>): DoubleArray {
                scored = true
                return DoubleArray(continuations.size) { Double.NaN }
            }
        }
        val signals = object : RunSignals {
            var decision = AdviceDecision.NOT_REQUESTED
            var count: Int? = null
            override fun stopped() = false
            override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
            override fun localSelection(nodes: Int, candidates: Int) { count = nodes }
            override fun advice(reason: AdviceDecision) { decision = reason }
            override suspend fun confirm(action: AgentAction) = error("No action authorized")
        }
        val phone = object : DevicePort {
            var tree = (1..41).map { row.copy(id = it, packageName = "test", resourceId = "") }
            override fun captureTree() = tree
            override suspend fun execute(action: AgentAction, nodes: List<UiNode>) = error("Unexpected action")
        }
        val agent = SkyfallAgent(phone, caller, NoVision, signals, settle = false)
        suspend fun test() = agent.run("Find another time zone").single()
        assertEquals(Failure.ANDY_TOO_MANY_CONTROLS, test().failure)
        assertEquals(AdviceDecision.NO_KEY, signals.decision)
        assertNull(signals.count)
        assertFalse(caller.scored)
        phone.tree = phone.tree.map { it.copy(enabled = false) }
        assertEquals(Failure.NO_CONTROL, test().failure)
        assertFalse(caller.scored)
        phone.tree = listOf(row.copy(packageName = "test"))
        assertEquals(Failure.ANDY_LOW_CONFIDENCE, test().failure)
        assertTrue(caller.scored)
        assertEquals(1, signals.count)
    }
}
