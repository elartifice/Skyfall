package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.Failure
import dev.skyfall.core.GeminiModel
import dev.skyfall.core.VisionTrace
import dev.skyfall.core.VisionUse
import dev.skyfall.core.LogExport
import dev.skyfall.core.CommandRun
import com.google.gson.JsonParser
import dev.skyfall.core.NoVision
import dev.skyfall.core.Paths
import dev.skyfall.core.RunSignals
import dev.skyfall.core.ScreenHeader
import dev.skyfall.core.ScreenQuestions
import dev.skyfall.core.ScreenSnap
import dev.skyfall.core.UiNode
import dev.skyfall.core.VisionAnswer
import dev.skyfall.core.VisionFallback
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenQuestionsTest {
    private val signals = object : RunSignals {
        var stop = false
        override fun stopped() = stop
        override suspend fun confirm(action: AgentAction) = error("No writes in screen questions")
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
    }
    private val clock = ScreenSnap(
        listOf(
            node(1, "Timer"),
            node(2, "Alarm").copy(selected = true),
            node(3, "Timer"),
            node(4, "Private draft").copy(editable = true),
        ),
        ScreenHeader(app = "Clock"),
    )

    @Test
    fun hiddenWindowsNeverSuggestAVisionKeyOrAttemptCapture() = runBlocking {
        val hidden = ScreenSnap(emptyList(), ScreenHeader(windowUnavailable = true))
        for (vision in listOf(RecordingVision(), NoVision)) {
            val step = ScreenQuestions.answer("read", "What's on my screen?", hidden, 1, vision, signals)
            assertFalse(step.executed)
            assertEquals(Paths.FAST, step.path)
            assertTrue(step.detail.contains("Android"))
            assertFalse(step.detail.contains("key"))
        }
    }

    @Test
    fun spokenOverviewsQuoteActualLabelsAndSkipEditableValues() = runBlocking {
        val vision = RecordingVision()
        for (phrase in listOf(
            "What’s on my screen?", "Whats on the screen", "Describe this screen.",
            "Can you please tell me what is on this screen?", "What do you see?",
            "What do you see on my screen?", "¿Qué hay en la pantalla?", "Qué ves aquí",
        )) {
            assertTrue(phrase, ScreenQuestions.isQuestion(phrase))
            assertFalse(phrase, ScreenQuestions.needsPixels(phrase, clock.nodes))
            val log = ScreenQuestions.answer(phrase, phrase, clock, 1, vision, signals)
            assertEquals(phrase, Paths.FAST, log.path)
            assertEquals("“Alarm”, “Timer”", log.args["text"])
            assertTrue(log.executed)
        }
        val app = ScreenQuestions.answer("What app is this?", "What app is this?", clock, 1, vision, signals)
        assertEquals("Clock", app.args["text"])
        assertEquals(0, vision.calls)
    }

    @Test
    fun actionWordsAboutImagesAndDictationNeverAuthorizeUploads() {
        for (command in listOf(
            "Look for a photo", "Open Photos", "Tap image", "Type what color is the image?",
            "Send photo", "Change display color", "Can you open the menu?", "Do something unusual",
        )) {
            assertFalse(command, ScreenQuestions.isQuestion(command))
            assertFalse(command, ScreenQuestions.needsPixels(command, emptyList()))
        }
        assertFalse(ScreenQuestions.needsPixels("What's the weather?", emptyList()))
    }

    @Test
    fun featureInstructionsDoNotUploadScreensOrTriggerActions() = runBlocking {
        val vision = RecordingVision().apply { navigationAdvice = true }
        for (phrase in listOf(
            "How do I send a photo?", "How do I change screen timeout?", "How to take a screenshot",
            "Can you tell me how to open the menu?", "Show me how to share a picture", "Show me how to open display settings",
            "Where can I adjust the display?", "What should I tap to change the screen color?",
            "¿Cómo se envía una foto?", "¿Cómo puedo cambiar la pantalla?", "Dime cómo subir una imagen",
        )) {
            assertTrue(phrase, ScreenQuestions.isQuestion(phrase))
            assertFalse(phrase, ScreenQuestions.needsPixels(phrase, emptyList()))
            assertNull(ScreenQuestions.navigationAdvice(phrase, phrase, ScreenSnap(listOf(node(1, "Settings"))), 1, vision, signals))
            val step = ScreenQuestions.answer(phrase, phrase, ScreenSnap(emptyList()), 1, vision, signals)
            assertEquals("answer", step.tool)
            assertFalse(step.executed)
        }
        assertEquals(0, vision.calls)
        for (phrase in listOf("How many icons are on the screen?", "How do I look in this photo?", "¿Cómo se ve esta imagen?")) {
            assertTrue(phrase, ScreenQuestions.needsPixels(phrase, clock.nodes))
        }
        assertFalse(ScreenQuestions.isQuestion("type how do I send a photo?"))
    }

    @Test
    fun recognizesAccentedWordBoundariesAcrossRuntimes() {
        assertTrue(ScreenQuestions.isQuestion("¿Qué veo?"))
        assertTrue(ScreenQuestions.needsPixels("¿Qué hay en este menú?", clock.nodes))
        assertTrue(ScreenQuestions.needsPixels("¿Qué iconos hay aquí?", clock.nodes))
        assertFalse(ScreenQuestions.isQuestion("quédame"))
        assertFalse(ScreenQuestions.needsPixels("What is on the menúes?", clock.nodes))
    }

    @Test
    fun generalVisualVocabularyNeverSharesTheCurrentScreen() = runBlocking {
        val vision = RecordingVision().apply { navigationAdvice = true }
        for (phrase in listOf(
            "What color is the sky?", "What colours go with blue?", "What makes a good photo?",
            "What is my screen time?", "Where are my screenshots?", "What is a display?",
            "¿De qué color es el cielo?", "¿Qué color tiene la imagen?", "¿Qué hay en el menú?",
        )) {
            assertTrue(phrase, ScreenQuestions.isQuestion(phrase))
            assertFalse(phrase, ScreenQuestions.needsPixels(phrase, emptyList()))
            val step = ScreenQuestions.answer(phrase, phrase, ScreenSnap(emptyList()), 1, vision, signals)
            assertFalse(phrase, step.executed)
        }
        assertEquals(0, vision.calls)
    }

    @Test
    fun visualQuestionUsesOnlyOneRequestAndNeverSendsTheTree() = runBlocking {
        val vision = RecordingVision()
        for (phrase in listOf(
            "What color is that icon?", "Which dish is cheapest on this menu?",
            "What does this photo show?", "¿Qué color tiene esta imagen?",
        )) {
            assertTrue(phrase, ScreenQuestions.needsPixels(phrase, clock.nodes))
            val log = ScreenQuestions.answer(phrase, phrase, clock, 1, vision, signals)
            assertTrue(log.executed)
            assertEquals("answer", log.tool)
            assertEquals(Paths.VLM, log.path)
            assertEquals(phrase, vision.lastQuestion)
            assertEquals("", vision.lastTree)
        }
        assertEquals(4, vision.calls)
    }

    @Test
    fun thinScreenWithoutKeyQuotesAvailableTextAndPixelsNeedAKey() = runBlocking {
        val thin = ScreenSnap(listOf(node(1, "Clock")))
        val overview = "What's on this screen?"
        assertTrue(ScreenQuestions.needsPixels(overview, thin.nodes))
        val log = ScreenQuestions.answer(overview, overview, thin, 2, NoVision, signals)
        assertTrue(log.executed)
        assertEquals("“Clock”", log.args["text"])
        val visual = "What color is that button?"
        val failed = ScreenQuestions.answer(visual, visual, thin, 2, NoVision, signals)
        assertFalse(failed.executed)
        assertTrue(failed.detail.contains("Settings"))
    }

    @Test
    fun navigationRequiresSeparateOptInAndGivesOnlyLocalLabelAsAHint() = runBlocking {
        val vision = RecordingVision()
        val screen = ScreenSnap(listOf(node(1, "World clock"), node(2, "Alarm")))
        val phrase = "Find another time zone"
        suspend fun advice() = ScreenQuestions.navigationAdvice(phrase, phrase, screen, 2, vision, signals)
        assertNull(advice())
        assertEquals(0, vision.calls)
        vision.navigationAdvice = true
        vision.reply = { VisionAnswer("\"WORLD CLOCK\"", 187) }
        val step = requireNotNull(advice())
        assertEquals(1, vision.calls)
        assertTrue(vision.lastQuestion.contains(phrase))
        assertEquals("", vision.lastTree)
        assertEquals(Paths.VLM, step.path)
        assertEquals("answer", step.tool)
        assertTrue(step.executed && step.pass)
        assertEquals(mapOf("text" to "Try “World clock”. No tap made."), step.args)
    }

    @Test
    fun navigationSkipsWritesEditorsOurAppAndStoppedSessions() = runBlocking {
        val vision = RecordingVision().apply { navigationAdvice = true }
        val screen = ScreenSnap(listOf(node(1, "Alarm")))
        suspend fun advice(command: String, snap: ScreenSnap = screen, clause: String = command) =
            ScreenQuestions.navigationAdvice(command, clause, snap, 1, vision, signals)
        for (command in listOf(
            "type hello", "open a chat", "open settings and delete account", "tap send", "pay", "click purchase",
            "find my password", "open post", "find my card", "change the alarm", "toggle the switch",
        )) assertNull(command, advice(command))
        assertNull(advice("open calendar then type hello", clause = "open calendar"))
        assertNull(advice("open calendar", clock))
        assertNull(advice("open calendar", screen.copy(header = ScreenHeader(keyboard = true))))
        assertNull(advice("open calendar", screen.copy(header = ScreenHeader(packageName = "dev.skyfall"))))
        assertNull(advice("open calendar", ScreenSnap(listOf(node(1, "Settings").copy(packageName = "dev.skyfall")))))
        assertNull(advice("open calendar", ScreenSnap(listOf(node(1, "Send")))))
        signals.stop = true
        assertNull(advice("open calendar"))
        assertEquals(0, vision.calls)
    }

    @Test
    fun navigationRejectsProviderCommandsUnsafeMissingOrAmbiguousLabels() = runBlocking {
        val vision = RecordingVision().apply { navigationAdvice = true }
        val screen = ScreenSnap(
            listOf(
                node(1, "Alarm"), node(2, "Delete"), node(3, "Timer"), node(4, "Timer"),
                node(5, "Start").copy(enabled = false), node(6, "Network").copy(role = "switch"),
                node(7, "Next").copy(resourceId = "send_button"),
            ),
        )
        val phrase = "Find the stopwatch"
        suspend fun advice() = requireNotNull(ScreenQuestions.navigationAdvice(phrase, phrase, screen, 1, vision, signals))
        for (reply in listOf("Delete", "Timer", "Start", "Network", "Next", "Missing", "NONE", "tap 1", "Alarm then Send")) {
            vision.reply = { VisionAnswer(reply, 5) }
            val log = advice()
            assertFalse(log.executed)
            assertTrue(log.args.isEmpty())
            assertFalse(log.detail.contains(reply))
        }
        vision.reply = { signals.stop = true; VisionAnswer("Alarm", 22) }
        assertEquals("stopped", advice().detail)
    }

    @Test
    fun cancellationFailureAndEchoCannotCountAsAnswers() = runBlocking {
        val phrase = "What color is that icon?"
        val vision = RecordingVision()
        suspend fun ask() = ScreenQuestions.answer(phrase, phrase, clock, 1, vision, signals)
        signals.stop = true
        assertEquals("stopped", ask().detail)
        assertEquals(0, vision.calls)
        signals.stop = false
        vision.reply = { VisionAnswer(phrase, 100) }
        assertFalse(ask().pass)
        vision.reply = { error("sensitive exception") }
        val error = ask()
        assertFalse(error.executed)
        assertFalse(error.detail.contains("sensitive"))
        vision.reply = { signals.stop = true; VisionAnswer("Blue", 100) }
        assertEquals("stopped", ask().detail)
    }

    @Test
    fun diagnosticsSeparateCaptureProviderAndUnverifiedHintsWithoutExportingScreenData() = runBlocking {
        val vision = RecordingVision().apply { navigationAdvice = true }
        val privateText = "SensitiveTestData"
        val phrase = "What color is that icon?"
        suspend fun ask() = ScreenQuestions.answer(phrase, phrase, clock, 1, vision, signals)
        vision.reply = { VisionAnswer("", 171, privateText, Failure.SCREENSHOT_UNAVAILABLE) }
        val capture = ask()
        vision.reply = {
            VisionAnswer("", 171, privateText, Failure.ACCESS_DENIED, VisionTrace(true, GeminiModel.default, 403))
        }
        val denied = ask()
        val command = "Find another time zone"
        vision.reply = { VisionAnswer(privateText, 171, trace = VisionTrace(true, null, 200)) }
        val hint = requireNotNull(ScreenQuestions.navigationAdvice(
            command, command, ScreenSnap(listOf(node(1, "Clock"))), 1, vision, signals,
        ))
        assertEquals(VisionUse.NAVIGATION_HINT, hint.visionUse)
        val run = CommandRun(privateText, privateText, listOf(capture, denied, hint), false, 1L)
        val text = LogExport.toJson(listOf(run), emptyList(), "CPU")
        for (sensitive in listOf(privateText, command, phrase, "Clock")) assertFalse(text.contains(sensitive))
        val root = JsonParser.parseString(text).asJsonObject
        assertEquals("skyfall-diagnostics-4", root["schema"].asString)
        val steps = root["commands"].asJsonArray[0].asJsonObject["steps"].asJsonArray.map { it.asJsonObject }
        assertEquals("SCREENSHOT_UNAVAILABLE", steps[0]["reason"].asString)
        assertFalse(steps[0].has("httpStatus") || steps[0].has("provider"))
        assertEquals("SCREEN_QUESTION", steps[1]["visionUse"].asString)
        assertEquals("ACCESS_DENIED", steps[1]["reason"].asString)
        assertEquals("gemini-3.5-flash-lite", steps[1]["model"].asString)
        assertEquals(403, steps[1]["httpStatus"].asInt)
        assertEquals("UNVERIFIED_HINT", steps[2]["reason"].asString)
        assertEquals("NAVIGATION_HINT", steps[2]["visionUse"].asString)
        assertEquals("custom", steps[2]["model"].asString)
        assertEquals(200, steps[2]["httpStatus"].asInt)
    }

    private fun node(id: Int, label: String) = UiNode(id, "Button", label, "", true, false, false)

    private class RecordingVision : VisionFallback {
        override val configured = true
        override var navigationAdvice = false
        var calls = 0
        var lastQuestion = ""
        var lastTree = ""
        var reply: () -> VisionAnswer = { VisionAnswer("Blue", 100) }
        override suspend fun ask(question: String, uiTree: String): VisionAnswer {
            calls++
            lastQuestion = question
            lastTree = uiTree
            return reply()
        }
    }
}
