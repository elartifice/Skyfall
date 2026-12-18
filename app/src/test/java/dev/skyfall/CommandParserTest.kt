package dev.skyfall

import dev.skyfall.core.AppIndex
import dev.skyfall.core.CommandParser
import dev.skyfall.core.Control
import dev.skyfall.core.Intent
import dev.skyfall.core.SettingsIntents
import org.junit.Assert.assertEquals
import org.junit.Test

class CommandParserTest {
    private fun parse(utterance: String): List<Intent> =
        CommandParser.parse(utterance) { name -> AppIndex.find(name, PHONE_APPS)?.exact == true }.map { it.intent }

    @Test
    fun openIsATargetNotYetAnAppOrATab() {
        assertEquals(listOf(Intent.Open("stopwatch")), parse("open stopwatch"))
        assertEquals(listOf(Intent.Open("world clock")), parse("Open world clock."))
        assertEquals(listOf(Intent.Open("clock")), parse("open the clock"))
        assertEquals(listOf(Intent.Open("stopwatch")), parse("go to the stopwatch tab"))
        assertEquals(listOf(Intent.Open("timers")), parse("show me timers"))
        assertEquals(listOf(Intent.Open("WhatsApp")), parse("hey skyfall, please open WhatsApp"))
    }

    @Test
    fun launchAndAppWordsMeanAnApp() {
        assertEquals(listOf(Intent.Launch("Maps")), parse("launch Maps"))
        assertEquals(listOf(Intent.Launch("clock")), parse("open the clock app"))
    }

    @Test
    fun settingsPagesKeepTheirShortcut() {
        assertEquals(listOf(Intent.Settings(SettingsIntents.BLUETOOTH)), parse("open bluetooth settings"))
        assertEquals(listOf(Intent.Settings(SettingsIntents.WIFI)), parse("go to wifi"))
        assertEquals(listOf(Intent.Settings(SettingsIntents.NETWORK)), parse("open Network & internet"))
        assertEquals(listOf(Intent.Open("Settings")), parse("open Settings"))
    }

    @Test
    fun aChatIsNamedByItsPerson() {
        assertEquals(listOf(Intent.Open("Marc")), parse("open Marc's chat"))
        assertEquals(listOf(Intent.Open("Mark")), parse("open Mark’s chat"))
        assertEquals(listOf(Intent.Open("marks")), parse("open marks chat"))
        assertEquals(listOf(Intent.Open("Marc")), parse("open the chat with Marc"))
        assertEquals(listOf(Intent.Open("Lucía Ferrer")), parse("go to Lucía Ferrer's conversation"))
    }

    @Test
    fun aTrailingAppIsAPlaceOnlyWhenItIsAnApp() {
        assertEquals(
            listOf(Intent.Launch("WhatsApp"), Intent.Open("Marc")),
            parse("open Marc's chat in WhatsApp"),
        )
        assertEquals(listOf(Intent.Tap("Sign in")), parse("tap Sign in"))
        assertEquals(listOf(Intent.Open("Sign in")), parse("open Sign in"))
        assertEquals(listOf(Intent.Open("whats app")), parse("open whats app"))
        assertEquals(listOf(Intent.Tap("Turn on")), parse("press Turn on"))
    }

    @Test
    fun tapsNameWhatIsOnTheScreen() {
        assertEquals(listOf(Intent.Tap("Network & internet")), parse("tap Network & internet"))
        assertEquals(listOf(Intent.Tap("Marc")), parse("click on Marc"))
        assertEquals(listOf(Intent.Tap("Add alarm")), parse("press the Add alarm button"))
        assertEquals(listOf(Intent.Back), parse("tap back"))
    }

    @Test
    fun sendIsAControlHoweverItIsSaid() {
        val send = listOf(Intent.Press(Control.SEND))
        for (command in listOf("send", "send it", "send message", "send the message", "click send", "tap send", "press the send button", "post it", "Send.")) {
            assertEquals(command, send, parse(command))
        }
    }

    @Test
    fun typedWordsAreKeptWhole() {
        assertEquals(listOf(Intent.Type("how are you")), parse("type how are you"))
        assertEquals(listOf(Intent.Type("come and go as you like")), parse("type come and go as you like"))
        assertEquals(listOf(Intent.Type("open the door, then call me")), parse("type open the door, then call me"))
        assertEquals(listOf(Intent.Type("hello in Search")), parse("type hello in Search"))
        assertEquals(listOf(Intent.Type("I'm on my way!")), parse("type I'm on my way!"))
        assertEquals(listOf(Intent.Type("See you at 8.")), parse("Type See you at 8."))
        assertEquals(
            listOf(Intent.Type("how are you"), Intent.Press(Control.SEND)),
            parse("type how are you and send it"),
        )
        assertEquals(
            listOf(Intent.Type("on my way"), Intent.Press(Control.SEND)),
            parse("write on my way and then send"),
        )
    }

    @Test
    fun writingAPostIsAPlanThatStopsBeforePosting() {
        assertEquals(
            listOf(Intent.Launch("X"), Intent.Press(Control.COMPOSE), Intent.Type("how amazing Skyfall is", literal = true)),
            parse("write a post on X saying how amazing Skyfall is"),
        )
        assertEquals(listOf(Intent.Launch("x"), Intent.Press(Control.COMPOSE)), parse("write a post on x"))
        assertEquals(listOf(Intent.Launch("X"), Intent.Press(Control.COMPOSE)), parse("Write a post on X."))
        assertEquals(
            listOf(Intent.Launch("X"), Intent.Press(Control.COMPOSE), Intent.Type("Hello, World! It works.", literal = true)),
            parse("write a post on X saying Hello, World! It works."),
        )
        assertEquals(
            listOf(Intent.Press(Control.COMPOSE), Intent.Type("hello", literal = true)),
            parse("write a new post saying \"hello\""),
        )
        assertEquals(
            listOf(Intent.Launch("X"), Intent.Press(Control.COMPOSE), Intent.Type("shipping today", literal = true)),
            parse("tweet shipping today"),
        )
        assertEquals(
            listOf(Intent.Launch("X"), Intent.Press(Control.COMPOSE), Intent.Type("good morning", literal = true)),
            parse("post good morning on X"),
        )
    }

    @Test
    fun otherThingsToWriteAreLeftToTheModel() {
        assertEquals(listOf(Intent.Unknown), parse("write a message to Ana saying hi"))
        assertEquals(listOf(Intent.Unknown), parse("write an email to the landlord"))
        assertEquals(listOf(Intent.Unknown), parse("mute this conversation"))
    }

    @Test
    fun commandsChainOnAndThenAndCommas() {
        assertEquals(
            listOf(Intent.Open("Settings"), Intent.Tap("Network & internet")),
            parse("Open Settings and tap Network & internet"),
        )
        assertEquals(
            listOf(Intent.Open("Clock"), Intent.Open("stopwatch"), Intent.Back),
            parse("Open Clock and open stopwatch and then go back"),
        )
        assertEquals(
            listOf(Intent.Open("clock"), Intent.Open("world clock")),
            parse("Open the clock and go to world clock"),
        )
        assertEquals(
            listOf(Intent.Open("Maps"), Intent.Scroll("down"), Intent.Back),
            parse("open Maps, scroll down, go back"),
        )
    }

    @Test
    fun questionsStayQuestions() {
        assertEquals(listOf(Intent.Ask("What is on this screen?")), parse("What is on this screen?"))
        assertEquals(listOf(Intent.Ask("how much battery is left")), parse("how much battery is left"))
        assertEquals(listOf(Intent.Ask("is the alarm on?")), parse("is the alarm on?"))
    }

    @Test
    fun nothingToDoIsAnEmptyPlan() {
        assertEquals(emptyList<Intent>(), parse("   "))
        assertEquals(emptyList<Intent>(), parse("hey skyfall"))
    }
}
