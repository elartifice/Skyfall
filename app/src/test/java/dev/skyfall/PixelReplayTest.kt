package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.ActionSelector
import dev.skyfall.core.AgentAction
import dev.skyfall.core.AgentAction.OpenApp
import dev.skyfall.core.AgentAction.Tap
import dev.skyfall.core.AgentAction.Type
import dev.skyfall.core.DevicePort
import dev.skyfall.core.ExecResult
import dev.skyfall.core.NoVision
import dev.skyfall.core.NodeLabels
import dev.skyfall.core.Observation
import dev.skyfall.core.Paths
import dev.skyfall.core.RawNode
import dev.skyfall.core.RunSignals
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic, recorded-style hierarchies. Advance only when the agent dispatches an action. */
class PixelReplayTest {
    private fun view(
        text: String = "", description: String = "", click: Boolean = false, edit: Boolean = false,
        id: String = "", children: List<RawNode> = emptyList(),
    ) = RawNode(
        className = when {
            edit -> "android.widget.EditText"
            click -> "android.widget.Button"
            else -> "android.widget.TextView"
        },
        text = text, contentDescription = description, clickable = click, editable = edit,
        scrollable = false, children = children, viewId = id,
    )

    private fun screen(pkg: String, vararg children: RawNode): List<UiNode> {
        val root = view(children = children.toList()).copy(className = "FrameLayout")
        return UiTreeCompactor.compact(root).map { it.copy(packageName = pkg, sourceKey = it.id + 30) }
    }

    private val other = screen("dev.skyfall", view("Skyfall"), view("Search", edit = true))
    private fun tab(tooltip: String) = view(
        description = NodeLabels.textAndDescription("", "", tooltip).second, click = true,
    )
    private val clock = screen("com.google.android.deskclock",
        view("Add alarm", click = true), tab("Alarm"), tab("Clock"), tab("Timer"),
        view(click = true, children = listOf(view("Stopwatch"))), tab("Bedtime"),
    )
    private fun contact(name: String) = view(click = true, children = listOf(view(name), view("Hey Marc"), view("15:04")))
    private val list = screen("com.whatsapp", view("Chats"), view("Search", edit = true),
        contact("Marco"), contact("Marc"), contact("Mark"))
    private fun chat(name: String) = screen("com.whatsapp", view(name), view("Send"),
        view(description = "Message", edit = true, id = "entry"),
        view(description = "Send message", click = true, id = "send"))
    private val home = screen("com.twitter.android", view("For you"), view("Search", edit = true),
        view(description = "New post", click = true, id = "tweet_fab"))
    private val compose = screen("com.twitter.android",
        view("Post", click = true), view("What's happening?", edit = true, id = "tweet_text"))

    private class Replay(vararg frames: List<UiNode>) : DevicePort, RunSignals, ActionSelector {
        private val frames = frames.toMutableList()
        val actions = mutableListOf<AgentAction>()
        val confirms = mutableListOf<AgentAction>()
        var changeDuringHold: List<UiNode>? = null
        var allowed = true
        var succeeds = true
        var delayedFrame: List<UiNode>? = null
        var stopped = false

        override val id = "gemma-4-e2b"
        override val ready = true
        override suspend fun select(input: Observation) = error("Unexpected model call")
        override fun captureTree(): List<UiNode> {
            if (actions.isNotEmpty()) delayedFrame?.let { delayedFrame = null; return it }
            return frames[actions.size.coerceAtMost(frames.lastIndex)]
        }
        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult {
            assertEquals(captureTree(), nodes)
            actions += action
            return ExecResult(succeeds, "fixture")
        }
        override fun stopped() = stopped
        override suspend fun confirm(action: AgentAction, preview: String): Boolean {
            confirms += action
            changeDuringHold?.let { frames[actions.size] = it }
            return allowed
        }
        override fun overlay(title: String, subtitle: String, countdownSec: Int?) = Unit

        fun run(command: String, wait: Boolean = false) = runBlocking {
            SkyfallAgent(this@Replay, this@Replay, NoVision, this@Replay, settle = wait).run(command)
        }
        fun check(command: String, vararg expected: AgentAction, wait: Boolean = false) {
            val steps = run(command, wait)
            assertEquals(command, expected.toList(), actions)
            assertEquals(command, expected.size, steps.size)
            assertTrue(command, steps.all { it.path == Paths.FAST && it.executed && it.pass })
        }
    }

    @Test fun clockTabsUseVisibleTargetsInsteadOfLauncherSearch() {
        Replay(clock).check("open world clock", Tap(3))
        Replay(clock).check("open stopwatch", Tap(5))
        Replay(clock).check("open timers", Tap(4))
        Replay(clock).check("open alarms", Tap(2))
        Replay(other, clock).check("open the clock and go to world clock", OpenApp("clock"), Tap(3))
    }

    @Test fun chatNamesMatchTheRowTitleOnlyAndNeverSubstituteRecipients() {
        Replay(list, chat("Marc")).check("open Marc's chat", Tap(4))
        Replay(list, chat("Mark")).check("open Mark’s chat", Tap(5))
        val absent = Replay(screen("com.whatsapp", contact("Mark"), contact("Marco")))
        assertFalse(absent.run("open Marc's chat").last().executed)
        assertTrue(absent.actions.isEmpty())
        val duplicate = Replay(screen("com.whatsapp", contact("Marc"), contact("Marc")))
        assertFalse(duplicate.run("open Marc's chat").last().executed)
        assertTrue(duplicate.actions.isEmpty())
    }

    @Test fun waitForChatBeforeTypingAndDoNotSend() {
        val replay = Replay(other, list, chat("Marc"))
        replay.check("open Marc's chat in WhatsApp and type how are you",
            OpenApp("WhatsApp"), Tap(4), Type(3, "how are you"))
        assertEquals(listOf(Type(3, "how are you")), replay.confirms)
        val delayed = Replay(list, chat("Marc"))
        delayed.delayedFrame = list
        delayed.check("open Marc's chat and type how are you", Tap(4), Type(3, "how are you"), wait = true)
        val wrong = Replay(list, chat("Mark"))
        assertFalse(wrong.run("open Marc's chat and type how are you").last().executed)
        assertEquals(listOf(Tap(4)), wrong.actions)
    }

    @Test fun distinguishTypingAndSendingEvenWhenTheConversationContainsSend() {
        Replay(chat("Marc")).check("type how are you", Type(3, "how are you"))
        Replay(chat("Marc")).check("type how are you? and click send", Type(3, "how are you? and click send"))
        for (command in listOf("send message", "click send")) {
            val replay = Replay(chat("Marc"))
            replay.check(command, Tap(4))
            assertEquals(listOf(Tap(4)), replay.confirms)
        }
    }

    @Test fun postIsADraftAndPreservesTheExactPayload() {
        val body = "how amazing Skyfall is"
        val replay = Replay(other, home, compose)
        replay.check("write a post on X saying $body", OpenApp("X"), Tap(3), Type(2, body))
        assertEquals(listOf(Type(2, body)), replay.confirms)
        Replay(home, compose).check("write a post on x", Tap(3))
        Replay(other, home, compose).check("write a post on x", OpenApp("X"), Tap(3))
        Replay(compose).check("write a post on X saying Wait! Then click Post.", Type(2, "Wait! Then click Post."))
        val publish = Replay(compose)
        publish.allowed = false
        assertEquals("cancelled", publish.run("tap Post").last().detail)
        assertEquals(listOf(Tap(1)), publish.confirms)
        assertTrue(publish.actions.isEmpty())
    }

    @Test fun waitForActualTabAndCheckSelectionWhenClockExposesIt() {
        val delayed = Replay(other, clock)
        delayed.delayedFrame = screen("com.google.android.deskclock", view("Starting"))
        delayed.check("open Clock and go to world clock", OpenApp("Clock"), Tap(3), wait = true)
        val before = clock.map { it.copy(selected = it.id == 2) }
        val after = clock.map { it.copy(selected = it.id == 3) }
        Replay(before, after).check("open world clock", Tap(3))
        assertFalse(Replay(before).run("open world clock").single().executed)
    }

    @Test fun recipientVerificationRejectsAnUnrelatedMessageOrSearchBox() {
        val wrong = chat("Mark") + chat("Marc").first().copy(id = 9)
        val replay = Replay(list, wrong)
        assertFalse(replay.run("open Marc's chat and type hello").last().executed)
        assertEquals(listOf(Tap(4)), replay.actions)
        assertFalse(Replay(list).run("type hello").single().executed)
    }

    @Test fun aMessageCannotStandInForATitleInsideAClickableHeader() {
        fun thread(title: String) = screen("com.whatsapp",
            view(click = true, children = listOf(
                view(title, id = "conversation_contact_name"), view("online"),
            )),
            view("Marc", id = "message_text"), view(description = "Message", edit = true, id = "entry"))
        val wrong = Replay(list, thread("Mark"))
        assertFalse(wrong.run("open Marc's chat and type hello").last().executed)
        assertEquals(listOf(Tap(4)), wrong.actions)
        assertTrue(wrong.confirms.isEmpty())

        val missing = screen("com.whatsapp", view("Marc", id = "message_text"), view(edit = true, id = "entry"))
        assertFalse(Replay(list, missing).run("open Marc's chat and type hello").last().executed)
        val correct = thread("Marc")
        val field = correct.single { it.editable }
        Replay(list, correct).check("open Marc's chat and type hello", Tap(4), Type(field.id, "hello"))
    }

    @Test fun changingTheTailOfALongDraftDuringSendAborts() {
        val prefix = "Long message ".repeat(10)
        fun draft(suffix: String) = screen("com.whatsapp",
            view("Marc"), view(prefix + suffix, edit = true, id = "entry"), view("Send", click = true))
        val replay = Replay(draft("yes"))
        replay.changeDuringHold = draft("no")
        assertFalse(replay.run("click send").single().executed)
        assertTrue(replay.actions.isEmpty())
    }

    @Test fun failedOrStaleWritesNeverFallThroughOrRetry() {
        for (command in listOf("send message", "type hello")) {
            val changed = Replay(chat("Marc"))
            changed.changeDuringHold = chat("Mark")
            assertFalse(changed.run(command).last().executed)
            assertTrue(changed.actions.isEmpty())
            val failed = Replay(chat("Marc"))
            failed.succeeds = false
            assertFalse(failed.run(command).last().executed)
            assertEquals(1, failed.actions.size)
        }
        val fields = Replay(screen("com.example", view("A", edit = true), view("B", edit = true)))
        assertFalse(fields.run("type hello").last().executed)
        assertTrue(fields.actions.isEmpty())
        assertFalse(Replay(home).run("write a post on x saying hello").last().executed)
        assertFalse(Replay(other).run("send message").last().executed)
    }
}
