package dev.skyfall

import dev.skyfall.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime

class CalendarCommandsTest {
    private val app = "com.google.android.calendar"

    @Test fun followsUpOnAnOpenPickerAndVerifiesBothValuesWithoutApplyingThem() = runBlocking {
        for ((words, expected) in listOf(
            "Change the time to 3 PM" to "15:00",
            "Actually, make it 3:30 PM instead" to "15:30",
            "Set it to 3 30 p.m." to "15:30",
            "15:30" to "15:30",
            "Cambia la hora a las 15:30" to "15:30",
            "12 AM" to "00:00",
        )) {
            val phone = Phone()
            val step = phone.run(words)
            assertTrue(words, step.executed && step.forReview)
            assertEquals(words, LocalTime.parse(expected), phone.time)
            assertEquals(1, phone.holds)
            assertTrue(step.detail.contains("OK"))
            assertTrue(phone.actions.none { it in setOf("button1", "button2", "save") })
        }
    }

    @Test fun opensTheCorrectTimeOfANewDraftAndUsesItsCurrentTimeAsEvidence() = runBlocking {
        val start = Phone(editor = true)
        assertTrue(start.run("set the start time to 3:30 PM").executed)
        assertEquals(listOf("start_time", "pm_label", "toggle_mode", "input_hour", "input_minute"), start.actions)
        assertEquals(LocalTime.of(15, 30), start.time)
        val end = Phone(editor = true)
        assertTrue(end.run("change the end time to 5:15 pm").executed)
        assertEquals("end_time", end.actions.first())
        assertEquals(LocalTime.of(17, 15), end.time)

        val mismatched = Phone(editor = true).apply { wrongTimeOnOpen = true }
        assertEquals(Failure.SCREEN_CHANGED, mismatched.run("change the start time to 3 PM").failure)
        assertEquals(listOf("start_time"), mismatched.actions)
    }

    @Test fun openingThePickerByItselfDoesNotEditTheTime() = runBlocking {
        val phone = Phone(editor = true)
        assertTrue(phone.run("open the end time picker").executed)
        assertEquals(listOf("end_time"), phone.actions)
        assertEquals(0, phone.holds)
        assertEquals(LocalTime.of(10, 0), phone.time)
    }

    @Test fun clockMayExposeOnlyTheSelectedHoursAccessibilityLabel() = runBlocking {
        val phone = Phone().apply { analog = true }
        val nodes = phone.captureTree().map {
            if (it.resourceId == "hours") it.copy(text = "", contentDescription = it.text) else it
        }
        assertEquals(phone.time, CalendarControls.picker(nodes)?.time)
    }

    @Test fun reselectsPmBeforeKeyboardAndRejectsAnUnexpectedPeriodReset() = runBlocking {
        fun clock() = Phone().apply { analog = true; time = LocalTime.of(15, 15) }
        val phone = clock()
        assertTrue(phone.run("5:30 PM").executed)
        assertEquals(listOf("pm_label", "toggle_mode", "input_hour", "input_minute"), phone.actions)
        val changed = clock().apply { resetPeriod = true }
        assertFalse(changed.run("5:30 PM").executed)
        assertEquals(listOf("pm_label", "toggle_mode"), changed.actions)
    }

    @Test fun preservesKnown24HourModeThroughChangingBothFields() = runBlocking {
        val phone = Phone().apply {
            twentyFourHour = true
            time = LocalTime.of(15, 15)
        }
        assertTrue(phone.run("change the time to 10:30 AM").executed)
        assertEquals(listOf("input_hour", "input_minute"), phone.actions)
        assertEquals(LocalTime.of(10, 30), phone.time)
    }

    @Test fun waitsForReadbackAcrossKeyboardFocusWithoutRetryingTheWrite() = runBlocking {
        val phone = Phone().apply { delayHour = true }
        assertTrue(phone.run("change the time to 8:30 AM").executed)
        assertEquals(listOf("input_hour", "input_minute"), phone.actions)
        assertEquals(LocalTime.of(8, 30), phone.time)
    }

    @Test fun refusesToGuessWhichTimeIsOpenAndRejectsAnExistingEventEditor() = runBlocking {
        val unlabeled = Phone()
        assertEquals(Failure.CALENDAR_TIME_UNSUPPORTED, unlabeled.run("change the end time to 5:15 PM").failure)
        assertTrue(unlabeled.actions.isEmpty())
        val titled = Phone().apply { pickerTitle = "End time" }
        assertFalse(titled.run("change the start time to 3 PM").executed)
        assertTrue(titled.run("change the end time to 5:15 PM").executed)
        val existing = Phone(editor = true).apply { editorTitle = "Edit event" }
        assertEquals(Failure.CALENDAR_NOT_READY, existing.run("change the start time to 3 PM").failure)
        assertTrue(existing.actions.isEmpty())
    }

    @Test fun rejectsAmbiguityCompoundRequestsAndSubmissionWithoutTouchingThePicker() = runBlocking {
        val phone = Phone()
        for (command in listOf(
            "change the time to 3", "set the start time to 3:30", "change the time to 15:80",
            "make it 4 PM then save", "set the time to 3 PM and invite Pat", "tap Save",
            "change the time to 3 PM or 4 PM", "do not change the time to 3 PM", "press OK", "confirm",
        )) assertFalse(command, phone.run(command).executed)
        assertTrue(phone.actions.isEmpty())
        assertEquals(0, phone.holds)
    }

    @Test fun stopsWhenCancelledWhenTheWindowChangesOrWhenTheReadbackIsWrong() = runBlocking {
        val cancelled = Phone().apply { allow = false }
        assertEquals(Failure.CANCELLED, cancelled.run("change the time to 8 AM").failure)
        assertTrue(cancelled.actions.isEmpty())

        val changed = Phone().apply { duringHold = { window++ } }
        assertEquals(Failure.SCREEN_CHANGED, changed.run("change the time to 8 AM").failure)
        assertTrue(changed.actions.isEmpty())

        val wrong = Phone().apply { wrongReadback = true }
        assertFalse(wrong.run("change the time to 8:30 AM").executed)
        assertEquals(listOf("input_hour"), wrong.actions)
    }

    @Test fun onlyUsesTheCalendarPackageAndOneUnambiguousNumericPair() = runBlocking {
        val phone = Phone()
        val snap = phone.captureScreen()
        val hour = snap.nodes.single { it.resourceId == "input_hour" }
        for (invalid in listOf(
            snap.copy(header = ScreenHeader(packageName = "another.app")),
            snap.copy(header = snap.header.copy(manual = true)),
            snap.copy(header = snap.header.copy(treeLimited = true)),
            snap.copy(header = snap.header.copy(protectedContent = true)),
            snap.copy(nodes = snap.nodes - hour),
            snap.copy(nodes = snap.nodes + hour.copy(id = 100)),
            snap.copy(nodes = snap.nodes - hour + hour.copy(windowId = 19)),
            snap.copy(nodes = snap.nodes - hour + hour.copy(enabled = false)),
            snap.copy(nodes = snap.nodes + hour.copy(resourceId = "title", id = 100)),
            snap.copy(nodes = snap.nodes.filterNot { it.resourceId == "button2" }),
            snap.copy(nodes = snap.nodes.filterNot { it.resourceId == "am_pm_spinner" }),
        )) assertFalse(CalendarCommands.run("change the time to 3 PM", invalid, phone, phone).single().executed)
        assertTrue(phone.actions.isEmpty())
        assertEquals(0, phone.holds)
    }

    @Test fun onlyObservedScheduleControlsCanNavigateToTodayAndSearch() = runBlocking {
        val phone = Phone().apply { schedule = true }
        assertTrue(phone.run("go to today").executed)
        assertTrue(phone.run("open calendar search").executed)
        assertEquals(listOf("action_today", "action_search"), phone.actions)
        assertFalse(CalendarCommands.requested("Open my calendar", phone.captureScreen()))
        assertFalse(CalendarCommands.requested("Schedule Dentist tomorrow from 9 to 10 AM", phone.captureScreen()))
        assertFalse(CalendarCommands.requested("Open the stopwatch", phone.captureScreen()))
    }

    private inner class Phone(var editor: Boolean = false) : DevicePort, RunSignals {
        val actions = mutableListOf<String>()
        var time: LocalTime = LocalTime.of(9, 0)
        var window = 7
        var holds = 0
        var allow = true
        var analog = false
        var resetPeriod = false
        var twentyFourHour = false
        var schedule = false
        var wrongTimeOnOpen = false
        var wrongReadback = false
        var delayHour = false
        var pendingHour: Int? = null
        var editorTitle = "New event"
        var pickerTitle = "Select time"
        var duringHold: () -> Unit = {}

        suspend fun run(words: String): StepLog {
            val snap = captureScreen()
            assertTrue(words, CalendarCommands.requested(words, snap))
            return CalendarCommands.run(words, snap, this, this).single()
        }

        override fun captureScreen(): ScreenSnap {
            val nodes = captureTree()
            val pending = pendingHour ?: return ScreenSnap(nodes, ScreenHeader(packageName = app))
            time = time.withHour(pending)
            pendingHour = null
            return ScreenSnap(nodes.map { it.copy(focused = it.resourceId == "input_hour") },
                ScreenHeader(packageName = app, keyboard = true))
        }
        override fun captureTree(): List<UiNode> = buildList {
            fun addControl(id: String, text: String, click: Boolean = false, edit: Boolean = false, check: Boolean = false) {
                add(UiNode(size + 1, if (edit) "EditText" else "View", text, "", click, edit, false,
                    packageName = app, windowId = window, resourceId = id,
                    inputValue = if (edit) text else "", checked = check))
            }
            if (schedule) {
                addControl("action_today", "Jump to Today", click = true)
                addControl("action_search", "Search", click = true)
                return@buildList
            }
            if (editor) {
                addControl("toolbar_title", editorTitle)
                addControl("event_title", "Dentist", edit = true)
                addControl("save", "Save", click = true)
                addControl("start_time", "9:00 AM", click = true)
                addControl("end_time", "10:00 AM", click = true)
                return@buildList
            }
            addControl("alertTitle", pickerTitle)
            addControl("button1", "OK", click = true)
            addControl("button2", "Cancel", click = true)
            val h = if (twentyFourHour) time.hour.toString().padStart(2, '0')
                else ((time.hour + 11) % 12 + 1).toString()
            val m = time.minute.toString().padStart(2, '0')
            if (analog) {
                addControl("hours", h)
                addControl("minutes", m)
                addControl("am_label", "AM", click = true, check = time.hour < 12)
                addControl("pm_label", "PM", click = true, check = time.hour >= 12)
                addControl("toggle_mode", "Switch to text input mode", click = true)
            } else {
                addControl("input_hour", h, edit = true)
                addControl("input_minute", m, edit = true)
                if (!twentyFourHour) addControl("am_pm_spinner", if (time.hour >= 12) "PM" else "AM")
                addControl("toggle_mode", "Switch to clock mode", click = true)
            }
        }

        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            assertEquals(captureTree(), nodes)
            val id = when (action) {
                is AgentAction.Tap -> action.nodeId
                is AgentAction.Type -> action.nodeId
                else -> error("Unexpected action")
            }
            val resource = nodes.single { it.id == id }.resourceId
            actions += resource
            when (resource) {
                "start_time", "end_time" -> {
                    editor = false
                    analog = true
                    window++
                    time = LocalTime.of(if (resource == "start_time") 9 else 10, if (wrongTimeOnOpen) 5 else 0)
                }
                "toggle_mode" -> {
                    analog = !analog
                    if (resetPeriod) time = time.withHour(time.hour % 12)
                }
                "am_label" -> time = time.withHour(time.hour % 12)
                "pm_label" -> time = time.withHour(12 + time.hour % 12)
                "input_hour" -> {
                    val entered = (action as AgentAction.Type).text.toInt()
                    val value = if (twentyFourHour) entered else entered % 12 + (time.hour / 12) * 12
                    if (delayHour) {
                        pendingHour = value
                        return ExecResult(false, "waiting for input", pendingReadback = true)
                    }
                    time = time.withHour(if (wrongReadback) 6 else value)
                }
                "input_minute" -> time = time.withMinute((action as AgentAction.Type).text.toInt())
                "action_search", "action_today" -> Unit
                else -> error("Unexpected control $resource")
            }
            return ExecResult(true, "ok")
        }

        override fun stopped() = false
        override suspend fun confirm(action: AgentAction): Boolean {
            holds++
            duringHold()
            return allow
        }
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
    }
}
