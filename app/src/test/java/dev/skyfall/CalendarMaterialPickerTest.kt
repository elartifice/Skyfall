package dev.skyfall

import dev.skyfall.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime

/** Captured control relationships in Google Calendar's 24-hour Material dialog on a Pixel 8 Pro. */
class CalendarMaterialPickerTest {
    @Test fun clockOpensKeyboardThenStagesOnlyTheRequestedMinute() = runBlocking {
        val phone = Phone()
        val facts = ScreenFacts.from(phone.captureScreen())
        assertEquals(true, facts.timePicker)
        assertEquals(true, facts.pickerRecognized)
        val step = phone.run("Change the time to 10:45")
        assertTrue(step.executed && step.forReview)
        assertEquals(listOf("keyboard", "minute", "type 45"), phone.actions)
        assertEquals(LocalTime.of(10, 45), phone.time)
    }

    @Test fun onlyAcceptsCompleteUnqualifiedTimesOnTheVerified24HourDialog() = runBlocking {
        val phone = Phone(Mode.MINUTE)
        for (invalid in listOf("3:30", "10 45", "10:5", "10", "10:65", "24:00")) {
            assertFalse(invalid, phone.run(invalid).executed)
        }
        assertTrue(phone.actions.isEmpty())
        assertTrue(phone.run("10:45").executed)
        assertEquals(listOf("type 45"), phone.actions)
    }

    @Test fun rebindChecksTheSameComponentEvenWhenBothDigitsMatch() {
        val phone = Phone(Mode.HOUR).apply { time = LocalTime.of(10, 10) }
        val before = phone.captureTree()
        val input = before.single { it.editable }
        val change = AgentAction.Type(input.id, "12")
        val minute = AgentAction.Tap(before.single { it.role == "switch" && !it.checked }.id)
        val renumbered = before.map { it.copy(id = it.id + 4) }
        assertEquals(change.copy(nodeId = input.id + 4), NodeRebind.align(change, before, renumbered))
        assertEquals(minute, NodeRebind.align(minute, before, before))
        assertNull(NodeRebind.align(change, before, before.filterNot { it.text == "Hour" }))
        assertNull(NodeRebind.align(change, before, before.map { it.copy(windowId = 99) }))
        phone.mode = Mode.MINUTE
        assertNull(NodeRebind.align(change, before, phone.captureTree()))
        assertNull(NodeRebind.align(minute, before, phone.captureTree()))
        phone.mode = Mode.HOUR
        phone.time = LocalTime.of(10, 20)
        assertNull(NodeRebind.align(change, before, phone.captureTree()))
    }

    @Test fun startsOnEitherChipWithoutDependingOnItsIndex() = runBlocking {
        val phone = Phone(Mode.MINUTE)
        assertTrue(phone.run("Change the time to 3:15 PM").executed)
        assertEquals(listOf("hour", "type 15", "minute", "type 15"), phone.actions)
        assertEquals(LocalTime.of(15, 15), phone.time)
        val hours = Phone(Mode.HOUR)
        assertTrue(hours.run("09:30").executed)
        assertEquals(listOf("type 09"), hours.actions)
        val minutes = Phone(Mode.MINUTE)
        assertTrue(minutes.run("10:05 AM").executed)
        assertEquals(listOf("type 05"), minutes.actions)
    }

    @Test fun requiresTheActiveEditTextAndUnambiguousLabels() {
        val keyboard = Phone(Mode.HOUR).captureTree()
        val field = keyboard.single { it.editable }
        val hour = keyboard.single { it.text == "Hour" }
        val chip = keyboard.single { it.checked }
        val clock = Phone().captureTree()
        for (invalid in listOf(
            keyboard - field,
            keyboard + field.copy(id = 100),
            keyboard - field + field.copy(focused = false),
            keyboard - field + field.copy(bounds = Bounds(531, 623, 747, 803)),
            keyboard - field + field.copy(inputValue = ""),
            keyboard - hour,
            keyboard - hour + hour.copy(text = "Minute"),
            keyboard - chip + chip.copy(checked = false),
            keyboard + hour.copy(id = 100, text = "PM", resourceId = "material_clock_period_pm_button"),
            keyboard.filterNot { it.resourceId == "material_timepicker_cancel_button" },
            keyboard.filterNot { it.resourceId == "header_title" },
            clock.filterNot { it.text == "23" },
        )) assertNull(CalendarControls.picker(invalid))
    }

    @Test fun neverAppliesSavesOrInfersStartOrEndFromAnUnlabeledDialog() = runBlocking {
        val phone = Phone(Mode.HOUR)
        for (words in listOf("Set the end time to 5 PM", "Type 45", "Tap OK", "Save", "Press confirm")) {
            assertFalse(words, phone.run(words).executed)
        }
        assertTrue(phone.actions.isEmpty())
    }

    @Test fun verifiesTheChipSwitchAndEachReadbackBeforeAnySubsequentWrite() = runBlocking {
        val cancelled = Phone().apply { stop = true }
        assertEquals(Failure.CANCELLED, cancelled.run("3 PM").failure)
        assertTrue(cancelled.actions.isEmpty())
        val changed = Phone(Mode.HOUR).apply { beforeRun = { mode = Mode.MINUTE } }
        assertEquals(Failure.SCREEN_CHANGED, changed.run("3 PM").failure)
        assertTrue(changed.actions.isEmpty())
        val replaced = Phone(Mode.HOUR).apply { afterClick = { window++ } }
        assertEquals(Failure.SCREEN_CHANGED, replaced.run("10:45 AM").failure)
        assertEquals(listOf("minute"), replaced.actions)
        val interrupted = Phone(Mode.HOUR).apply { afterClick = { stop = true } }
        assertEquals(Failure.CANCELLED, interrupted.run("10:45").failure)
        assertEquals(listOf("minute"), interrupted.actions)
        val wrong = Phone(Mode.HOUR).apply { afterType = { time = LocalTime.of(11, 30) } }
        assertEquals(Failure.SCREEN_CHANGED, wrong.run("3:15 PM").failure)
        assertEquals(listOf("type 15"), wrong.actions)
    }

    private enum class Mode { CLOCK, HOUR, MINUTE }

    private class Phone(var mode: Mode = Mode.CLOCK) : DevicePort, RunSignals {
        val actions = mutableListOf<String>()
        var time: LocalTime = LocalTime.of(10, 30)
        var window = 15
        var stop = false
        var beforeRun: () -> Unit = {}
        var afterClick: () -> Unit = {}
        var afterType: () -> Unit = {}
        private val app = "com.google.android.calendar"

        suspend fun run(words: String): StepLog {
            val snap = captureScreen()
            assertTrue(words, CalendarCommands.requested(words, snap))
            beforeRun()
            return CalendarCommands.run(words, snap, this, this).single()
        }

        override fun captureScreen() = ScreenSnap(captureTree(), ScreenHeader(packageName = app, keyboard = mode != Mode.CLOCK))

        override fun captureTree(): List<UiNode> {
            val children = mutableListOf<RawNode>()
            fun node(
                id: String, text: String, bounds: Bounds = Bounds(), click: Boolean = false,
                edit: Boolean = false, chip: Boolean = false, checked: Boolean = false, description: String = "",
            ) = RawNode(
                sourceKey = children.size + 1, resourceId = id,
                className = when { edit -> "EditText"; chip -> "View"; else -> "TextView" },
                text = text, contentDescription = description, clickable = click || chip || edit, editable = edit,
                scrollable = false, packageName = app, windowId = window, bounds = bounds,
                checked = checked, checkable = chip, focused = edit,
            )
            children += node("header_title", "Select time")
            val clock = mode == Mode.CLOCK
            val top = if (clock) 708 else 623
            fun part(label: String, left: Int, number: Int, active: Boolean) {
                val pos = Bounds(left, top, left + 216, top + 180)
                val digits = number.toString().padStart(2, '0')
                if (clock) {
                    children += node("material_${label.lowercase()}_tv", digits, pos, chip = true, checked = label == "Hour")
                } else {
                    if (active) children += node("", digits, pos, edit = true)
                    children += node("material_label", label, Bounds(left, 803, left + 216, 854))
                    children += node("", if (active) "" else digits, pos, chip = true, checked = active,
                        description = "Activate $label")
                }
            }
            part("Hour", 261, time.hour, mode == Mode.HOUR)
            children += node("", ":", Bounds(477, top, 531, top + 180))
            part("Minute", 531, time.minute, mode == Mode.MINUTE)
            if (clock) for (hour in 0..23) children += node("", hour.toString(), click = true)
            children += node("material_timepicker_mode_button", "", click = true, description =
                if (clock) "Switch to text input mode for the time input." else "Switch to clock mode for the time input.")
            children += node("material_timepicker_cancel_button", "Cancel", click = true)
            children += node("material_timepicker_ok_button", "OK", click = true)
            return UiTreeCompactor.compact(node("content", "").copy(children = children))
        }

        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            assertEquals(captureTree(), nodes)
            when (action) {
                is AgentAction.Tap -> {
                    val node = nodes.single { it.id == action.nodeId }
                    when {
                        node.resourceId == "material_timepicker_mode_button" -> { mode = Mode.HOUR; actions += "keyboard" }
                        node.role == "switch" && !node.checked -> {
                            mode = if (node.bounds.left == 261) Mode.HOUR else Mode.MINUTE
                            actions += mode.name.lowercase()
                        }
                        else -> error("Unexpected action")
                    }
                    afterClick()
                }
                is AgentAction.Type -> {
                    val field = nodes.single { it.editable }
                    assertTrue(field.focused && action.nodeId == field.id)
                    time = if (mode == Mode.HOUR) time.withHour(action.text.toInt()) else time.withMinute(action.text.toInt())
                    actions += "type ${action.text}"
                    afterType()
                }
                else -> error("Unexpected action")
            }
            return ExecResult(true, "ok")
        }

        override fun stopped() = stop
        override suspend fun confirm(action: AgentAction): Boolean = error("Picker edits must not request approval")
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) {
            assertNull(countdownSec)
            assertNotEquals("Countdown", title)
        }
    }
}
