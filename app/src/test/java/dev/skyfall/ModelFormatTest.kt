package dev.skyfall

import dev.skyfall.core.AgentAction
import dev.skyfall.core.Decision
import dev.skyfall.core.Grounding
import dev.skyfall.core.ModelBench
import dev.skyfall.core.PointActionFormat
import dev.skyfall.core.RawNode
import dev.skyfall.core.Screen
import dev.skyfall.core.StepRequest
import dev.skyfall.core.TreeSelectFormat
import dev.skyfall.core.UiTreeCompactor
import dev.skyfall.core.WriteActionSafeguard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFormatTest {
    private val chats = Screens.load("whatsapp_chats.tree")
    private val chat = Screens.load("whatsapp_chat.tree")
    private val draft = Screens.load("whatsapp_chat_draft.tree")
    private val clock = Screens.load("clock_alarms.tree")

    private fun act(decision: Decision): AgentAction = (decision as Decision.Act).action

    // The numbered-list format.

    @Test
    fun theScreenIsShownAsNamedNumberedLines() {
        val prompt = TreeSelectFormat.prompt(StepRequest("open Marc's chat", chats))
        val lines = prompt.user.lines()
        assertEquals("app: WhatsApp", lines.first())
        assertEquals("goal: open Marc's chat", lines.last())
        val marc = chats.nodes.first { it.title == "Marc" }
        assertTrue(prompt.user, lines.contains("[${marc.id}] item \"Marc\" — 12:41, Yes! 10 at the usual place"))
        assertTrue(lines.any { it.endsWith("button \"New chat\"") })
        assertTrue(lines.any { it == "[${chats.nodes.first { n -> n.title == "Chats" }.id}] item \"Chats\" {selected}" })
        // A profile photo is clickable and has no name. It would be a line that says nothing.
        val photos = chats.nodes.filter { it.idName == "contact_photo" }
        assertEquals(5, photos.size)
        photos.forEach { photo -> assertFalse(lines.any { it.startsWith("[${photo.id}] ") }) }
        assertNull(prompt.image)
        assertFalse(TreeSelectFormat.wantsScreenshot)
    }

    @Test
    fun stateAndHistoryReachTheModel() {
        val prompt = TreeSelectFormat.prompt(StepRequest("send it", chat, listOf("Type “hi”", "Tap Emoji")))
        assertTrue(prompt.user.startsWith("app: WhatsApp · keyboard up\n"))
        assertTrue(prompt.user, prompt.user.contains("field \"Message\" {focused}"))
        assertTrue(prompt.user.endsWith("goal: send it\nalready done: Type “hi”; Tap Emoji"))
        // The example in the README.
        val readme = TreeSelectFormat.prompt(StepRequest("send it", draft)).user.lines()
        assertEquals(listOf("app: WhatsApp · keyboard up", "[1] button \"Navigate up\"", "[2] item \"Marc\" — online"), readme.take(3))
        assertEquals(
            listOf("[13] field \"how are you\" {focused}", "[14] button \"Attach\"", "[15] button \"Send\"", "goal: send it"),
            readme.takeLast(4),
        )
        val alarm = TreeSelectFormat.prompt(StepRequest("x", clock)).user
        assertTrue(alarm, alarm.contains("switch \"7:30 AM alarm\" {on}"))
        assertTrue(alarm, alarm.contains("switch \"9:00 AM alarm\" {off}"))
        assertTrue(alarm, alarm.contains("item \"Alarm\" {selected}"))
    }

    @Test
    fun theGrammarOnlyAllowsIdsThatWereShown() {
        val grammar = Regex(TreeSelectFormat.grammar(draft))
        val send = draft.nodes.first { it.idName == "send" }.id
        val field = draft.nodes.first { it.editable }.id
        assertTrue(grammar.matches("tap $send"))
        assertTrue(grammar.matches("type $field \"how are you\""))
        assertTrue(grammar.matches("read $field $send"))
        assertTrue(grammar.matches("scroll down"))
        assertTrue(grammar.matches("back"))
        assertTrue(grammar.matches("open \"Clock\""))
        assertTrue(grammar.matches("done"))
        assertFalse(grammar.matches("tap 999"))
        assertFalse(grammar.matches("tap"))
        assertFalse(grammar.matches("I will tap $send"))
        assertFalse(grammar.matches("tap $send\ntap $send"))
        val unnamed = chats.nodes.first { it.idName == "contact_photo" }.id
        assertFalse(Regex(TreeSelectFormat.grammar(chats)).matches("tap $unnamed"))
    }

    @Test
    fun aLongScreenIsCutToItsControlsNotToItsTop() {
        fun raw(className: String, text: String = "", clickable: Boolean = false, editable: Boolean = false, id: String = "", children: List<RawNode> = emptyList()) =
            RawNode(className = className, text = text, contentDescription = "", clickable = clickable, editable = editable, scrollable = false, viewId = id, children = children)
        val messages = (1..120).map { raw("TextView", "message number $it") }
        val root = raw("FrameLayout", children = messages + raw("EditText", "Message", clickable = true, editable = true, id = "app:id/entry") + raw("Button", "Send", clickable = true, id = "app:id/send"))
        val nodes = UiTreeCompactor.compact(root)
        assertEquals("the deterministic path sees everything", 122, nodes.size)
        val screen = Screen(nodes, appLabel = "Chat")
        val prompt = UiTreeCompactor.serialize(screen)
        assertEquals(1 + UiTreeCompactor.PROMPT_MAX_NODES, prompt.lines().size)
        assertTrue(prompt.contains("[121] field \"Message\""))
        assertTrue(prompt.contains("[122] button \"Send\""))
        val grammar = Regex(TreeSelectFormat.grammar(screen))
        assertTrue(grammar.matches("tap 122"))
        assertFalse("an id that was cut from the prompt cannot be chosen", grammar.matches("tap 100"))
    }

    @Test
    fun repliesAreReadStrictlyAboutMeaningAndLooselyAboutPunctuation() {
        val field = chat.nodes.first { it.editable }.id
        val back = chat.nodes.first { it.contentDescription == "Navigate up" }.id
        assertEquals(AgentAction.Tap(back), act(TreeSelectFormat.parse("tap $back", chat)))
        assertEquals(AgentAction.Tap(back), act(TreeSelectFormat.parse("Tap [$back].\n", chat)))
        assertEquals(AgentAction.Tap(back), act(TreeSelectFormat.parse("```\ntap $back\n```", chat)))
        assertEquals(AgentAction.Type(field, "how are you"), act(TreeSelectFormat.parse("type $field \"how are you\"", chat)))
        assertEquals(AgentAction.Scroll("down"), act(TreeSelectFormat.parse("scroll down", chat)))
        assertEquals(AgentAction.Back, act(TreeSelectFormat.parse("back", chat)))
        assertEquals(AgentAction.OpenApp("Clock"), act(TreeSelectFormat.parse("open \"Clock\"", chat)))
        assertEquals(Decision.Done, TreeSelectFormat.parse("done", chat))
    }

    @Test
    fun readBuildsTheAnswerFromTheScreenItself() {
        val first = clock.nodes.first { it.title == "7:30 AM" }
        val answer = act(TreeSelectFormat.parse("read ${first.id}", clock)) as AgentAction.Answer
        assertEquals("7:30 AM Mon, Tue, Wed, Thu, Fri", answer.text)
        assertTrue(Grounding.unsupported(answer.text, clock).isEmpty())
    }

    @Test
    fun repliesThatCannotBeActedOnAreInvalid() {
        val field = chat.nodes.first { it.editable }.id
        val back = chat.nodes.first { it.contentDescription == "Navigate up" }.id
        val bad = listOf(
            "tap 999", "type $back \"hi\"", "read 999", "", "   ", "I think you should tap the button", "tap", "type $field", "open \"\"",
            // Cut off by the token limit, in the middle of the message.
            "type $field \"how are yo",
        )
        for (reply in bad) {
            assertTrue("'$reply'", TreeSelectFormat.parse(reply, chat) is Decision.Invalid)
        }
    }

    @Test
    fun theExamplesDoNotGiveAwayTheBenchmark() {
        val benchApps = ModelBench.cases.map { Screens.load(it.screen).appLabel }.toSet()
        for (shot in TreeSelectFormat.shots) {
            val app = shot.user.lines().first().removePrefix("app: ").substringBefore(" ·")
            assertFalse("the $app example is also a benchmark screen", app in benchApps)
            assertNotNull(Regex("""^(tap \d+|type \d+ ".+"|read \d+|open ".+")$""").matchEntire(shot.model))
        }
    }

    @Test
    fun aPromptFitsTheContextWithRoomToAnswer() {
        // Counted in characters. A tree of short labels and numbers runs near three characters a token.
        for (name in Screens.names) {
            val prompt = TreeSelectFormat.prompt(StepRequest("write a post saying how amazing Skyfall is", Screens.load(name)))
            val chars = prompt.system.length + prompt.shots.sumOf { it.user.length + it.model.length } + prompt.user.length
            assertTrue("$name: $chars characters", chars < 4_500)
        }
    }

    // The screenshot format. These replies are written from the published description of
    // such models (reasoning, then one tagged JSON action with a point on a 0-1000 grid).
    // They are not recordings of a model.

    private val points = PointActionFormat()

    /** The grid point at the middle of an element, as a screenshot model would report it. */
    private fun gridOf(screen: Screen, idName: String): Pair<Int, Int> {
        val bounds = screen.nodes.first { it.idName == idName }.bounds!!
        return bounds.centerX * 1000 / screen.width to bounds.centerY * 1000 / screen.height
    }

    @Test
    fun aPointBecomesTheElementUnderIt() {
        val (x, y) = gridOf(draft, "send")
        val send = draft.nodes.first { it.idName == "send" }
        val replies = listOf(
            "The message is typed. I should press the send arrow.\n<action>{\"action\": \"tap\", \"coordinate\": [$x, $y]}</action>",
            "<think>Send is at the right of the field {bottom bar}.</think>\n<tool_call>{\"name\": \"click\", \"arguments\": {\"x\": $x, \"y\": $y}}</tool_call>",
            "{\"action_type\":\"click\",\"point\":{\"x\":$x,\"y\":$y}}",
            "```json\n{\"action\": \"tap\", \"bbox\": [${x - 20}, ${y - 10}, ${x + 20}, ${y + 10}]}\n```",
        )
        for (reply in replies) {
            val action = act(points.parse(reply, draft))
            assertEquals(reply, AgentAction.Tap(send.id), action)
            assertTrue("a tap that lands on Send is held like any other", WriteActionSafeguard.requiresConfirm(action, draft))
        }
    }

    @Test
    fun aPointOnNothingIsARawTapAndIsAlwaysHeld() {
        val action = act(points.parse("{\"action\":\"tap\",\"coordinate\":[500,650]}", draft))
        assertEquals(AgentAction.TapPoint(672, 1944), action)
        assertTrue(WriteActionSafeguard.requiresConfirm(action, draft))
    }

    @Test
    fun theOtherActionsMapOntoTheSameExecutor() {
        val field = chat.nodes.first { it.editable }
        assertEquals(
            AgentAction.Type(field.id, "how are you"),
            act(points.parse("<action>{\"action\":\"type\",\"text\":\"how are you\"}</action>", chat)),
        )
        assertEquals(AgentAction.Scroll("down"), act(points.parse("{\"action\":\"scroll\",\"direction\":\"down\"}", chat)))
        assertEquals("a finger moving up shows what is below", AgentAction.Scroll("down"), act(points.parse("{\"action\":\"swipe\",\"direction\":\"up\"}", chat)))
        assertEquals(AgentAction.Back, act(points.parse("{\"action\":\"navigate\",\"target\":\"back\"}", chat)))
        assertEquals(AgentAction.OpenApp("Clock"), act(points.parse("{\"action\":\"open_app\",\"app_name\":\"Clock\"}", chat)))
        assertEquals(AgentAction.Answer("Marc is online"), act(points.parse("{\"action\":\"answer\",\"text\":\"Marc is online\"}", chat)))
        assertEquals(Decision.Done, points.parse("{\"action\":\"done\"}", chat))
    }

    @Test
    fun repliesWithNoUsableActionAreInvalid() {
        val bad = listOf(
            "I would tap the send button.",
            "{\"action\":\"tap\"}",
            "{\"action\":\"tap\",\"coordinate\":[1500,20]}",
            "{\"action\":\"navigate\",\"target\":\"home\"}",
            "{\"action\":\"fly\"}",
            "{\"thought\":\"no action here\"}",
            "{\"action\":\"type\"}",
            "{\"action\": \"tap\", \"coordinate\": [10, 10",
        )
        for (reply in bad) assertTrue(reply, points.parse(reply, chat) is Decision.Invalid)
        // Without the screen size a grid point cannot be turned into pixels.
        assertTrue(points.parse("{\"action\":\"tap\",\"coordinate\":[10,10]}", chat.copy(width = 0)) is Decision.Invalid)
    }

    @Test
    fun aScreenshotModelIsHandedTheScreenshot() {
        val jpeg = byteArrayOf(1, 2, 3)
        val prompt = points.prompt(StepRequest("send it", chat, listOf("Type “hi”")), jpeg)
        assertTrue(points.wantsScreenshot)
        assertTrue(prompt.image === jpeg)
        assertEquals("Task: send it\nPrevious steps: Type “hi”", prompt.user)
        assertNull(prompt.grammar)
    }

    // What a free-text answer may say.

    @Test
    fun numbersAndQuotedWordsMustBeOnTheScreen() {
        val settings = Screens.load("settings_home.tree")
        assertTrue(Grounding.unsupported("The battery is at 64%.", settings).isEmpty())
        assertTrue(Grounding.unsupported("There is a row called \"Connected devices\".", settings).isEmpty())
        assertEquals(listOf("12"), Grounding.unsupported("The battery is at 12%.", settings))
        assertEquals(listOf("Dark mode scheduler"), Grounding.unsupported("Tap \"Dark mode scheduler\".", settings))
        assertTrue(Grounding.unsupported("Settings is open.", settings).isEmpty())
    }
}
