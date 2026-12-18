package dev.skyfall

import dev.skyfall.core.AndySelect
import dev.skyfall.core.Bounds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndySelectTest {
    @Test
    fun promptMatchesThePublishedTemplate() {
        val elements = listOf(
            AndySelect.Element(1, "FrameLayout", res = "content", bounds = Bounds(0, 0, 100, 100)),
            AndySelect.Element(3, "Button", text = "See all", flags = listOf("click"), depth = 1, bounds = Bounds(78, 50, 100, 100)),
            AndySelect.Element(
                4,
                "ImageView",
                text = "Today, Tab 1 of 3",
                flags = listOf("click", "selected"),
                depth = 1,
                bounds = Bounds(0, 88, 32, 100),
            ),
        )
        val candidates = listOf(
            AndySelect.Candidate("tap", id = 3),
            AndySelect.Candidate("tap", id = 4),
            AndySelect.Candidate("scroll", dir = "down"),
            AndySelect.Candidate("back"),
            AndySelect.Candidate("done"),
            AndySelect.Candidate("handoff"),
        )
        val prompt = AndySelect.render(
            goal = "Open the Clock tab",
            app = "com.google.android.deskclock",
            history = listOf("opened app Clock"),
            elements = elements,
            candidates = candidates,
            previous = elements,
        )
        assertEquals(GOLDEN, prompt)
    }

    @Test
    fun lowConfidenceAndHandoffDoNotAct() {
        val many = List(8) { AndySelect.Candidate("tap", id = it) }
        val unsure = AndySelect.decide(DoubleArray(many.size) { 0.0 }, many)
        assertFalse(unsure.acted)
        assertTrue(unsure.confidence < AndySelect.TAU)

        val candidates = listOf(
            AndySelect.Candidate("tap", id = 1),
            AndySelect.Candidate("handoff"),
        )
        val handed = AndySelect.decide(doubleArrayOf(-40.0, 0.0), candidates)
        assertEquals("handoff", handed.candidate?.op)
        assertFalse(handed.acted)
        assertTrue(handed.confidence >= AndySelect.TAU)

        val tap = AndySelect.decide(doubleArrayOf(0.0, -40.0), candidates)
        assertTrue(tap.acted)
        assertEquals(1, tap.candidate?.id)
    }

    @Test
    fun typeTextComesFromTheCommandNotTheModel() {
        val action = AndySelect.toAction(AndySelect.Candidate("type", id = 2), "how amazing Skyfall is")
        assertEquals("type", action?.tool)
        assertEquals("how amazing Skyfall is", action?.args?.get("text"))
        assertEquals(null, AndySelect.toAction(AndySelect.Candidate("type", id = 2), ""))
    }
}

private val GOLDEN = """
<|im_start|>system
You control an Android phone for the user. Choose the single next action that best advances the user's goal on the current screen.
Reply with exactly one JSON object copied from the allowed actions, and nothing else.
Actions: tap an element, type into a text field (the text itself is filled in later), scroll the screen up/down/left/right, go back, go home, open an app, wait for loading, done when the goal is complete, or handoff to ask the user when you cannot proceed.
Example reply format: {"op":"tap","id":0}<|im_end|>
<|im_start|>user
Goal: Open the Clock tab
Current app: com.google.android.deskclock
Previous actions:
1. opened app Clock
Screen: unchanged since the last action · 3 elements
Screen elements (@x,y = centre, % of screen width,height):
[1] FrameLayout #content @50,50
  [3] Button "See all" @89,75 (click)
  [4] ImageView "Today, Tab 1 of 3" @16,94 (click,selected)
Allowed actions:
{"op":"tap","id":3}
{"op":"tap","id":4}
{"op":"scroll","dir":"down"}
{"op":"back"}
{"op":"done"}
{"op":"handoff"}<|im_end|>
<|im_start|>assistant
<think>

</think>

""".trimIndent() + "\n"
