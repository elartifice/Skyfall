package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.AlarmTargets
import dev.skyfall.core.Bounds
import dev.skyfall.core.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmTargetsTest {
    private fun alarm(id: Int, label: String, top: Int, checked: Boolean = false) = UiNode(
        id = id, className = "Switch", text = "", contentDescription = label, clickable = true,
        editable = false, scrollable = false, packageName = "com.google.android.deskclock",
        role = "switch", checked = checked, bounds = Bounds(1080, top, 1248, top + 144), resourceId = "onoff",
    )

    private val first = alarm(5, "8:30 AM alarm", 623)
    private val second = alarm(9, "9:00 AM alarm", 1047, checked = true)
    private val clock = listOf(
        second,
        first.copy(id = 1, resourceId = "digital_clock", role = "button", className = "TextView", text = "8:30\u200aAM"),
        first.copy(id = 2, resourceId = "arrow", role = "button", className = "ImageButton", contentDescription = "Expand 8:30 AM alarm"),
        first.copy(id = 3, resourceId = "vibrate", contentDescription = "Vibrate"),
        first,
    )

    @Test
    fun usesTheVisibleSwitchInScreenOrderAndNeverTogglesAnAlreadyCorrectAlarm() {
        assertEquals(AgentAction.Tap(5), AlarmTargets.match("turn on the first alarm", clock))
        assertEquals(AgentAction.Tap(9), AlarmTargets.match("please switch my second alarm off", clock))
        assertEquals(AgentAction.Done, AlarmTargets.match("Disable the 1st alarm.", clock))
        assertEquals(AgentAction.Done, AlarmTargets.match("turn on the 9:00 alarm", clock))
        assertEquals(AgentAction.Tap(5), AlarmTargets.match("enable the alarm at 8:30 a.m.", clock))
        assertNull(AlarmTargets.match("turn on the third alarm", clock))
    }

    @Test
    fun handlesVideoCommandsAndClockFormats() {
        for (displayed in listOf("05:20 alarm", "5:20\u202fAM alarm", "05:20")) {
            val rows = clock + alarm(14, displayed, 1400)
            for (text in listOf("activate the 5:20 alarm", "turn on the 5:20 alarm", "Turn the 05:20 alarm on.")) {
                assertTrue(AlarmTargets.isRequest(text))
                assertEquals(AgentAction.Tap(14), AlarmTargets.match(text, rows))
            }
        }
        val rows = listOf(alarm(1, "12:00 AM alarm", 1), alarm(2, "12:00 PM alarm", 500))
        assertNull(AlarmTargets.match("activate the 12:00 alarm", rows))
        assertEquals(AgentAction.Tap(1), AlarmTargets.match("activate the 00:00 alarm", rows))
        assertEquals(AgentAction.Tap(2), AlarmTargets.match("activate the 12:00 p.m. alarm", rows))
    }

    @Test
    fun ambiguousMissingAndForeignControlsNeverMatch() {
        assertFalse(AlarmTargets.isRequest("open the alarm clock"))
        assertTrue(AlarmTargets.isRequest("turn on the alarm"))
        assertNull(AlarmTargets.match("turn on the alarm", clock))
        assertNull(AlarmTargets.match("activate the 25:20 alarm", clock))
        assertNull(AlarmTargets.match("turn on the first alarm", listOf(first.copy(packageName = "com.example"))))
        assertNull(AlarmTargets.match("turn on the first alarm", listOf(first.copy(clickable = false))))
        assertNull(AlarmTargets.match("turn on the first alarm", listOf(first.copy(enabled = false))))
        assertNull(AlarmTargets.match("turn on the first alarm", listOf(first.copy(contentDescription = "")) + second))
        assertNull(AlarmTargets.match("turn on the 8:30 alarm", clock + first.copy(id = 7)))
        val ambiguous = clock + alarm(11, "8:30 PM alarm", 1400)
        assertNull(AlarmTargets.match("turn on the 8:30 alarm", ambiguous))
        assertEquals(AgentAction.Tap(11), AlarmTargets.match("turn on the 20:30 alarm", ambiguous))
        assertEquals(AgentAction.Tap(5), AlarmTargets.match("turn on the 08:30 alarm", ambiguous))
    }

    @Test
    fun unlabeledSwitchRequiresUniqueClockTextOnItsOwnRowOrCard() {
        val target = first.copy(contentDescription = "")
        val face = target.copy(
            id = 20, className = "TextView", role = "button", resourceId = "digital_clock",
            text = "05:20", bounds = Bounds(96, 415, 487, 623),
        )
        val request = "activate the 5:20 alarm"
        assertEquals(AgentAction.Tap(target.id), AlarmTargets.match(request, listOf(target, face, second)))
        assertNull(AlarmTargets.match(request, listOf(target, face.copy(windowId = 42))))
        assertNull(AlarmTargets.match(request, listOf(target, face, face.copy(id = 21, text = "06:20"))))
        assertNull(AlarmTargets.match(request, listOf(target, face.copy(resourceId = "snooze_until"))))
        val lower = target.copy(bounds = Bounds(1080, 665, 1248, 765))
        assertNull(AlarmTargets.match(request, listOf(lower, face)))
        val card = face.copy(
            id = 22, className = "CardView", resourceId = "", text = "Alarm", bounds = Bounds(48, 367, 1296, 767),
        )
        assertEquals(AgentAction.Tap(target.id), AlarmTargets.match(request, listOf(lower, face, card)))
        assertNull(AlarmTargets.match(request, listOf(lower, face, card, first.copy(id = 23))))
    }

    @Test
    fun verifiesSameTimeAndRequestedStateEvenWhenIdsChange() {
        val clause = "turn on the first alarm"
        assertFalse(AlarmTargets.isSatisfied(clause, clock, clock))
        assertFalse(AlarmTargets.isSatisfied(clause, clock, listOf(second)))
        assertFalse(AlarmTargets.isSatisfied(clause, clock, emptyList()))
        assertTrue(AlarmTargets.isSatisfied(clause, clock, listOf(first.copy(id = 20, checked = true), second)))
    }
}
