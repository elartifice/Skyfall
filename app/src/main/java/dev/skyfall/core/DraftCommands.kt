package dev.skyfall.core

/**
 * Keep dictation separate from navigation. Only an explicit trailing send instruction
 * can start another step. A quoted message is always literal.
 */
object DraftCommands {
    private val head = Regex("""^(?:please\s+)?(?:type|enter|write|say|dictate)\s+""", RegexOption.IGNORE_CASE)
    private val sendTail = Regex(
        """\s+(?:and(?: then)?|then) (?:click |tap )?send(?: it| (?:a |the )?message)?[.!?]?$""",
        RegexOption.IGNORE_CASE,
    )
    private val target = Regex(
        """\s+(?:in|into|on) (?:the )?((?:x|ex) post|post|search(?: bar| box| field)?|message(?: box| field)?|[\p{L}]+ field)$""",
        RegexOption.IGNORE_CASE,
    )
    private val quoted = Regex("""^["“](.+)["”]$""")
    private val compose = Regex("""(?:start|write|create|compose|make|open) (?:a )?(?:new )?(?:post|tweet)""")
    private val composeLabels = setOf("compose", "new post", "compose post", "create post", "new tweet", "compose tweet", "create", "add post")

    fun isType(clause: String) = head.containsMatchIn(clause.trim())
    fun isCompose(clause: String): Boolean {
        val text = clause.lowercase().trimEnd('.', '!', '?').removePrefix("please ")
        return text == "tap compose" || compose.matches(text)
    }

    fun split(clause: String): List<String> {
        val end = sendTail.find(clause) ?: return listOf(clause)
        val first = clause.take(end.range.first).trimEnd()
        return if (isType(first) && text(first) != null) listOf(first, "send message") else listOf(clause)
    }

    private fun payload(clause: String) = head.replaceFirst(clause.trim(), "").trim()
    fun text(clause: String): String? {
        if (!isType(clause)) return null
        val raw = payload(clause)
        val value = target.replace(raw, "").trim()
        return (quoted.matchEntire(value)?.groupValues?.get(1) ?: value).takeIf { it.isNotBlank() }
    }

    fun match(clause: String, nodes: List<UiNode>): AgentAction.Type? {
        val value = text(clause) ?: return null
        val fields = nodes.filter { it.enabled && it.editable }
        val destination = target.find(payload(clause))?.groupValues?.get(1)?.lowercase()
        val field = when {
            destination == null -> fields.singleOrNull { it.focused } ?: fields.singleOrNull()
            destination.endsWith("post") && isPostEditor(nodes) -> fields.singleOrNull { it.packageName == "com.twitter.android" && !it.isSearch() }
            destination.endsWith("post") -> null
            destination.startsWith("search") -> fields.singleOrNull { it.isSearch() }
            destination.startsWith("message") -> fields.singleOrNull { it.isMessage() }
            else -> FastPath.bestNode(destination.removeSuffix(" field"), fields, editableOnly = true)
        } ?: return null
        // Search and reply fields can both be present in a chat app.
        if (field.packageName.startsWith("com.whatsapp") && destination == null && !field.isMessage()) return null
        if (field.packageName == "com.twitter.android" && destination == null && field.isSearch()) return null
        return AgentAction.Type(field.id, value)
    }

    fun isPostEditor(nodes: List<UiNode>): Boolean {
        val x = nodes.filter { it.packageName == "com.twitter.android" }
        val field = x.singleOrNull { it.enabled && it.editable && !it.isSearch() } ?: return false
        return field.resourceId in setOf("tweet_text", "tweet_text_input", "compose_text") ||
            field.label.replace('’', '\'').contains("what's happening", ignoreCase = true) ||
            x.any { !it.editable && it.label.equals("Post", true) && it.windowId == field.windowId }
    }

    fun composer(nodes: List<UiNode>): AgentAction? {
        if (isPostEditor(nodes)) return AgentAction.Done
        // X also labels its floating + button "Post". Only accept that label on
        // the timeline with both feed tabs visible and no editable field.
        val timeline = nodes.filter { it.packageName == "com.twitter.android" }
        val onHome = timeline.none { it.editable } && listOf("For you", "Following").all { tab ->
            timeline.any { it.label.equals(tab, true) }
        }
        val choices = nodes.filter { node ->
            node.enabled && node.clickable && !node.editable &&
                (node.packageName == "com.twitter.android" || node.packageName.isEmpty()) &&
                (listOf(node.text, node.contentDescription).any { it.trim().lowercase() in composeLabels } ||
                    onHome && node.packageName == "com.twitter.android" && node.label.trim().lowercase() in setOf("post", "+") ||
                    node.resourceId in setOf("composer_write", "composer_fab", "tweet_fab", "new_tweet", "fab"))
        }
        // Never treat a generic Post button in a draft as a navigation control.
        return choices.singleOrNull()?.let { AgentAction.Tap(it.id) }
    }

    fun submit(nodes: List<UiNode>, post: Boolean): AgentAction.Tap? {
        val labels = if (post) setOf("post", "post now", "publish", "tweet") else
            setOf("send", "send message", "send button", "enviar", "enviar mensaje")
        val node = nodes.singleOrNull { node ->
            !node.editable && node.clickable && node.enabled &&
                (listOf(node.text, node.contentDescription).any { it.trim().lowercase() in labels } ||
                    !post && node.resourceId in setOf("send", "send_button", "send_target") && node.label.isBlank())
        } ?: return null
        if (post && (!isPostEditor(nodes) || node.packageName != "com.twitter.android" ||
                nodes.none { it.editable && !it.isSearch() && it.windowId == node.windowId &&
                    it.packageName == node.packageName })) return null
        if (!post && nodes.none { it.enabled && it.editable && !it.isSearch() && it.windowId == node.windowId &&
                it.packageName == node.packageName }) return null
        return AgentAction.Tap(node.id)
    }

    private fun UiNode.isSearch() = listOf(resourceId, contentDescription, if (inputValue.isBlank()) label else "").any { it.contains("search", true) }
    private fun UiNode.isMessage() = resourceId == "entry" || listOf(label, contentDescription).any {
        it.equals("message", true) || it.equals("mensaje", true)
    }
}
