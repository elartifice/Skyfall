package dev.skyfall.core

/** Recognize a single plain incoming Google Messages bubble. No gestures or submissions here. */
object MessageReaction {
    data class Target(val message: UiNode, val sender: String)

    private const val PACKAGE = "com.google.android.apps.messaging"
    private val request = Regex(
        """(?:please )?(?:give (?:the last message|that) a thumbs[ -]up|like the last message|react with a thumbs[ -]up)[.!?]?""",
    )
    private val space = Regex("""[\p{Zs} ]+""")
    private val time = Regex("""(?:[01]?\d|2[0-3]):[0-5]\d(?: [AP]M)? ?\.""")
    private val unsafe = Regex(
        """(?i)[\p{Cc}\p{Cf}@]|\w+:|www\.|[\p{L}\d-]+\.[\p{L}]{2,}|\d[\d ()-]{5,}\d""",
    )
    private val conversationActions = setOf("Back", "Call", "Make a video call", "More")
    private val selectionActions = setOf("Cancel", "Copy text", "Delete", "Star", "More")
    private val controls = conversationActions + selectionActions + setOf("Send", "Reply", "Forward", "React with Thumbs up")
    private val hints = setOf("", "Text message", "RCS message", "Message")
    private val UiNode.resource get() = resourceId.substringAfterLast('/')
    private fun Bounds.contains(other: Bounds) = !other.isEmpty && left <= other.left &&
        top <= other.top && right >= other.right && bottom >= other.bottom

    fun requested(command: String): Boolean = request.matches(space.replace(command.trim(' ').lowercase(), " "))

    fun target(nodes: List<UiNode>): Target? = inspect(nodes, selecting = false)

    /** IDs in a compact tree can change when the toolbar is replaced by selection actions. */
    fun selected(target: Target, nodes: List<UiNode>): Boolean {
        val fresh = inspect(nodes, selecting = true) ?: return false
        val old = target.message
        return fresh.sender == target.sender && fresh.message.run {
            packageName == old.packageName && windowId == old.windowId && bounds == old.bounds &&
                resourceId == old.resourceId && text == old.text && contentDescription == old.contentDescription
        }
    }

    private fun inspect(nodes: List<UiNode>, selecting: Boolean): Target? {
        val list = nodes.singleOrNull { it.resource == "message_list" } ?: return null
        if (list.windowId < 0 || list.bounds.isEmpty || nodes.any {
                it.packageName != PACKAGE || it.windowId != list.windowId
            }) return null
        val composer = nodes.singleOrNull { it.resource == "compose_message_text" } ?: return null
        if (!composer.enabled || composer.bounds.isEmpty || composer.text !in hints ||
            composer.contentDescription !in hints || nodes.any { it.editable && it !== composer }) return null
        if (nodes.any { it.resource.contains("send", true) || it.clickable && it.label.startsWith("Send", true) }) return null
        // Some builds expose the literal hint as editable text. Only accept that state when the
        // empty composer's voice shortcut is still present in place of Send.
        if (composer.inputValue.isNotEmpty() && (composer.inputValue != composer.text || nodes.none {
                (it.resource == "ComposeRowIcon:Voice" || it.label == "Show record a voice message screen") &&
                    it.bounds.left >= composer.bounds.right && it.bounds.top < composer.bounds.bottom &&
                    it.bounds.bottom > composer.bounds.top
            })) return null

        // Check the lowest message first. Filtering by sender first could skip a newer outgoing item.
        val texts = nodes.filter { it.resource == "message_text" }
        val bottom = texts.maxOfOrNull { it.bounds.bottom } ?: return null
        val message = texts.singleOrNull { it.bounds.bottom == bottom } ?: return null
        if (!message.enabled || message.clickable || message.editable || message.scrollable ||
            !list.bounds.contains(message.bounds) || message.bounds.bottom > composer.bounds.top) return null
        val sender = sender(message) ?: return null
        val row = nodes.singleOrNull {
            it.clickable && !it.scrollable && !it.editable && it.bounds.contains(message.bounds)
        } ?: return null
        if (!row.enabled || !list.bounds.contains(row.bounds) || row.bounds.bottom > composer.bounds.top ||
            composer.bounds.top - row.bounds.bottom > composer.bounds.bottom - composer.bounds.top ||
            row.label != message.text && row.label != "Unread · ${message.text}") return null
        if (!selecting && (message.selected || row.selected)) return null
        if (nodes.any { it !== list && it !== row && it !== message &&
                (it.bounds.isEmpty && it.resource == "message_text" ||
                    it.selected && it.bounds.top >= list.bounds.top && it.bounds.bottom <= composer.bounds.top ||
                    it.bounds.top < composer.bounds.top && it.bounds.bottom > message.bounds.top)
            }) return null

        val toolbar = nodes.filter {
            val b = it.bounds
            !b.isEmpty && b.bottom <= list.bounds.top && list.bounds.top - b.bottom <= b.bottom - b.top
        }
        fun button(label: String) = toolbar.singleOrNull { it.label == label }?.takeIf {
            it.clickable && it.enabled && !it.editable && !it.scrollable
        }
        if (selecting) {
            val cancel = button("Cancel") ?: return null
            val copy = button("Copy text") ?: return null
            val count = toolbar.singleOrNull { it.label.toIntOrNull() != null } ?: return null
            if (count.text != "1" || count.clickable || count.bounds.left < cancel.bounds.right ||
                count.bounds.right > copy.bounds.left ||
                toolbar.any { it !== count && it.label !in selectionActions }) return null
        } else {
            val title = button(sender) ?: return null
            if (toolbar.any { it !== title && it.label !in conversationActions }) return null
        }
        return Target(message, sender)
    }

    private fun sender(message: UiNode): String? {
        val body = message.text
        val description = message.contentDescription
        if (body.isBlank() || body.length >= 60 || description.length >= 60 || body.endsWith("…") ||
            body.endsWith("...") || unsafe.containsMatchIn(body) || body in controls || body in hints) return null
        // Google Messages exposes "Sender said  Body 12:40 PM .". Verify the entire description,
        // including the clock suffix, so a clipped description or quoted body cannot pass.
        val line = space.replace(description, " ")
        val sender = line.substringBefore(" said ", "")
        if (!SpokenContacts.validName(sender) || sender in controls) return null
        val prefix = "$sender said ${space.replace(body, " ")} "
        return sender.takeIf { line.startsWith(prefix) && time.matches(line.removePrefix(prefix)) }
    }
}
