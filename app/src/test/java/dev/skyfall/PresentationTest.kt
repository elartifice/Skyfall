package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.Paths
import dev.skyfall.core.PillChrome
import dev.skyfall.core.SettingsIntents
import dev.skyfall.core.StepCopy
import dev.skyfall.core.StepLog
import dev.skyfall.core.StepPhrase
import dev.skyfall.core.TranscriptHold
import dev.skyfall.core.VoiceLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresentationTest {
    @Test
    fun phrasesUseHumanLabels() {
        assertEquals(StepCopy.Opened("Clock"), StepPhrase.of(step("openApp", mapOf("name" to "Clock"), "Clock")))
        assertEquals(StepCopy.Tapped("Alarm"), StepPhrase.of(step("tap", mapOf("nodeId" to "4"), "ALARM")))
        assertEquals(StepCopy.Scrolled(up = false), StepPhrase.of(step("scroll", mapOf("direction" to "down"), "down")))
        assertEquals(StepCopy.Scrolled(up = true), StepPhrase.of(step("scroll", mapOf("direction" to "up"), "up")))
        assertEquals(StepCopy.Typed("hello"), StepPhrase.of(step("type", mapOf("text" to "hello"), "field")))
        assertEquals(StepCopy.Back, StepPhrase.of(step("back", emptyMap(), "back")))
        assertEquals(
            StepCopy.OpenedSettings("Bluetooth"),
            StepPhrase.of(step("openSettings", mapOf("action" to SettingsIntents.BLUETOOTH), SettingsIntents.BLUETOOTH)),
        )
        assertEquals(StepCopy.Answer("Clock is open."), StepPhrase.of(step("answer", mapOf("text" to "Clock is open."), "Clock is open.")))
        assertEquals(StepCopy.Cancelled, StepPhrase.of(step("tap", emptyMap(), "cancelled", executed = false)))
        assertEquals(StepCopy.Failed, StepPhrase.of(step("openApp", mapOf("name" to "Nope"), "no app named Nope", executed = false)))
    }

    @Test
    fun durationRoundsToATenth() {
        assertEquals("0s", StepPhrase.duration(0))
        assertEquals("0.2s", StepPhrase.duration(200))
        assertEquals("1.5s", StepPhrase.duration(1500))
        assertEquals("10s", StepPhrase.duration(10_000))
    }

    @Test
    fun transcriptStaysExactAndCollapsesAfterTwoSeconds() {
        val raw = "  Open Clock? "
        assertEquals(raw, TranscriptHold.display(raw, listening = true, finalAtMs = null, nowMs = 0))
        assertEquals("", TranscriptHold.display(raw, listening = false, finalAtMs = null, nowMs = 0))
        assertEquals(raw, TranscriptHold.display(raw, listening = false, finalAtMs = 1_000, nowMs = 2_999))
        assertEquals("", TranscriptHold.display(raw, listening = true, finalAtMs = 1_000, nowMs = 3_000))
        assertEquals("", TranscriptHold.display("", listening = true, finalAtMs = null, nowMs = 0))
    }

    @Test
    fun voiceLevelClampsRms() {
        assertEquals(0f, VoiceLevel.fromRms(Float.NaN))
        assertEquals(0f, VoiceLevel.fromRms(-2f))
        assertEquals(1f, VoiceLevel.fromRms(10f))
        assertTrue(VoiceLevel.fromRms(4f) in 0.4f..0.7f)
    }

    @Test
    fun pillHidesTheIdleBackendAndTheListenHint() {
        assertEquals("ready", PillChrome.chipKey("Idle"))
        assertEquals("working", PillChrome.chipKey(SkyfallAgent.WORKING))
        assertEquals("confirm", PillChrome.chipKey(SkyfallAgent.CONFIRM))
        assertEquals("checking", PillChrome.chipKey("Model benchmark"))
        assertFalse(PillChrome.showSubtitle("Idle", "CPU", "hint"))
        assertFalse(PillChrome.showSubtitle("Listening", "hint", "hint"))
        assertTrue(PillChrome.showSubtitle(SkyfallAgent.WORKING, "Open Clock", "hint"))
        assertEquals(Paths.FAST, "fast-path")
    }

    @Test
    fun theIdlePillIsOnlyADot() {
        assertTrue(PillChrome.compact("Idle", ""))
        assertFalse("words that were just heard are still shown", PillChrome.compact("Idle", "open clock"))
        assertFalse(PillChrome.compact("Listening", ""))
        assertFalse(PillChrome.compact(SkyfallAgent.CONFIRM, ""))
    }

    private fun step(
        tool: String,
        args: Map<String, String>,
        detail: String,
        executed: Boolean = true,
    ) = StepLog(
        command = "command",
        step = 1,
        path = Paths.FAST,
        action = tool,
        tool = tool,
        args = args,
        ttftMs = 0,
        totalMs = 200,
        executed = executed,
        pass = executed,
        detail = detail,
    )
}
