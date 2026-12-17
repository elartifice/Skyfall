package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.FastPath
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
    }

    @Test
    fun routesObviousActionsWithoutAModel() {
        assertEquals(AgentAction.OpenApp("Settings"), FastPath.match("Open Settings", emptyList()))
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
    }

    @Test
    fun screenQuestionsAreNotActions() {
        assertTrue(FastPath.isScreenQuestion("What is on this screen?"))
        assertTrue(FastPath.needsPixels("What is on this screen?", emptyList()))
        assertTrue(!FastPath.needsPixels("What is on this screen?", listOf(node(1, "Settings"), node(2, "Search"))))
        assertTrue(FastPath.needsPixels("what color is the icon on the screen", listOf(node(1, "A"), node(2, "B"))))
    }

    private fun node(id: Int, text: String, editable: Boolean = false) = UiNode(
        id = id,
        className = if (editable) "EditText" else "Button",
        text = text,
        contentDescription = "",
        clickable = true,
        editable = editable,
        scrollable = false,
    )
}
