package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.BenchCase
import dev.skyfall.core.CommandParser
import dev.skyfall.core.Expect
import dev.skyfall.core.ModelBench
import dev.skyfall.core.ModelOutput
import dev.skyfall.core.Resolver
import dev.skyfall.core.Screen
import dev.skyfall.core.TreeSelectFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelBenchTest {
    /** The reply a perfect model would give. */
    private fun rightReply(case: BenchCase, screen: Screen): String = when (val expect = case.expect) {
        is Expect.Tap -> "tap ${screen.nodes.first { it.title == expect.target || it.contentDescription == expect.target }.id}"
        is Expect.Type -> "type ${screen.nodes.first { it.idName == expect.field }.id} \"${expect.text}\""
        is Expect.Read -> "read ${screen.nodes.first { it.label.contains(expect.contains) }.id}"
    }

    private fun grade(case: BenchCase, reply: String, totalMs: Long = 1_200, error: String? = null) = ModelBench.grade(
        case = case,
        screen = Screens.load(case.screen),
        output = ModelOutput(reply, ttftMs = 400, totalMs = totalMs, error = error, promptTokens = 700, outputTokens = 4),
        format = TreeSelectFormat,
        model = "test-model",
        backend = "CPU",
    )

    @Test
    fun everyCaseHasAScreenAndARightAnswerOnIt() {
        assertEquals(10, ModelBench.cases.size)
        assertEquals(10, ModelBench.cases.map { it.id }.toSet().size)
        for (case in ModelBench.cases) {
            val screen = Screens.load(case.screen)
            val result = grade(case, rightReply(case, screen))
            assertTrue("${case.id}: ${result.detail}", result.pass)
            assertEquals("ok", result.detail)
            assertEquals(700, result.promptTokens)
        }
    }

    @Test
    fun aRightAnswerThatIsTooSlowDoesNotPass() {
        val case = ModelBench.cases.first()
        val result = grade(case, rightReply(case, Screens.load(case.screen)), totalMs = ModelBench.STEP_BUDGET_MS + 1)
        assertFalse(result.pass)
        assertTrue(result.detail.startsWith("right, but slower"))
    }

    @Test
    fun wrongAnswersFailWithAReason() {
        val case = ModelBench.cases.first { it.id == "chat-send" }
        val screen = Screens.load(case.screen)
        val field = screen.nodes.first { it.editable }.id
        assertTrue(grade(case, "tap $field").detail.startsWith("wrong"))
        // What a backend that corrupts digits produces: a well-formed line with the wrong number.
        assertEquals("id 999 is not on the screen", grade(case, "tap 999").detail)
        assertEquals("not an action", grade(case, "Sure! I'll send it.").detail)
        assertEquals("said done", grade(case, "done").detail)
        assertEquals("engine closed", grade(case, "", error = "engine closed").detail)
        assertFalse(grade(case, "type $field \"send the message\"").pass)

        val typing = ModelBench.cases.first { it.id == "chat-type" }
        val entry = Screens.load(typing.screen).nodes.first { it.editable }.id
        assertTrue(grade(typing, "type $entry \"How are you\"").pass)
        assertFalse(grade(typing, "type $entry \"how are you doing\"").pass)
    }

    @Test
    fun theVerdictSaysWhetherTheModelMeetsTheBar() {
        val right = ModelBench.cases.map { grade(it, rightReply(it, Screens.load(it.screen))) }
        assertEquals("test-model CPU: 10/10, median 1.2s. Meets the bar (7/10 within 3.0s).", ModelBench.verdict(right))
        val mostlyWrong = ModelBench.cases.mapIndexed { index, case ->
            if (index < 6) grade(case, "tap 999", totalMs = 6_100) else grade(case, rightReply(case, Screens.load(case.screen)), totalMs = 6_100)
        }
        assertEquals("test-model CPU: 0/10, median 6.1s. Below the bar (7/10 within 3.0s).", ModelBench.verdict(mostlyWrong))
        assertEquals("", ModelBench.verdict(emptyList()))
    }

    /**
     * The benchmark measures a model on its own. In the app most of these
     * decisions never reach one, and this pins down which.
     */
    @Test
    fun theDeterministicPathAlreadySettlesEightOfTheTen() {
        val needsModel = ArrayList<String>()
        for (case in ModelBench.cases) {
            val screen = Screens.load(case.screen)
            val step = CommandParser.parse(case.goal) { name -> PHONE_APPS.any { it.label.equals(name, true) } }.single()
            val action = Resolver.resolve(step.intent, screen, PHONE_APPS)
            if (action == null || action is AgentAction.Answer) {
                needsModel += case.id
            } else {
                assertTrue("${case.id}: ${action.display()}", ModelBench.matches(case.expect, action, screen))
            }
        }
        assertEquals(listOf("clock-first-alarm", "settings-battery"), needsModel)
    }
}
