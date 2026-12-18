package dev.skyfall

import dev.skyfall.core.Paths
import dev.skyfall.core.Screen
import dev.skyfall.core.StandardEval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every command that failed on a Pixel with release 7, replayed against the
 * screen it failed on. Each test names the action that must come out, and for
 * the ones that used to take seconds, that no model is asked.
 */
class ReplayTest {
    private val clock = Screens.load("clock_alarms.tree")
    private val chats = Screens.load("whatsapp_chats.tree")
    private val chat = Screens.load("whatsapp_chat.tree")
    private val draft = Screens.load("whatsapp_chat_draft.tree")
    private val xHome = Screens.load("x_home.tree")
    private val xCompose = Screens.load("x_compose.tree")
    private val settings = Screens.load("settings_home.tree")

    /** What the phone shows while an app that was just opened has not drawn yet. */
    private val blank = Screen.EMPTY

    // Clock: "open world clock", "open stopwatch" and "open timers" failed; "open alarms" took 6.2 s.

    @Test
    fun clockTabsOpenByNameWithoutAModel() {
        val tabs = mapOf(
            "open world clock" to "Clock",
            "open stopwatch" to "Stopwatch",
            "open timers" to "Timer",
            "open alarms" to "Alarm",
            "go to the stopwatch tab" to "Stopwatch",
            "show me bedtime" to "Bedtime",
        )
        for ((command, tab) in tabs) {
            val run = replay(command, FakePhone(clock))
            assertEquals(command, listOf("tap $tab"), run.phone.log)
            run.assertFast(command)
        }
    }

    @Test
    fun clockTabsOpenWhenTheAppSpellsThemTheOtherWay() {
        val plural = Screens.edited("clock_alarms.tree") { text ->
            text.replace("desc=\"Clock\"", "desc=\"World Clock\"").replace("\"CLOCK\" hidden", "\"WORLD CLOCK\" hidden").replace("\"Clock\" [", "\"World Clock\" [")
                .replace("desc=\"Timer\"", "desc=\"Timers\"").replace("\"TIMER\" hidden", "\"TIMERS\" hidden").replace("\"Timer\" [", "\"Timers\" [")
                .replace("desc=\"Alarm\"", "desc=\"Alarms\"").replace("\"ALARM\" hidden", "\"ALARMS\" hidden").replace("\"Alarm\" [70", "\"Alarms\" [70")
        }
        val tabs = mapOf(
            "open world clock" to "World Clock",
            "open stopwatch" to "Stopwatch",
            "open timers" to "Timers",
            "open timer" to "Timers",
            "open alarms" to "Alarms",
        )
        for ((command, tab) in tabs) {
            val run = replay(command, FakePhone(plural))
            assertEquals(command, listOf("tap $tab"), run.phone.log)
            run.assertFast(command)
        }
    }

    // WhatsApp chat list: "open Mark's/Marc's chat" did nothing.

    @Test
    fun aChatOpensByTheNameThatWasSaid() {
        val commands = listOf(
            "open Marc's chat",
            "open Mark's chat",
            "open marks chat",
            "open the chat with Marc",
            "go to Marc's chat",
            "tap on Marc",
            "Open Marc's conversation.",
        )
        for (command in commands) {
            val run = replay(command, FakePhone(chats))
            assertEquals(command, listOf("tap Marc"), run.phone.log)
            run.assertFast(command)
        }
    }

    @Test
    fun aChatInAnotherAppOpensThatAppFirst() {
        val phone = FakePhone(settings).onOpen("WhatsApp", blank, blank, chats)
        val run = replay("open Marc's chat in WhatsApp", phone)
        assertEquals(listOf("open WhatsApp", "tap Marc"), phone.log)
        run.assertFast()
    }

    // WhatsApp chat: "type how are you" showed Confirm and never typed.

    @Test
    fun typingGoesIntoTheMessageFieldAtOnce() {
        val phone = FakePhone(chat).onType("entry") { draft }
        val run = replay("type how are you", phone)
        assertEquals(listOf("type entry: how are you"), phone.log)
        assertTrue("typing is not held", run.signals.held.isEmpty())
        run.assertFast()
    }

    // "send message" was typed into the chat as text; "click send" failed and ended listening.

    @Test
    fun sendIsNeverImprovisedWhenThereIsNoSendButton() {
        for (command in listOf("send message", "send", "send it", "click send", "tap send", "press the send button")) {
            // What release 7's model did with this command.
            val model = FakeModel("type 12 \"send message\"")
            val run = replay(command, FakePhone(chat), model)
            assertTrue(command, run.phone.log.isEmpty())
            assertTrue("$command reached the model", model.prompts.isEmpty())
            assertFalse(command, run.steps.single().executed)
            assertEquals(command, "no send button on this screen", run.steps.single().detail)
        }
    }

    @Test
    fun sendTapsSendAfterTheCancelWindow() {
        for (command in listOf("send message", "send", "click send", "tap send", "send the message")) {
            val run = replay(command, FakePhone(draft))
            assertEquals(command, listOf("tap Send"), run.phone.log)
            assertEquals(command, listOf("Send: “how are you”"), run.signals.held)
            run.assertFast(command)
        }
    }

    @Test
    fun cancellingTheWindowSendsNothing() {
        val run = replay("send message", FakePhone(draft), signals = FakeSignals(allow = false))
        assertTrue(run.phone.log.isEmpty())
        assertEquals("cancelled", run.steps.single().detail)
        assertFalse(run.steps.single().executed)
    }

    @Test
    fun typeAndSendInOneSentence() {
        val phone = FakePhone(chat).onType("entry") { draft }
        val run = replay("type how are you and send it", phone)
        assertEquals(listOf("type entry: how are you", "tap Send"), phone.log)
        assertEquals(1, run.signals.held.size)
        run.assertFast()
    }

    // X: "write a post on X saying how amazing Skyfall is" only opened X; "write a post on x" failed.

    @Test
    fun writingAPostOpensXStartsAPostAndTypesIt() {
        // It starts in WhatsApp, whose "New chat" button must not be mistaken for X's compose button.
        val phone = FakePhone(chats)
            .onOpen("X", blank, blank, xHome)
            .onTap("composer_write", xHome, xCompose)
            .onType("tweet_text") { Screens.typed(xCompose, "tweet_text", it) }
        val run = replay("write a post on X saying how amazing Skyfall is", phone)
        assertEquals(
            listOf("open X", "tap New post", "type tweet_text: how amazing Skyfall is"),
            phone.log,
        )
        assertTrue("nothing is posted, so nothing is held", run.signals.held.isEmpty())
        run.assertFast()
    }

    @Test
    fun writingAPostWithNoTextStopsAtTheEmptyEditor() {
        for (command in listOf("write a post on x", "Write a post on X.", "compose a tweet", "create a new post on X")) {
            val phone = FakePhone(chats).onOpen("X", blank, xHome).onTap("composer_write", xCompose)
            val run = replay(command, phone)
            assertEquals(command, listOf("open X", "tap New post"), phone.log)
            run.assertFast(command)
        }
    }

    @Test
    fun aComposeButtonThatOpensAMenuFirstIsPressedAgain() {
        // One possible X layout: the first press unfolds a menu and the button itself becomes "Post".
        val fab = """  ImageButton #com.twitter.android:id/composer_write click desc="New post" [1104,2450,1304,2650]"""
        val menu = Screens.edited("x_home.tree") { text ->
            text.replace(
                fab,
                """
                |  ImageButton click desc="Go Live" [1124,1850,1284,2010]
                |  ImageButton click desc="Spaces" [1124,2050,1284,2210]
                |  ImageButton click desc="Photos" [1124,2250,1284,2410]
                |  ImageButton #com.twitter.android:id/composer_write click desc="Post" [1104,2450,1304,2650]
                """.trimMargin(),
            )
        }
        val phone = FakePhone(xHome)
            .onTap("composer_write", menu)
            .onTap("composer_write", xCompose)
            .onType("tweet_text") { Screens.typed(xCompose, "tweet_text", it) }
        val run = replay("write a post saying hello", phone)
        assertEquals(listOf("tap New post", "tap Post", "type tweet_text: hello"), phone.log)
        assertTrue("the compose button is not a publish button", run.signals.held.isEmpty())
        run.assertFast()
    }

    @Test
    fun postingIsHeldAndShowsTheWords() {
        val ready = Screens.typed(xCompose, "tweet_text", "hello from Skyfall")
        val run = replay("post it", FakePhone(ready))
        assertEquals(listOf("tap Post"), run.phone.log)
        assertEquals(listOf("Post: “hello from Skyfall”"), run.signals.held)
    }

    @Test
    fun sendOnAFeedDoesNotPressReply() {
        val run = replay("send", FakePhone(xHome))
        assertTrue(run.phone.log.isEmpty())
        assertTrue(run.model.prompts.isEmpty())
    }

    // The five live commands, judged the way the app judges them.

    @Test
    fun theFiveLiveCommandsPassOnThesePhones() {
        val phones = mapOf(
            "open-network" to FakePhone(chats).onOpen("Settings", blank, settings).onTap("Network & internet", settings),
            "clock-world" to FakePhone(chats).onOpen("Clock", blank, blank, clock).onTap("tab_menu_clock", clock),
            "clock-stopwatch" to FakePhone(chats).onOpen("Clock", blank, clock).onTap("tab_menu_stopwatch", clock),
            "x-draft" to FakePhone(chats)
                .onOpen("X", blank, xHome)
                .onTap("composer_write", xCompose)
                .onType("tweet_text") { Screens.typed(xCompose, "tweet_text", it) },
            "screen-qa" to FakePhone(settings),
        )
        assertEquals(StandardEval.commands.map { it.id }.toSet(), phones.keys)
        for (command in StandardEval.commands) {
            val run = replay(command.utterance, phones.getValue(command.id))
            assertTrue("${command.id}: ${run.steps.map { it.detail }}", StandardEval.judge(command.id, run.steps))
            assertTrue("${command.id} asked the model", run.model.prompts.isEmpty())
        }
    }

    @Test
    fun aMultiStepCommandStopsAtTheStepThatFails() {
        val phone = FakePhone(chats).onOpen("Clock", blank, clock)
        val run = replay("open Clock and tap Pomodoro and go back", phone, FakeModel(ready = false))
        assertEquals(listOf("open Clock"), phone.log)
        assertEquals(2, run.steps.size)
        assertFalse(run.steps.last().executed)
    }

    // Screen questions: nothing that is not on the screen may be shown.

    @Test
    fun whatIsOnMyScreenIsAnsweredWordForWordFromTheTree() {
        for (question in listOf("What is on this screen?", "what's on my screen", "describe the screen", "read the screen")) {
            val run = replay(question, FakePhone(settings))
            val answer = run.steps.single().args.getValue("text")
            val titles = settings.nodes.map { it.title }.toSet()
            val items = answer.removePrefix("Settings: ").substringBefore(" (+").split(" · ")
            assertTrue(question, items.size >= 5)
            items.forEach { assertTrue("$question: '$it' is not on the screen", it in titles) }
            run.assertFast(question)
        }
    }

    @Test
    fun anInventedAnswerIsReplacedByWhatTheScreenSays() {
        val model = FakeModel("answer \"Your battery is at 12%\"")
        val run = replay("how much battery is left?", FakePhone(settings), model)
        val step = run.steps.single()
        assertEquals(1, model.prompts.size)
        assertFalse("the invented number was shown", step.args.getValue("text").contains("12"))
        assertTrue(step.args.getValue("text").startsWith("Settings: "))
        assertEquals(Paths.FAST, step.path)
        assertEquals("the model's reply is kept for the log", "answer \"Your battery is at 12%\"", step.raw)
    }

    @Test
    fun aModelAnswersAQuestionByPointingAtTheScreen() {
        val battery = settings.nodes.first { it.title == "Battery" }
        val run = replay("how much battery is left?", FakePhone(settings), FakeModel("read ${battery.id}"))
        val step = run.steps.single()
        assertEquals("Battery 64% - About 19 hr left", step.args.getValue("text"))
        assertEquals("test-model", step.path)
        assertTrue(step.executed)
    }
}
