package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.ToolCallParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallParserTest {
    @Test
    fun parsesCanonicalToolJson() {
        val outcome = ToolCallParser.parse("""{"name":"tap","arguments":{"nodeId":3}}""")
        assertTrue(outcome.jsonValid)
        assertEquals("tap", outcome.calls.single().name)
        assertEquals("3", outcome.calls.single().arguments["nodeId"])
        assertEquals(AgentAction.Tap(3), ToolCallParser.toAction(outcome.calls.single()))
    }

    @Test
    fun parsesFencedFlatAndStringArguments() {
        val fenced = ToolCallParser.parse(
            """
            ```json
            {"name":"scroll","arguments":{"direction":"Down"}}
            ```
            """.trimIndent(),
        )
        assertEquals("down", fenced.calls.single().arguments["direction"])

        val flat = ToolCallParser.parse("""{"name":"tap","nodeId":3}""")
        assertEquals(AgentAction.Tap(3), ToolCallParser.toAction(flat.calls.single()))
        val named = ToolCallParser.parse("""{"tool":"openApp","arguments":{"name":"Maps"}}""")
        assertEquals("Maps", named.calls.single().arguments["name"])

        val encoded = ToolCallParser.parse(
            """{"function":{"name":"type","arguments":"{\"nodeId\":2,\"text\":\"hello\"}"}}""",
        )
        assertEquals(AgentAction.Type(2, "hello"), ToolCallParser.toAction(encoded.calls.single()))
    }

    @Test
    fun parsesOpenAiToolCalls() {
        val raw = """
            {"tool_calls":[{"function":{"name":"answer","arguments":{"text":"pong"}}}]}
        """.trimIndent()
        val outcome = ToolCallParser.parse(raw)
        assertTrue(outcome.jsonValid)
        assertEquals(AgentAction.Answer("pong"), ToolCallParser.toAction(outcome.calls.single()))
    }

    @Test
    fun acceptsBackAndIntegerLookingNumbers() {
        assertEquals(AgentAction.Back, ToolCallParser.toAction(ToolCallParser.parse("""{"name":"back"}""").calls.single()))
        val decimal = ToolCallParser.parse("""{"name":"tap","arguments":{"nodeId":3.0}}""")
        assertEquals("3", decimal.calls.single().arguments["nodeId"])
        val quoted = ToolCallParser.validate("tap", mapOf("nodeId" to "3"))
        assertEquals("3", quoted?.arguments?.get("nodeId"))
    }

    @Test
    fun parsesGemmaMarkupSnakeCaseAndQuoteTokens() {
        val markup = """<|tool_call>call:tap{nodeId:<|"|>3<|"|>}<tool_call|>"""
        assertEquals(AgentAction.Tap(3), ToolCallParser.toAction(ToolCallParser.parse(markup).calls.single()))

        val snake = ToolCallParser.parse("""{"name":"open_app","arguments":{"name":"Clock"}}""")
        assertEquals(AgentAction.OpenApp("Clock"), ToolCallParser.toAction(snake.calls.single()))
        val node = ToolCallParser.parse("""{"name":"tap","arguments":{"node_id":2}}""")
        assertEquals(AgentAction.Tap(2), ToolCallParser.toAction(node.calls.single()))

        val scroll = ToolCallParser.parse("call:scroll{direction:down}")
        assertEquals("down", scroll.calls.single().arguments["direction"])
        val back = ToolCallParser.parse("call:back{}")
        assertEquals(AgentAction.Back, ToolCallParser.toAction(back.calls.single()))
        val answer = ToolCallParser.parse("""call:answer{text:"A clock with an Alarm tab"}""")
        assertEquals("A clock with an Alarm tab", answer.calls.single().arguments["text"])
    }

    @Test
    fun rejectsBrokenJsonExtraArgsAndBadValues() {
        val broken = ToolCallParser.parse("""{"name":"tap","arguments":{"nodeId":3.}}""")
        assertFalse(broken.syntaxOk)
        assertFalse(broken.jsonValid)
        assertTrue(broken.calls.isEmpty())

        val extra = ToolCallParser.parse("""{"name":"tap","arguments":{"nodeId":3,"extra":1}}""")
        assertTrue(extra.syntaxOk)
        assertFalse(extra.jsonValid)
        assertEquals("schema", extra.error)

        assertNull(ToolCallParser.validate("scroll", mapOf("direction" to "left")))
        assertNull(ToolCallParser.validate("tap", mapOf("nodeId" to 3.5)))
        assertNull(ToolCallParser.validate("dance", emptyMap()))
        assertNull(ToolCallParser.validate("answer", mapOf("text" to "  ")))
        assertNull(ToolCallParser.validate("back", mapOf("x" to 1)))
    }
}
