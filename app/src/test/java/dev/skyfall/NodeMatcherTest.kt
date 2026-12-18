package dev.skyfall

import dev.skyfall.core.AppEntry
import dev.skyfall.core.AppIndex
import dev.skyfall.core.NodeMatcher
import dev.skyfall.core.UiNode
import dev.skyfall.core.Words
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeMatcherTest {
    private fun node(
        id: Int,
        vararg parts: String,
        description: String = "",
        clickable: Boolean = true,
    ) = UiNode(
        id = id,
        className = "View",
        text = parts.joinToString(" "),
        contentDescription = description,
        clickable = clickable,
        editable = false,
        scrollable = false,
        parts = parts.toList(),
    )

    private fun pick(query: String, vararg nodes: UiNode): Int? = NodeMatcher.best(query, nodes.toList())?.node?.id

    @Test
    fun exactBeatsEverything() {
        assertEquals(2, pick("stopwatch", node(1, "Stop"), node(2, "Stopwatch"), node(3, "Stopwatch settings")))
        assertEquals(1, pick("wi-fi & réseau", node(1, "Wi‑Fi & Reseau"), node(2, "Wi-Fi")))
    }

    @Test
    fun pluralsAndSplitWordsMatch() {
        assertEquals(1, pick("timers", node(1, "Timer"), node(2, "Time zone")))
        assertEquals(1, pick("alarm", node(1, "Alarms"), node(2, "Add alarm")))
        assertEquals(1, pick("whats app", node(1, "WhatsApp")))
        assertEquals(1, pick("stopwatch", node(1, "Stopwatch tab")))
    }

    @Test
    fun aLiteralNameBeatsASoundAlike() {
        val marc = node(1, "Marc", "12:41", "see you")
        val markStevens = node(2, "Mark Stevens", "11:05", "ok")
        assertEquals(2, pick("mark", marc, markStevens))
        assertEquals(1, pick("marc", marc, markStevens))
        assertEquals("with no Mark on screen, Marc is who was meant", 1, pick("mark", marc, node(3, "Dad")))
        assertEquals("speech drops the apostrophe of Mark's", 1, pick("marks", marc, node(3, "Dad")))
    }

    @Test
    fun aNameInAMessagePreviewDoesNotWinTheRow() {
        val lucia = node(1, "Lucía Ferrer", "12:58", "Ask Marc about Saturday")
        val marc = node(2, "Marc", "12:41", "Yes!")
        assertEquals(2, pick("marc", lucia, marc))
        assertNull("a mention in a preview is not enough to open a chat", NodeMatcher.best("marc", listOf(lucia))?.takeIf { it.score >= NodeMatcher.ACCEPT })
    }

    @Test
    fun aLongerSpokenNameFindsAShorterLabel() {
        assertEquals(1, pick("world clock", node(1, "Clock"), node(2, "Timer")))
        assertEquals(1, pick("network and internet settings", node(1, "Network & internet"), node(2, "Apps")))
    }

    @Test
    fun aLabelThatIsOnlyPartOfTheRequestMustBeTheOnlyOneLikeIt() {
        val tab = node(1, "Alarm")
        val add = node(2, description = "Add alarm")
        assertNull("'new alarm' is not the Alarm tab when Add alarm is right there", pick("new alarm", tab, add))
        assertEquals(1, pick("new alarm", tab, node(3, "Timer")))
        val header = node(4, "Clock", clickable = false)
        assertEquals("a heading with the same word is not a rival", 5, pick("world clock", header, node(5, "Clock")))
    }

    @Test
    fun aClickableElementWinsATieWithItsOwnTitle() {
        val title = node(1, "Alarm", clickable = false)
        val tab = node(2, "Alarm")
        assertEquals(2, pick("alarm", title, tab))
    }

    @Test
    fun twoEquallyGoodGuessesAreNoGuess() {
        assertNull(pick("john", node(1, "John Smith"), node(2, "John Doe")))
        assertNull(pick("zebra", node(1, "Alarm"), node(2, "Timer")))
        assertNull(pick("", node(1, "Alarm")))
    }

    @Test
    fun descriptionsNameIconButtons() {
        assertEquals(2, pick("send", node(1, description = "Voice message"), node(2, description = "Send")))
        assertEquals(1, pick("new chat", node(1, description = "New chat"), node(2, "Chats")))
    }

    @Test
    fun shortWordsAreNeverFuzzy() {
        assertFalse(Words.near("on", "in"))
        assertFalse(Words.near("off", "on"))
        assertTrue(Words.near("marc", "mark"))
        assertTrue(Words.near("whatsapp", "whatsap"))
        assertFalse(Words.near("clock", "block party"))
        assertEquals("wi fi and reseau", Words.norm("Wi-Fi & Réseau"))
        assertEquals("marks chat", Words.norm("Mark's  chat"))
    }

    @Test
    fun appsAreFoundByTheNamePeopleSay() {
        val apps = listOf(
            AppEntry("Clock", "com.google.android.deskclock"),
            AppEntry("X", "com.twitter.android"),
            AppEntry("WhatsApp", "com.whatsapp"),
            AppEntry("Maps", "com.google.android.apps.maps"),
            AppEntry("Google Maps Go", "com.google.android.apps.mapslite"),
            AppEntry("YouTube Music", "com.google.android.apps.youtube.music"),
        )
        fun find(name: String) = AppIndex.find(name, apps)
        assertEquals("X", find("x")?.app?.label)
        assertEquals("X", find("Twitter")?.app?.label)
        assertEquals("WhatsApp", find("whats app")?.app?.label)
        assertEquals("Clock", find("the clock app")?.app?.label)
        assertEquals("Clock", find("com.google.android.deskclock")?.app?.label)
        assertTrue(find("clock")!!.exact)
        assertEquals("YouTube Music", find("youtube")?.app?.label)
        assertFalse("a partial name is a guess", find("youtube")!!.exact)
        assertEquals("Maps", find("maps")?.app?.label)
        assertNull(find("stopwatch"))
        assertNull(find("world clock"))
        assertNull(find("marc"))
        assertNull(find(""))
    }
}
