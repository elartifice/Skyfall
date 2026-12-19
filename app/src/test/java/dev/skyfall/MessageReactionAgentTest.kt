package dev.skyfall

import dev.skyfall.agent.SkyfallAgent
import dev.skyfall.core.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MessageReactionAgentTest {
    private val app = "com.google.android.apps.messaging"
    private val command = "Give the last message a thumbs up"
    private val initial = conversation()
    private val target = MessageReaction.Target(initial.nodes.single { it.resourceId == "message_text" }, "Alex Rivera")

    @Test fun confirmsTheSenderThenRechecksTheMessageAndReactsExactlyOnce() = runBlocking {
        for (request in listOf(command, "Give that a thumbs up", "Like the last message", "React with a thumbs up")) {
            val phone = Phone()
            val step = phone.run(request)
            assertTrue(step.executed && step.pass)
            assertEquals("Thumbs up", step.detail)
            assertEquals(listOf("read", "preview", "confirm", "read", "react"), phone.events)
            assertEquals(listOf(target), phone.attempts)
        }
    }

    @Test fun decliningTheHoldOrStoppingDuringItCancelsBeforeTheGesture() = runBlocking {
        for (stop in listOf(false, true)) {
            val phone = Phone(allow = stop, stopDuringHold = stop)
            val step = phone.run()
            assertFalse(step.executed)
            assertEquals("cancelled", step.detail)
            assertEquals(listOf("read", "preview", "confirm"), phone.events)
            assertTrue(phone.attempts.isEmpty())
        }
    }

    @Test fun anIncomingReplacementAtTheSameCoordinatesOrAChangedThreadCannotInheritApproval() = runBlocking {
        val replacements = listOf(
            conversation(body = "See you tomorrow?"),
            conversation(sender = "Robin Lake"),
            conversation(window = 42),
            conversation(time = "12:41 PM"),
        )
        // Each replacement is independently eligible for a new request.
        replacements.forEach { assertNotNull(MessageReaction.target(it.nodes)) }
        for (changed in replacements + listOf(
            conversation(draft = "My draft"),
            initial.copy(header = ScreenHeader(packageName = "another.app")),
            initial.copy(header = initial.header.copy(manual = true)),
        )) {
            val phone = Phone(afterHold = changed)
            assertFalse(phone.run().executed)
            assertEquals(listOf("read", "preview", "confirm", "read"), phone.events)
            assertTrue(phone.attempts.isEmpty())
        }
    }

    @Test fun anUnverifiedInitialMessageDoesNotPromptOrTryAnotherRoute() = runBlocking {
        for (invalid in listOf(
            conversation(draft = "Unsent"), conversation(body = "https://example.org"),
            initial.copy(nodes = initial.nodes - target.message),
        )) {
            val phone = Phone(beforeHold = invalid)
            assertFalse(phone.run().executed)
            assertEquals(listOf("read"), phone.events)
            assertTrue(phone.attempts.isEmpty())
        }
    }

    @Test fun anUncertainGestureResultIsFinalEvenWhenAnotherAttemptIsAvailable() = runBlocking {
        val phone = Phone(result = ExecResult(false, "Could not verify the reaction"))
        val step = phone.run()
        assertFalse(step.executed)
        assertFalse(step.pass)
        assertEquals("Could not verify the reaction", step.detail)
        assertEquals(listOf(target), phone.attempts)
        assertEquals(listOf("read", "preview", "confirm", "read", "react"), phone.events)
    }

    private inner class Phone(
        val beforeHold: ScreenSnap = initial,
        val afterHold: ScreenSnap = initial,
        val allow: Boolean = true,
        val stopDuringHold: Boolean = false,
        val result: ExecResult = ExecResult(true, "Thumbs up"),
    ) : DevicePort, RunSignals, ActionModel, VisionFallback {
        val events = mutableListOf<String>()
        val attempts = mutableListOf<MessageReaction.Target>()
        private var confirmed = false

        suspend fun run(request: String = command): StepLog {
            val agent = SkyfallAgent(this, this, this, this, settle = false, maxModelSteps = 5)
            val step = agent.run(request).single()
            assertEquals(Paths.FAST, step.path)
            return step
        }

        override fun captureScreen(): ScreenSnap {
            events += "read"
            return if (confirmed) afterHold else beforeHold
        }

        override fun captureTree() = captureScreen().nodes
        override fun stopped() = confirmed && stopDuringHold

        override fun overlay(title: String, subtitle: String, countdownSec: Int?) {
            if (countdownSec == null) return
            assertEquals(5, countdownSec)
            assertTrue(subtitle.contains(target.sender) && subtitle.contains("👍"))
            assertFalse(subtitle.contains(target.message.text))
            events += "preview"
        }

        override suspend fun confirm(action: AgentAction): Boolean {
            assertEquals(AgentAction.Tap(target.message.id), action)
            events += "confirm"
            confirmed = true
            return allow
        }

        override suspend fun react(target: MessageReaction.Target): ExecResult {
            attempts += target
            events += "react"
            return result
        }

        // Keep both models available. Any routing to a generic tap, model or screenshot is a failure.
        override val ready = true
        override val configured = true
        override val navigationAdvice = true
        override suspend fun execute(action: AgentAction, nodes: List<UiNode>): ExecResult =
            throw AssertionError("Unexpected ordinary device action")
        override suspend fun score(prompt: String, continuations: List<String>): DoubleArray =
            throw AssertionError("Unexpected model inference")
        override suspend fun ask(question: String, uiTree: String): VisionAnswer =
            throw AssertionError("Unexpected vision request")
    }

    private fun conversation(
        body: String = "Where should we meet in Paris?",
        sender: String = "Alex Rivera",
        window: Int = 41,
        time: String = "12:40 PM",
        draft: String = "",
    ): ScreenSnap {
        fun node(id: Int, text: String, bounds: Bounds, resource: String = "") = UiNode(
            id, "View", text, "", false, false, false, packageName = app, windowId = window,
            bounds = bounds, resourceId = resource,
        )
        val nodes = listOf(
            node(1, sender, Bounds(144, 175, 864, 319)).copy(clickable = true),
            node(2, "", Bounds(0, 343, 1344, 2992), "message_list"),
            node(3, body, Bounds(24, 2380, 1320, 2704)).copy(clickable = true),
            node(4, body, Bounds(72, 2548, 764, 2620), "message_text")
                .copy(contentDescription = "$sender said $body $time ."),
            node(5, draft, Bounds(360, 2752, 1020, 2896), "compose_message_text")
                .copy(editable = true, inputValue = draft, contentDescription = "Text message"),
        )
        return ScreenSnap(nodes, ScreenHeader(packageName = app))
    }
}
