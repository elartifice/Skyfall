package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.FastPath
import dev.skyfall.core.NodeLabels
import dev.skyfall.core.SettingsIntents
import dev.skyfall.core.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastPathTest {
    @Test
    fun splitsMultiStepCommands() {
        assertEquals(
            listOf("Open Settings", "tap Network & internet"),
            FastPath.splitClauses("Open Settings and tap Network & internet"),
        )
        assertEquals(
            listOf("Scroll down", "scroll up"),
            FastPath.splitClauses("Scroll down and then scroll up"),
        )
        assertEquals(
            listOf("Open Clock", "tap Alarm"),
            FastPath.splitClauses("Open Clock and tap Alarm"),
        )
        assertEquals(listOf("Go back"), FastPath.splitClauses("Go back"))
        assertEquals(
            listOf("open the clock", "open the world clock"),
            FastPath.splitClauses("open the clock and the world clock"),
        )
        assertEquals(listOf("open network and internet"), FastPath.splitClauses("open network and internet"))
        assertEquals(
            listOf("open X", "tap compose", "type how amazing Skyfall is", "tap post"),
            FastPath.splitClauses("write a post on X saying how amazing Skyfall is"),
        )
        assertEquals(
            listOf("open x", "tap compose"),
            FastPath.splitClauses("write a post on x"),
        )
    }

    @Test
    fun routesObviousActionsWithoutAModel() {
        assertEquals(AgentAction.OpenApp("Settings"), FastPath.match("Open Settings", emptyList()))
        assertEquals(
            AgentAction.OpenApp("Settings"),
            FastPath.match("Open Settings", listOf(node(1, "Settings"))),
        )
        assertEquals(AgentAction.OpenApp("Settings"), FastPath.match("please open the Settings app", emptyList()))
        assertEquals(AgentAction.OpenApp("com.spotify.music"), FastPath.match("launch com.spotify.music", emptyList()))
        assertEquals(AgentAction.Back, FastPath.match("Go back", emptyList()))
        assertEquals(AgentAction.Back, FastPath.match("press back", emptyList()))
        assertEquals(AgentAction.Scroll("down"), FastPath.match("Scroll down", emptyList()))
        assertEquals(AgentAction.Scroll("up"), FastPath.match("swipe up", emptyList()))
        assertNull(FastPath.match("Open Clock and tap Alarm", emptyList()))
        assertNull(FastPath.match("What is on this screen?", emptyList()))
    }

    @Test
    fun mapsSettingsPhrasesToIntentsAndLeavesTheSettingsAppAlone() {
        assertEquals(AgentAction.OpenSettings(SettingsIntents.BLUETOOTH), FastPath.match("open Bluetooth settings", emptyList()))
        assertEquals(AgentAction.OpenSettings(SettingsIntents.WIFI), FastPath.match("open wi-fi", emptyList()))
        assertEquals(AgentAction.OpenSettings(SettingsIntents.WIFI), FastPath.match("please open the wifi settings", emptyList()))
        assertEquals(AgentAction.OpenSettings(SettingsIntents.NETWORK), FastPath.match("open network and internet", emptyList()))
        assertEquals(AgentAction.OpenSettings(SettingsIntents.DISPLAY), FastPath.match("open display settings", emptyList()))
        assertEquals(AgentAction.OpenSettings(SettingsIntents.SOUND), FastPath.match("open sound", emptyList()))
        assertEquals(AgentAction.OpenSettings(SettingsIntents.BATTERY), FastPath.match("open battery settings", emptyList()))
        assertEquals(AgentAction.OpenSettings(SettingsIntents.LOCATION), FastPath.match("open location", emptyList()))
        assertEquals(AgentAction.OpenApp("Settings"), FastPath.match("Open Settings", emptyList()))
        assertNull(SettingsIntents.resolve("Clock"))
    }

    @Test
    fun tapsTheBestVisibleLabel() {
        val nodes = listOf(
            node(1, "Network & internet"),
            node(2, "Connected devices"),
            node(3, "Apps"),
        )
        assertEquals(AgentAction.Tap(1), FastPath.match("Tap Network & internet", nodes))
        assertEquals(AgentAction.Tap(1), FastPath.match("tap Network", nodes))
    }

    @Test
    fun refusesAmbiguousTaps() {
        val nodes = listOf(node(1, "Save draft"), node(2, "Save file"))
        assertNull(FastPath.match("tap Save", nodes))
        assertEquals(AgentAction.Tap(2), FastPath.match("tap Save file", nodes))
    }

    @Test
    fun tapsPixelClockAlarmTabInsteadOfNearbyAlarmWords() {
        val (text, description) = NodeLabels.textAndDescription("", "", "Alarm", "")
        assertEquals("", text)
        assertEquals("Alarm", description)
        val nodes = listOf(
            node(1, "Add alarm"),
            node(2, "Alarm volume"),
            node(3, "Alarms", contentDescription = "Alarm"),
            node(4, "", contentDescription = "Alarm tab"),
        )
        assertEquals(AgentAction.Tap(3), FastPath.match("tap Alarm", nodes))
        assertEquals(AgentAction.Tap(4), FastPath.match("tap Alarm", listOf(nodes[1], nodes[3])))
    }

    @Test
    fun typesOnlyIntoAnEditableField() {
        val nodes = listOf(
            node(1, "Search", editable = true),
            node(2, "Search", editable = false),
        )
        assertEquals(AgentAction.Type(1, "hello"), FastPath.match("type hello in Search", nodes))
        assertEquals(
            AgentAction.Type(1, "meet me in the park"),
            FastPath.match("type meet me in the park in Search", nodes),
        )
        assertNull(FastPath.match("type hello in Search", listOf(node(2, "Search"))))
        assertEquals(
            AgentAction.Type(1, "how are you"),
            FastPath.match("type how are you", listOf(node(1, "Message", editable = true, focused = true))),
        )
        assertEquals(
            AgentAction.Type(1, "how are you"),
            FastPath.match("type how are you", listOf(node(1, "Message", editable = true))),
        )
    }

    @Test
    fun sendAndFuzzyOpenHitVisibleRows() {
        val clock = listOf(
            node(1, "Alarms", selected = true, role = "tab"),
            node(2, "Clock", role = "tab"),
            node(3, "Timer", role = "tab"),
            node(4, "Stopwatch", role = "tab"),
            node(9, "Bedtime", role = "tab"),
        )
        assertEquals(AgentAction.Tap(2), FastPath.match("open world clock", clock))
        assertEquals(AgentAction.Tap(3), FastPath.match("open timers", clock))
        assertEquals(AgentAction.Tap(1), FastPath.match("open alarms", clock))
        assertEquals(AgentAction.Tap(4), FastPath.match("open stopwatch", clock))
        assertEquals(AgentAction.Tap(9), FastPath.match("open bedtime", clock))
        val composer = listOf(node(11, "New post", role = "button"))
        assertEquals(AgentAction.Tap(11), FastPath.match("tap compose", composer))
        val chats = listOf(node(7, "Marc"), node(8, "Anna"))
        assertEquals(AgentAction.Tap(7), FastPath.match("open Mark's chat", chats))
        val chat = listOf(
            node(5, "Message", editable = true, focused = true),
            node(6, "Send"),
        )
        assertEquals(AgentAction.Tap(6), FastPath.match("click send", chat))
        assertEquals(AgentAction.Tap(6), FastPath.match("send message", chat))
    }

    @Test
    fun screenQuestionsAreNotActions() {
        assertTrue(FastPath.isScreenQuestion("What is on this screen?"))
        assertTrue(FastPath.needsPixels("What is on this screen?", emptyList()))
        assertTrue(!FastPath.needsPixels("What is on this screen?", listOf(node(1, "Settings"), node(2, "Search"))))
        assertTrue(FastPath.needsPixels("what color is the icon on the screen", listOf(node(1, "A"), node(2, "B"))))
    }

    private fun node(
        id: Int,
        text: String,
        editable: Boolean = false,
        contentDescription: String = "",
        focused: Boolean = false,
        selected: Boolean = false,
        role: String = "button",
    ) = UiNode(
        id = id,
        className = if (editable) "EditText" else "Button",
        text = text,
        contentDescription = contentDescription,
        clickable = true,
        editable = editable,
        scrollable = false,
        focused = focused,
        selected = selected,
        role = if (editable) "field" else role,
    )
}
