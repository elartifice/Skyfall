package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.LogExport
import dev.skyfall.core.CommandRun
import dev.skyfall.core.Paths
import dev.skyfall.core.VisionAnswer
import dev.skyfall.core.VisionFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What happens when the deterministic path has no answer and a model is asked. */
class AgentTest {
    private val clock = Screens.load("clock_alarms.tree")
    private val chat = Screens.load("whatsapp_chat.tree")
    private val draft = Screens.load("whatsapp_chat_draft.tree")
    private val settings = Screens.load("settings_home.tree")

    private fun id(name: String, screen: dev.skyfall.core.Screen = chat): Int =
        screen.nodes.first { it.title == name || it.idName == name }.id

    @Test
    fun aCommandTheParserDoesNotKnowGoesToTheModelWithTheScreen() {
        val model = FakeModel("tap ${id("More options")}", "done")
        val run = replay("mute this conversation", FakePhone(chat), model)
        assertEquals(listOf("tap More options"), run.phone.log)
        val step = run.steps.single()
        assertEquals("test-model", step.path)
        assertTrue(step.executed && step.pass)
        assertEquals(2_400, step.totalMs)
        assertEquals(900, step.ttftMs)
        assertEquals("tap ${id("More options")}", step.raw)
        assertTrue(model.prompts[0].user.endsWith("goal: mute this conversation"))
        assertTrue(model.prompts[0].user.contains("button \"More options\""))
        assertTrue(model.prompts[1].user.endsWith("already done: Tap More options"))
        assertEquals(model.prompts[0].system, model.prompts[1].system)
    }

    @Test
    fun anUnknownCommandGetsAFewActionsAndThenStops() {
        val more = id("More options")
        val model = FakeModel("tap $more", "tap $more", "tap $more", "tap $more")
        val run = replay("mute this conversation", FakePhone(chat), model)
        assertEquals(SkyfallAgent.MAX_MODEL_ACTIONS, run.steps.size)
        assertEquals(SkyfallAgent.MAX_MODEL_ACTIONS, model.prompts.size)
    }

    @Test
    fun aNamedTargetThatIsMissingGetsOneModelAction() {
        val model = FakeModel("tap ${id("Add alarm", clock)}", "tap 1")
        val run = replay("tap new alarm", FakePhone(clock), model)
        assertEquals(listOf("tap Add alarm"), run.phone.log)
        assertEquals(1, model.prompts.size)
    }

    @Test
    fun anIdThatIsNotOnTheScreenIsRefusedAndLogged() {
        val run = replay("mute this conversation", FakePhone(chat), FakeModel("tap 999"))
        val step = run.steps.single()
        assertTrue(run.phone.log.isEmpty())
        assertFalse(step.executed)
        assertTrue(step.detail, step.detail.contains("999"))
        assertEquals("tap 999", step.raw)
        assertEquals("the screen is kept so the failure can become a fixture", "WhatsApp", step.screen?.appLabel)
    }

    @Test
    fun aModelMayOnlyTypeWordsTheUserSaid() {
        val field = id("entry")
        val invented = replay("tell him I'm running late", FakePhone(chat), FakeModel("type $field \"Sorry, I can't make it today\""))
        assertTrue(invented.phone.log.isEmpty())
        assertTrue(invented.steps.single().detail.startsWith("typed words that were not said"))

        val said = replay("tell him I'm running late", FakePhone(chat), FakeModel("type $field \"I'm running late\"", "done"))
        assertEquals(listOf("type entry: I'm running late"), said.phone.log)
    }

    @Test
    fun whenTheModelOnlyHasToFindTheFieldTheWordsStayExact() {
        // Two fields and neither has focus, so the deterministic path will not guess.
        val twoFields = Screens.edited("x_compose.tree") { text ->
            text.replace("click edit focused \"What’s happening?\"", "click edit \"What’s happening?\"")
                .replace("  Button #com.twitter.android:id/reply_context", "  EditText #com.twitter.android:id/alt_text click edit \"Add a description\" [200,950,1304,1100]\n  Button #com.twitter.android:id/reply_context")
        }
        val field = twoFields.nodes.first { it.idName == "tweet_text" }.id
        val phone = FakePhone(Screens.load("x_home.tree")).onTap("composer_write", twoFields)
        val run = replay("write a post saying Hello, World! It works.", phone, FakeModel("type $field \"hello world it works\""))
        assertEquals(listOf("tap New post", "type tweet_text: Hello, World! It works."), phone.log)
        assertEquals("test-model", run.steps.last().path)
    }

    @Test
    fun anAnswerIsNotAnAction() {
        val run = replay("tap new alarm", FakePhone(clock), FakeModel("read 1"))
        assertTrue(run.phone.log.isEmpty())
        assertTrue(run.steps.single().detail.startsWith("answered instead of acting"))
    }

    @Test
    fun aModelThatPressesSendIsHeldLikeAnyoneElse() {
        val signals = FakeSignals(allow = false)
        val run = replay("get this message to him", FakePhone(draft), FakeModel("tap ${id("send", draft)}"), signals)
        assertEquals(listOf("Send: “how are you”"), signals.held)
        assertTrue(run.phone.log.isEmpty())
        assertEquals("cancelled", run.steps.single().detail)
    }

    @Test
    fun withNoModelACommandFailsPlainlyAndAQuestionStillGetsTheScreen() {
        val missing = FakeModel(ready = false)
        val command = replay("mute this conversation", FakePhone(chat), missing)
        assertEquals("model not ready", command.steps.single().detail)
        assertFalse(command.steps.single().executed)

        val question = replay("how much battery is left?", FakePhone(settings), missing)
        assertTrue(question.steps.single().executed)
        assertTrue(question.steps.single().args.getValue("text").contains("Battery"))
        assertTrue(missing.prompts.isEmpty())
    }

    @Test
    fun aModelErrorIsAFailedStepNotACrash() {
        val run = replay("mute this conversation", FakePhone(chat), FakeModel())
        assertFalse(run.steps.single().executed)
        assertTrue(run.steps.single().detail.contains("no reply scripted"))
    }

    @Test
    fun aQuestionAboutLooksGoesToTheVisionModelWhenThereIsOne() {
        val vision = object : VisionFallback {
            override val configured = true
            override suspend fun ask(question: String, uiTree: String) = VisionAnswer("The header is dark green.", 1_800)
        }
        val run = replay("what colour is the header?", FakePhone(chat), vision = vision)
        assertEquals(Paths.VLM, run.steps.single().path)
        assertEquals("The header is dark green.", run.steps.single().args.getValue("text"))
        assertTrue(run.model.prompts.isEmpty())
    }

    @Test
    fun stopEndsTheRunBeforeTheNextStep() {
        val signals = FakeSignals()
        signals.stop = true
        val run = replay("open Clock and open stopwatch", FakePhone(chat), signals = signals)
        assertTrue(run.steps.isEmpty())
        assertTrue(run.phone.log.isEmpty())
    }

    @Test
    fun waitingForAnAppIsNotCountedAsTheStepsOwnTime() {
        val phone = FakePhone(chat).onOpen("Clock", dev.skyfall.core.Screen.EMPTY, dev.skyfall.core.Screen.EMPTY, clock)
        val run = replay("open Clock and open stopwatch", phone)
        assertEquals(listOf("open Clock", "tap Stopwatch"), phone.log)
        run.assertFast()
        assertTrue("the agent looked again instead of acting on a blank screen", phone.looks >= 4)
    }

    @Test
    fun theExportedLogNamesTheScreenOfAFailedStep() {
        val failed = replay("mute this conversation", FakePhone(chat), FakeModel("tap 999")).steps
        val passed = replay("back", FakePhone(chat)).steps.map { it.copy(screen = null) }
        val runs = listOf(
            CommandRun("adhoc", "mute this conversation", failed, null, 1),
            CommandRun("adhoc", "back", passed, null, 2),
        )
        val json = LogExport.toJson(runs, emptyList(), "CPU · test-model")
        assertTrue(json.contains("\"screenFile\": \"run1-step1.tree\""))
        assertTrue(json.contains("\"modelOutput\": \"tap 999\""))
        assertTrue(json.contains("\"waitMs\""))
        assertEquals(1, Regex("\"screenFile\": \"").findAll(json).count())
        assertNull(passed.single().screen)
    }
}
