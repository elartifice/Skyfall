package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.AlarmTargets
import dev.skyfall.core.NodeRebind
import dev.skyfall.core.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmPrerequisiteTest {
    private val home = UiNode(
        id = 1, packageName = "com.google.android.apps.nexuslauncher", className = "TextView",
        text = "Clock", contentDescription = "", clickable = true, editable = false, scrollable = false,
    )
    private val alarm = home.copy(
        id = 4, packageName = "com.google.android.deskclock", className = "Switch",
        text = "", contentDescription = "8:30 AM alarm", role = "switch", resourceId = "onoff",
    )

    @Test
    fun rejectsAnUnchangedSwitchBesideAChangedAlarmTime() {
        val toggle = alarm.copy(resourceId = "onoff", contentDescription = "Alarm")
        val time = toggle.copy(id = 9, resourceId = "alarm_time", text = "8:30 AM")
        val tap = AgentAction.Tap(toggle.id)
        assertNull(NodeRebind.align(tap, listOf(toggle, time), listOf(toggle, time.copy(text = "9:00 AM"))))
    }

    @Test
    fun onlyExplicitTimesCanOpenClock() {
        for (request in listOf(
            "Turn on my 8:30 AM alarm.", "Enable the alarm at 12:00 p.m.", "Please activate the 05:20 alarm",
            "Switch my 20:30 alarm on", "Turn on the alarm for 00:15",
        )) assertTrue(request, AlarmTargets.needsClock(request, listOf(home)))
    }

    @Test
    fun staysPutForUnclearTargetsAndDeactivations() {
        for (request in listOf(
            "turn on my first alarm", "activate the 2nd alarm", "turn on all alarms", "enable my alarm",
            "turn on my work alarm", "turn on my 8:30 alarm", "turn on my 12:00 alarm",
            "activate the 11:10 alarm", "enable the 25:00 alarm", "enable the 00:10 am alarm",
            "turn on my 8:60 PM alarm", "activate the 13:15 pm alarm", "create an 8:30 AM alarm",
            "turn off my 8:30 AM alarm", "disable the alarm at 20:00", "switch the 08:30 alarm off",
            "turn on my 8:30 AM alarm and send a message",
        )) assertFalse(request, AlarmTargets.needsClock(request, listOf(home)))
    }

    @Test
    fun requiresAnIdentifiableNonClockScreenThenAUniqueAlarm() {
        val clause = "Turn on my 8:30 AM alarm"
        assertFalse(AlarmTargets.needsClock(clause, emptyList()))
        assertFalse(AlarmTargets.needsClock(clause, listOf(home.copy(packageName = ""))))
        assertFalse(AlarmTargets.needsClock(clause, listOf(home, alarm)))
        assertFalse(AlarmTargets.needsClock(clause, listOf(alarm)))
        assertTrue(AlarmTargets.needsClock(clause, listOf(alarm.copy(resourceId = "tab_menu_stopwatch", selected = true))))
        assertTrue(AlarmTargets.needsClock(clause, emptyList(), "dev.skyfall"))
        assertFalse(AlarmTargets.needsClock(clause, listOf(alarm.copy(packageName = "com.android.deskclock"))))
        assertNull(AlarmTargets.match(clause, listOf(home)))
        assertNull(AlarmTargets.match(clause, listOf(alarm, alarm.copy(id = 6))))
        assertEquals(AgentAction.Tap(alarm.id), AlarmTargets.match(clause, listOf(alarm)))
        assertEquals(AgentAction.Done, AlarmTargets.match(clause, listOf(alarm.copy(checked = true))))
    }
}
