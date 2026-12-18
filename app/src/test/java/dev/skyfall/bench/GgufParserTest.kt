package dev.skyfall.bench

import dev.skyfall.core.AgentAction
import dev.skyfall.core.SelectorBenchmark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GgufParserTest {
    private val clock = SelectorBenchmark.cases.first().input
    private val click = """<tool_call>{"action_type":"click","coordinate":[500,411]}</tool_call>"""

    @Test fun oneTaggedActionHitsOnlyTheMatchingControl() {
        assertTrue(Rows.image(clock).startsWith("data:image/png;base64,"))
        assertEquals(AgentAction.Tap(3), Rows.parse("<think>...</think><summary>Clock</summary>\n$click", clock).action)
        assertEquals(AgentAction.Back, Rows.parse("""<tool_call>{"action_type":"navigate_back"}</tool_call>""", clock).action)
        for (invalid in listOf(click + click, click + "and another thing", click.replace("500", "1001"),
            click.replace("411", "10"), click.replace("500", "5"), click.replace("click", "long_press"),
            "<tool_call>{bad}</tool_call>")) {
            assertNull(Rows.parse(invalid, clock).action)
        }
    }

    @Test fun owlRequiresItsMobileUseEnvelopeAndMapsFingerMotionToScrollDirection() {
        fun tool(args: String) = """<tool_call>{"name":"mobile_use","arguments":{$args}}</tool_call>"""
        val tap = tool(""""action":"click","coordinate":[500,411]""")
        assertEquals(AgentAction.Tap(3), Rows.parse(tap, clock, owl = true).action)
        assertNull(Rows.parse(tap, clock).action)
        assertNull(Rows.parse(tap.replace("mobile_use", "other"), clock, owl = true).action)
        val swipe = tool(""""action":"swipe","coordinate":[500,810],"coordinate2":[500,200]""")
        assertEquals(AgentAction.Scroll("down"), Rows.parse(swipe, SelectorBenchmark.cases.last().input, owl = true).action)
    }

    @Test fun neverAcceptTextOutsideTheCommandOrTapSend() {
        val thread = SelectorBenchmark.cases[6].input
        val type = """<tool_call>{"action_type":"input_text","text":"how are you"}</tool_call>"""
        assertEquals(AgentAction.Type(3, "how are you"), Rows.parse(type, thread).action)
        assertNull(Rows.parse(type.replace("how are you", "different"), thread).action)
        assertNull(Rows.parse(click.replace("411", "520"), thread).action)
    }
}
