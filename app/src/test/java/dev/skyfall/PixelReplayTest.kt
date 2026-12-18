package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AgentModelBackend
import dev.skyfall.core.AppHints
import dev.skyfall.core.Bounds
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.ModelResponse
import dev.skyfall.core.NoVision
import dev.skyfall.core.ParsedToolCall
import dev.skyfall.core.Paths
import dev.skyfall.core.RawNode
import dev.skyfall.core.RouterPrompt
import dev.skyfall.core.RunSignals
import dev.skyfall.core.ScreenHeader
import dev.skyfall.core.ScreenSnap
import dev.skyfall.core.ToolCallParser
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Pixel recording, replayed from accessibility trees through the router.
 * Gemma does not run: every command in the log is a fast-path action.
 */
class PixelReplayTest {
    @Test
    fun recordedCommandsTakeTheFastPath() = runBlocking {
        val home = snap("Phone", "com.android.dialer", phoneTree())
        val clock = snap("Clock", "com.google.android.deskclock", clockTree())
        val chats = snap("WhatsApp", "com.whatsapp", chatListTree())
        val thread = snap("WhatsApp", "com.whatsapp", chatThreadTree())
        val model = BoomModel()
        val agent = { screens: List<ScreenSnap> ->
            SkyfallAgent(QueuePort(screens), model, NoVision, AllowWrites, settle = false)
        }

        val openBoth = agent(listOf(home, clock)).run("open the clock and the world clock")
        assertEquals(listOf("openApp", "tap"), openBoth.map { it.tool })
        assertEquals("clock", openBoth[0].args["name"]?.lowercase())
        assertEquals(idOf(clock, "Clock"), openBoth[1].args["nodeId"])
        assertTrue(openBoth.all { it.path == Paths.FAST && it.executed })

        val world = agent(listOf(clock)).run("open world clock")
        assertEquals("tap", world.single().tool)
        assertEquals(idOf(clock, "Clock"), world.single().args["nodeId"])

        val timers = agent(listOf(clock)).run("open timers")
        assertEquals(idOf(clock, "Timer"), timers.single().args["nodeId"])

        val whatsApp = agent(listOf(home)).run("open WhatsApp")
        assertEquals("openApp", whatsApp.single().tool)
        assertEquals("WhatsApp", whatsApp.single().args["name"])

        val marc = agent(listOf(chats)).run("open Mark's chat")
        assertEquals("tap", marc.single().tool)
        assertEquals(idOf(chats, "Marc"), marc.single().args["nodeId"])

        val typed = agent(listOf(thread)).run("type how are you")
        assertEquals("type", typed.single().tool)
        assertEquals("how are you", typed.single().args["text"])
        assertEquals(idOf(thread, "Message"), typed.single().args["nodeId"])

        val clickSend = agent(listOf(thread)).run("click send")
        assertEquals(idOf(thread, "Send"), clickSend.single().args["nodeId"])

        val send = agent(listOf(thread)).run("send message")
        assertEquals("tap", send.single().tool)
        assertEquals(idOf(thread, "Send"), send.single().args["nodeId"])
        assertFalse(send.single().tool == "type")

        assertEquals(0, model.calls)
    }

    @Test
    fun laterPixelCommandsStayOnTheFastPath() = runBlocking {
        val home = snap("Phone", "com.android.dialer", phoneTree())
        val clock = snap("Clock", "com.google.android.deskclock", clockTree())
        val xHome = snap("X", "com.twitter.android", xHomeTree())
        val composer = snap("X", "com.twitter.android", xComposerTree())
        val model = BoomModel()
        val agent = { screens: List<ScreenSnap> ->
            SkyfallAgent(QueuePort(screens), model, NoVision, AllowWrites, settle = false)
        }

        assertEquals(idOf(clock, "Clock"), agent(listOf(clock)).run("open world clock").single().args["nodeId"])
        assertEquals(idOf(clock, "Stopwatch"), agent(listOf(clock)).run("open stopwatch").single().args["nodeId"])
        val alarms = agent(listOf(clock)).run("open alarms")
        assertEquals(Paths.FAST, alarms.single().path)
        assertEquals("tap", alarms.single().tool)
        assertEquals(idOf(clock, "Alarms"), alarms.single().args["nodeId"])
        assertEquals(idOf(clock, "Bedtime"), agent(listOf(clock)).run("open bedtime").single().args["nodeId"])

        val opened = agent(listOf(home)).run("open X")
        assertEquals("openApp", opened.single().tool)
        assertEquals("X", opened.single().args["name"])

        val post = agent(listOf(home, xHome, composer, composer))
            .run("write a post on X saying how amazing Skyfall is")
        assertEquals(listOf("openApp", "tap", "type", "tap"), post.map { it.tool })
        assertEquals("X", post[0].args["name"])
        assertEquals(idOf(xHome, "New post"), post[1].args["nodeId"])
        assertEquals("how amazing Skyfall is", post[2].args["text"])
        assertEquals(idOf(composer, "Post"), post[3].args["nodeId"])
        assertTrue(post.all { it.path == Paths.FAST && it.executed })

        val bare = agent(listOf(home, xHome)).run("write a post on x")
        assertEquals(listOf("openApp", "tap"), bare.map { it.tool })
        assertEquals("x", bare[0].args["name"])
        assertEquals(idOf(xHome, "New post"), bare[1].args["nodeId"])
        assertEquals(0, model.calls)
    }

    @Test
    fun observationIsRolesAndLabelsAndThePromptMatchesIt() {
        val clock = snap("Clock", "com.google.android.deskclock", clockTree())
        val text = RouterPrompt.observation(clock.nodes, clock.header)
        assertTrue(text.startsWith("App: Clock — Alarms. Keyboard: hidden."))
        assertTrue(text.contains("[${idOf(clock, "Alarms")}] tab \"Alarms\" {selected}"))
        assertTrue(text.contains("tab \"Clock\""))
        assertTrue(text.contains("tab \"Timer\""))
        assertTrue(text.contains(AppHints.line("com.google.android.deskclock", "Clock")))
        assertFalse(text.contains("NavigationBar"))
        assertFalse(text.contains("com.google.android.deskclock"))
        assertFalse(text.contains("bounds"))

        val chats = snap("WhatsApp", "com.whatsapp", chatListTree())
        val list = RouterPrompt.observation(chats.nodes, chats.header)
        assertTrue(list.contains("item \"Marc · How are you?\""))
        assertTrue(list.contains("Hint: chats are list rows"))

        assertTrue(RouterPrompt.system.contains("Android phone"))
        assertTrue(RouterPrompt.system.contains("tap 2"))
        assertTrue(RouterPrompt.system.contains("type 5 how are you"))
        assertTrue(RouterPrompt.system.contains("open Mark's chat"))
        val user = RouterPrompt.user("open timers", text, "")
        assertTrue(user.contains("Command: open timers"))
        assertTrue(user.contains("Last: none"))
        listOf("tap 2", "tap 7", "type 5 how are you", "tap 6", "scroll down", "back", "open_app Clock", "done", "answer Alarm tab")
            .forEach { sample ->
                assertTrue(sample, Regex(RouterPrompt.actionRegex).matches(sample))
            }
    }

    @Test
    fun parserAcceptsTheLineFormatAndGemmaToolMarkup() {
        assertEquals(AgentAction.Tap(2), action("tap 2"))
        assertEquals(AgentAction.Type(5, "how are you"), action("type 5 how are you"))
        assertEquals(AgentAction.Scroll("down"), action("scroll down"))
        assertEquals(AgentAction.Back, action("back"))
        assertEquals(AgentAction.OpenApp("WhatsApp"), action("open_app WhatsApp"))
        assertEquals(AgentAction.Done, action("done"))
        assertEquals(AgentAction.Answer("Alarm tab"), action("answer Alarm tab"))
        assertEquals(
            AgentAction.Tap(2),
            action("""<|tool_call>call:tap{nodeId:<|"|>2<|"|>}<tool_call|>"""),
        )
        assertEquals(
            AgentAction.Type(3, "how are you"),
            action("""{"name":"type","arguments":{"nodeId":3,"text":"how are you"}}"""),
        )
    }

    @Test
    fun gemmaRetriesWhenTheScreenDoesNotChangeAndStopsAtThree() = runBlocking {
        val nodes = UiTreeCompactor.compact(clockTree())
        var replies = 0
        val model = object : AgentModelBackend {
            override val ready = true
            var calls = 0
            override suspend fun complete(system: String, user: String): ModelResponse {
                calls++
                replies++
                val call = if (replies == 1) {
                    ParsedToolCall("tap", mapOf("nodeId" to nodes.first().id.toString()))
                } else {
                    ParsedToolCall("done", emptyMap())
                }
                return ModelResponse(call.name, listOf(call), true, 10, 40)
            }
        }
        val steps = SkyfallAgent(
            StablePort(nodes),
            model,
            NoVision,
            AllowWrites,
            settle = false,
            maxModelSteps = 3,
        ).run("do something unusual")
        assertEquals(2, model.calls)
        assertEquals("done", steps.last().tool)
        assertTrue(steps.last().prompt.contains("no change") || steps.last().prompt.contains("Last:"))
    }

    @Test
    fun nodeIdsFollowTheFreshTreeAfterConfirm() {
        val before = listOf(field(1, Bounds(0, 100, 400, 180)))
        val after = listOf(field(4, Bounds(0, 100, 400, 180)))
        val aligned = dev.skyfall.core.NodeRebind.align(AgentAction.Type(1, "how are you"), before, after)
        assertEquals(AgentAction.Type(4, "how are you"), aligned)
    }

    private fun action(raw: String): AgentAction =
        ToolCallParser.toAction(ToolCallParser.parse(raw).calls.single())

    private fun idOf(snap: ScreenSnap, label: String): String =
        snap.nodes.first { it.label.contains(label, ignoreCase = true) }.id.toString()

    private fun snap(app: String, pkg: String, root: RawNode): ScreenSnap {
        val nodes = UiTreeCompactor.compact(root)
        val selected = nodes.firstOrNull { it.selected }?.label.orEmpty()
        return ScreenSnap(
            nodes,
            ScreenHeader(app, selected, keyboard = false, packageName = pkg, hint = AppHints.line(pkg, app)),
        )
    }

    private fun phoneTree() = RawNode(
        className = "android.widget.FrameLayout",
        text = "",
        contentDescription = "",
        clickable = false,
        editable = false,
        scrollable = false,
        packageName = "com.android.dialer",
        children = listOf(button("Phone")),
    )

    private fun clockTree() = RawNode(
        className = "android.widget.FrameLayout",
        text = "",
        contentDescription = "",
        clickable = false,
        editable = false,
        scrollable = false,
        packageName = "com.google.android.deskclock",
        children = listOf(
            tab("Alarms", selected = true),
            tab("Clock"),
            tab("Timer"),
            tab("Stopwatch"),
            tab("Bedtime"),
        ),
    )

    private fun chatListTree() = RawNode(
        className = "androidx.recyclerview.widget.RecyclerView",
        text = "",
        contentDescription = "",
        clickable = false,
        editable = false,
        scrollable = true,
        packageName = "com.whatsapp",
        children = listOf(
            row("Marc", "How are you?"),
            row("Anna", "OK"),
        ),
    )

    private fun xHomeTree() = RawNode(
        className = "android.widget.FrameLayout",
        text = "",
        contentDescription = "",
        clickable = false,
        editable = false,
        scrollable = false,
        packageName = "com.twitter.android",
        children = listOf(button("New post")),
    )

    private fun xComposerTree() = RawNode(
        className = "android.widget.FrameLayout",
        text = "",
        contentDescription = "",
        clickable = false,
        editable = false,
        scrollable = false,
        packageName = "com.twitter.android",
        children = listOf(
            RawNode(
                className = "android.widget.EditText",
                text = "",
                contentDescription = "What's happening?",
                clickable = true,
                editable = true,
                scrollable = false,
                focused = true,
                packageName = "com.twitter.android",
            ),
            button("Post"),
        ),
    )

    private fun chatThreadTree() = RawNode(
        className = "android.widget.FrameLayout",
        text = "",
        contentDescription = "",
        clickable = false,
        editable = false,
        scrollable = false,
        packageName = "com.whatsapp",
        children = listOf(
            RawNode(
                className = "android.widget.EditText",
                text = "",
                contentDescription = "Message",
                clickable = true,
                editable = true,
                scrollable = false,
                focused = true,
                packageName = "com.whatsapp",
            ),
            button("Send"),
        ),
    )

    private fun tab(label: String, selected: Boolean = false) = RawNode(
        className = "com.google.android.material.navigation.NavigationBarItemView",
        text = "",
        contentDescription = "",
        clickable = true,
        editable = false,
        scrollable = false,
        selected = selected,
        children = listOf(
            RawNode(
                className = "android.widget.TextView",
                text = label,
                contentDescription = "",
                clickable = false,
                editable = false,
                scrollable = false,
            ),
        ),
    )

    private fun row(name: String, preview: String) = RawNode(
        className = "android.widget.LinearLayout",
        text = "",
        contentDescription = "",
        clickable = true,
        editable = false,
        scrollable = false,
        children = listOf(label(name), label(preview)),
    )

    private fun button(label: String) = RawNode(
        className = "android.widget.Button",
        text = label,
        contentDescription = "",
        clickable = true,
        editable = false,
        scrollable = false,
    )

    private fun label(text: String) = RawNode(
        className = "android.widget.TextView",
        text = text,
        contentDescription = "",
        clickable = false,
        editable = false,
        scrollable = false,
    )

    private fun field(id: Int, bounds: Bounds) = UiNode(
        id = id,
        className = "EditText",
        text = "",
        contentDescription = "Message",
        clickable = true,
        editable = true,
        scrollable = false,
        role = "field",
        focused = true,
        bounds = bounds,
    )

    private class BoomModel : AgentModelBackend {
        var calls = 0
        override val ready = true
        override suspend fun complete(system: String, user: String): ModelResponse {
            calls++
            error("model should not run")
        }
    }

    private class QueuePort(private val screens: List<ScreenSnap>) : DevicePort {
        private var index = 0
        override fun captureTree(): List<UiNode> = captureScreen().nodes
        override fun captureScreen(): ScreenSnap {
            val snap = screens[index.coerceAtMost(screens.lastIndex)]
            if (index < screens.lastIndex) index++
            return snap
        }
        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult = when (action) {
            is AgentAction.Tap -> ExecResult(true, nodes.first { it.id == action.nodeId }.label)
            is AgentAction.OpenApp -> ExecResult(true, action.name)
            is AgentAction.Type -> ExecResult(true, action.text)
            else -> ExecResult(true, action.traceLine())
        }
    }

    private class StablePort(private val nodes: List<UiNode>) : DevicePort {
        override fun captureTree(): List<UiNode> = nodes
        override fun captureScreen(): ScreenSnap = ScreenSnap(nodes)
        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult =
            ExecResult(true, action.traceLine())
    }
}

private object AllowWrites : RunSignals {
    override fun stopped() = false
    override suspend fun confirm(action: AgentAction) = true
    override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit
}
