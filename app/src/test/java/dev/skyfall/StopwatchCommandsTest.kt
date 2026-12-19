package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.FastPath
import dev.skyfall.core.NodeRebind
import dev.skyfall.core.StopwatchCommands
import dev.skyfall.core.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopwatchCommandsTest {
    private val clock = "com.google.android.deskclock"
    private val start = UiNode(
        id = 4, className = "Button", text = "", contentDescription = "Start",
        clickable = true, editable = false, scrollable = false, packageName = clock,
        resourceId = "fab", role = "button", windowId = 12,
    )
    private val tab = start.copy(
        id = 9, className = "FrameLayout", contentDescription = "Stopwatch", clickable = false,
        resourceId = "tab_menu_stopwatch", role = "tab", selected = true,
    )
    private val time = start.copy(id = 3, resourceId = "stopwatch_time_wrapper", text = "00", contentDescription = "")
    private val reset = start.copy(id = 5, resourceId = "left_button", contentDescription = "Reset")
    private val idle = listOf(tab, time, start)

    @Test
    fun onlyACompleteRequestToStartANamedStopwatchCanLaunchClock() {
        for (text in listOf("Start the stopwatch", "start a stopwatch", "Please start my stop watch!",
            "start  stopwatch", "Could you please start the stopwatch?")) {
            assertTrue(text, StopwatchCommands.needsStopwatch(text))
            assertTrue(text, StopwatchCommands.isControl(text))
            assertEquals(AgentAction.Tap(4), StopwatchCommands.match(text, idle))
        }
        for (text in listOf("Start it", "Pause it", "Stop the stopwatch", "Resume my stopwatch", "Reset it")) {
            assertFalse(text, StopwatchCommands.needsStopwatch(text))
            assertTrue(text, StopwatchCommands.isControl(text))
        }
        for (text in listOf("Open Stopwatch", "Start Clock", "Start a timer", "Tap Start", "Stop",
            "Start a stopwatch then reset it", "Don't start the stopwatch", "Type start a stopwatch",
            "I need the stopwatch for my workout")) {
            assertFalse(text, StopwatchCommands.needsStopwatch(text))
            assertFalse(text, StopwatchCommands.isControl(text))
            assertNull(StopwatchCommands.match(text, idle))
        }
    }

    @Test
    fun keepsSpanishScreenQuestionsReadOnlyAndRejectsReusedButtons() {
        val paused = listOf(tab, start.copy(contentDescription = "Resume"), reset)
        assertFalse(FastPath.isScreenQuestion("Resume it"))
        assertEquals(AgentAction.Tap(4), FastPath.match("Resume the stopwatch", paused))
        assertTrue(FastPath.isScreenQuestion("Resume la pantalla"))
        val timer = listOf(tab.copy(resourceId = "tab_menu_timer"), time, start)
        assertNull(NodeRebind.align(AgentAction.Tap(4), idle, timer))
    }

    @Test
    fun runningAndPausedMeasurementsAreNeverRestarted() {
        for (label in listOf("Stop", "Pause", "Pause stopwatch")) {
            val running = listOf(tab, start.copy(contentDescription = label))
            assertEquals(AgentAction.Done, StopwatchCommands.match("Start the stopwatch", running))
            assertEquals(AgentAction.Tap(4), StopwatchCommands.match("Pause it", running))
            assertEquals(AgentAction.Tap(4), StopwatchCommands.match("Stop the stopwatch", running))
            assertNull(StopwatchCommands.match("Reset it", running + reset))
        }
        for (label in listOf("Resume", "Start")) {
            val paused = listOf(tab, start.copy(contentDescription = label), reset)
            assertNull(StopwatchCommands.match("Start the stopwatch", paused))
            assertEquals(AgentAction.Done, StopwatchCommands.match("Pause it", paused))
            assertEquals(AgentAction.Tap(4), StopwatchCommands.match("Resume it", paused))
            assertEquals(AgentAction.Tap(5), StopwatchCommands.match("Reset the stopwatch", paused))
        }
        assertNull(StopwatchCommands.match("Start it", listOf(tab, start, time.copy(text = "01 · 23"))))
        assertNull(StopwatchCommands.match("Resume it", idle))
        assertNull(StopwatchCommands.match("Pause it", idle))
        assertNull(StopwatchCommands.match("Reset it", idle))
    }

    @Test
    fun rejectsForeignAmbiguousDisabledOrConflictingControls() {
        val wrongScreens = listOf(
            idle.map { it.copy(packageName = "com.example.clock") },
            listOf(tab.copy(selected = false), start),
            listOf(tab, start),
            listOf(tab, start, time.copy(text = "")),
            listOf(tab.copy(resourceId = "tab_menu_timer"), start),
            listOf(tab, start.copy(windowId = 14)),
            listOf(tab, start.copy(packageName = "com.example")),
            listOf(tab, start.copy(enabled = false)),
            listOf(tab, start.copy(clickable = false)),
            listOf(tab, start.copy(editable = true)),
            listOf(tab, start.copy(resourceId = "timer_start")),
            listOf(tab, start.copy(contentDescription = "Start timer")),
            listOf(tab, start.copy(text = "Pause")),
            idle + start.copy(id = 6),
            idle + tab.copy(id = 8, resourceId = "tab_menu_clock"),
        )
        for (screen in wrongScreens) assertNull(StopwatchCommands.match("Start a stopwatch", screen))
        val paused = listOf(tab, start.copy(contentDescription = "Resume"))
        assertNull(StopwatchCommands.match("Reset it", paused + reset.copy(enabled = false)))
        assertNull(StopwatchCommands.match("Reset it", paused + reset + reset.copy(id = 8)))
        assertNull(StopwatchCommands.match("Reset it", paused + reset.copy(contentDescription = "Reset timer")))
    }
}
