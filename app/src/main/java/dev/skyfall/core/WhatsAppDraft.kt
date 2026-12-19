package dev.skyfall.core

/** One recipient and one literal draft. Never feed message text back through command parsing. */
object WhatsAppDraft {
    private const val PACKAGE = "com.whatsapp"
    private const val INTRO = """^(?:(?:can|could|would)\s+you\s+)?(?:please,?\s+)?(?:tell|message)\b"""
    private val request = Regex(INTRO, RegexOption.IGNORE_CASE)
    private val app = Regex("""\bwhats\s*app\b""", RegexOption.IGNORE_CASE)
    private val prefix = Regex(
        INTRO + """ +(.{1,59}?) +on +whats *app[:,]? +""",
        RegexOption.IGNORE_CASE,
    )
    private val name = Regex("""\p{L}[\p{L}\p{M}]*(?:[ ’'-]\p{L}[\p{L}\p{M}]*)*""")
    private val ambiguous = Regex(
        """\b(?:me|him|her|them|everyone|and|or|then|on|to|group|chat|whatsapp|tell|message|send|type|tap|open)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val chain = Regex(
        """(?:^|\b(?:and|then) +|[,.!?;] *)(?:please +)?(?:tap|press|click|type|dictate|send|open|launch|""" +
            """swipe|scroll|post|publish|delete|pay|tell|message|go +(?:back|home)|start +(?:a +)?stopwatch)\b""" +
            """|\b(?:tap|openApp|send|type) *\(""",
        RegexOption.IGNORE_CASE,
    )
    private val unsafe = Regex("""[\p{Cc}\p{Zl}\p{Zp}\u202A-\u202E\u2066-\u2069]""")

    fun isRequest(utterance: String): Boolean =
        request.containsMatchIn(utterance.trimStart()) && app.containsMatchIn(utterance)

    fun parse(utterance: String): Request? {
        if (unsafe.containsMatchIn(utterance)) return null
        val words = utterance.trimStart(' ')
        val match = prefix.find(words) ?: return null
        val recipient = match.groupValues[1]
        if (!name.matches(recipient) || ambiguous.containsMatchIn(recipient)) return null
        val text = words.substring(match.range.last + 1)
        if (text.isBlank() || chain.containsMatchIn(text)) return null
        return Request(recipient, text)
    }

    data class Request(val recipient: String, val text: String) {
        fun match(nodes: List<UiNode>): AgentAction.Tap? {
            if (nodes.any { it.packageName != PACKAGE }) return null
            return ChatTargets.matchName(recipient, nodes)
        }

        /** The agent also checks the full selected row title before asking for this action. */
        fun draft(nodes: List<UiNode>): AgentAction.Type? {
            if (nodes.any { it.packageName != PACKAGE }) return null
            val title = nodes.singleOrNull { it.resourceId.substringAfterLast('/') == "conversation_contact_name" }
                ?.label?.trim() ?: return null
            if (!ChatTargets.matchesName(recipient, title) || !ChatTargets.matchesThread(title, nodes)) return null
            val field = nodes.single { it.editable }
            if (field.inputValue.isNotEmpty()) return null
            return AgentAction.Type(field.id, text)
        }
    }
}
