package dev.skyfall

import dev.skyfall.core.Bounds
import dev.skyfall.core.MessageReaction
import dev.skyfall.core.RawNode
import dev.skyfall.core.UiNode
import dev.skyfall.core.UiTreeCompactor
import org.junit.Assert.*
import org.junit.Test

class MessageReactionTest {
    private val sender = "Alex Rivera"
    private val body = "Where should we meet in Paris?"
    private val incoming = "Alex Rivera said  $body 12:40\u202fPM ."
    private val normal = screen(false)
    private val selected = screen(true)
    private val message = normal.single { it.text == body }
    private val target = MessageReaction.Target(message, sender)

    @Test fun recognizesOnlyAnExplicitSingleThumbsUpRequest() {
        for (command in listOf(
            "Give the last message a thumbs up", "Give that a thumbs up", "Like the last message",
            "react with a thumbs up", "Please give that a thumbs-up!", "LIKE  THE LAST MESSAGE.",
        )) assertTrue(command, MessageReaction.requested(command))
        for (command in listOf(
            "Don't give that a thumbs up", "Give that a thumbs down", "I like the last message",
            "Give that a thumbs up and reply yes", "React with a heart", "type like the last message",
            "Like the first message", "Send a thumbs up", "thumbs up", "Like the last message\nSend",
        )) assertFalse(command, MessageReaction.requested(command))
    }

    @Test fun recognizesTheCompactedPixelConversationBeforeAndAfterSelection() {
        assertEquals(target, MessageReaction.target(normal.reversed()))
        assertTrue(MessageReaction.selected(target, selected))
        assertFalse(MessageReaction.selected(target, normal))
        assertNull(MessageReaction.target(selected))
        assertTrue(normal.any { it.clickable && it.label == "Unread · $body" })
        val field = normal.single { it.editable }
        val empty = field.copy(text = "", inputValue = "", contentDescription = "Text message")
        assertEquals(target, MessageReaction.target(normal - field + empty))
    }

    @Test fun needsOneVerifiedSenderAndAnEmptyComposerInOneGoogleMessagesWindow() {
        val title = normal.single { it.label == sender }
        val field = normal.single { it.editable }
        val voice = normal.single { it.label == "Show record a voice message screen" }
        for (invalid in listOf(
            emptyList(), normal - title, normal - field, normal - message, normal - voice,
            normal + title.copy(id = 100), normal - title + title.copy(clickable = false),
            normal + title.copy(id = 100, text = "Another person"),
            normal - title + title.copy(text = "Alex"), normal - title + title.copy(bounds = message.bounds),
            normal - field + field.copy(inputValue = "my draft"),
            normal - field + field.copy(inputValue = "hello", text = "hello"),
            normal + voice.copy(id = 101, clickable = true, text = "Send", resourceId = "send_message_button"),
            normal - field + field.copy(windowId = 777), normal.map { it.copy(packageName = "another.app") },
            normal.filterNot { it.resourceId == "message_list" },
        )) assertNull(MessageReaction.target(invalid))
    }

    @Test fun neverFallsBackToAnEarlierIncomingTextWhenTheNewestItemIsUnsupported() {
        val earlier = message.copy(id = 101, bounds = Bounds(72, 1850, 770, 1940))
        val attachment = message.copy(id = 102, bounds = Bounds(65, 2650, 400, 2700), resourceId = "image")
        for (invalid in listOf(
            normal + attachment,
            normal + message,
            normal + message.copy(id = 103),
            normal - message + message.copy(selected = true),
            normal - message + earlier + message.copy(contentDescription = "You said $body 12:40 PM ."),
            normal - message + earlier + message.copy(contentDescription = ""),
            normal - message + earlier + message.copy(resourceId = "unsupported"),
            normal - message + message.copy(clickable = true),
            normal - message + message.copy(enabled = false),
            normal - message + message.copy(bounds = Bounds()),
        )) assertNull(MessageReaction.target(invalid))
    }

    @Test fun rejectsLinksControlsClippedDescriptionsOrConflictingContent() {
        for (text in listOf(
            "", "Copy text", "Send", "Visit example.org", "https://ex.co", "me@ex.co", "202-555-0181",
            "Use this…", "A".repeat(45), "Try\u202e this",
        )) assertNull(text, MessageReaction.target(screen(false, text, "$sender said $text 12:40 PM .")))
        for (description in listOf(
            "Alex said $body 12:40 PM .", "You said $body 12:40 PM .",
            "$sender said A different message 12:40 PM .", "$sender said $body 12:",
        )) assertNull(description, MessageReaction.target(screen(false, description = description)))
    }

    @Test fun selectionRequiresTheSameMessageAndSingleSelectionToolbar() {
        val count = selected.single { it.text == "1" }
        val cancel = selected.single { it.label == "Cancel" }
        val copy = selected.single { it.label == "Copy text" }
        val bubble = selected.single { it.text == body }
        for (invalid in listOf(
            selected - count, selected - cancel, selected - copy,
            selected - count + count.copy(text = "2"),
            selected + count.copy(id = 103, text = "2"),
            selected - cancel + cancel.copy(enabled = false),
            selected - copy + copy.copy(clickable = false),
            selected + normal.single { it.label == sender },
            selected + normal.single { it.label == sender }.copy(text = "Another person"),
            selected.map { it.copy(windowId = 222) },
            selected - bubble + bubble.copy(bounds = bubble.bounds.copy(left = 73)),
            screen(true, "Another message", "$sender said Another message 12:40 PM ."),
            screen(true, description = incoming.replace("12:40", "12:41")),
        )) assertFalse(MessageReaction.selected(target, invalid))
    }

    // Reproduce the synthetic SMS accessibility structure, including unlabeled clickable parents.
    // Normal and selected states here are the same live window. The reaction popup is a separate one.
    private fun screen(selecting: Boolean, text: String = body, description: String = incoming): List<UiNode> {
        fun view(
            bounds: Bounds, resource: String = "", value: String = "", desc: String = "",
            click: Boolean = false, editable: Boolean = false, children: List<RawNode> = emptyList(),
        ) = RawNode(
            className = "View", text = value, contentDescription = desc, clickable = click,
            editable = editable, scrollable = false, packageName = "com.google.android.apps.messaging",
            windowId = 153, resourceId = resource, bounds = bounds, children = children,
        )
        fun button(left: Int, right: Int, label: String) = view(
            Bounds(left, 175, right, 319), click = true,
            children = listOf(view(Bounds(left + 15, 211, right - 15, 283), desc = label)),
        )
        val list = view(Bounds(0, 343, 1344, 2992), "message_list", children = listOf(
            view(Bounds(24, 2380, 1320, 2704), click = true, children = listOf(
                view(Bounds(610, 2428, 733, 2476), value = "Unread"),
                view(Bounds(72, 2548, 764, 2620), "message_text", text, description),
            )),
            view(Bounds(430, 2254, 915, 2302), "message_text", "Texting with Alex (SMS/MMS)"),
        ))
        val composer = view(Bounds(360, 2752, 1020, 2896), "compose_message_text", "Text message",
            click = true, editable = true)
        val voice = view(Bounds(1200, 2788, 1272, 2860), desc = "Show record a voice message screen")
        val toolbar = if (selecting) listOf(
            button(12, 156, "Cancel"), view(Bounds(168, 211, 189, 283), value = "1"),
            button(756, 900, "Copy text"), button(900, 1044, "Delete"),
        ) else listOf(
            button(12, 144, "Back"), button(144, 864, sender), button(900, 1044, "Call"),
        )
        return UiTreeCompactor.compact(view(Bounds(0, 0, 1344, 2992),
            children = listOf(list, composer, voice) + toolbar))
    }
}
