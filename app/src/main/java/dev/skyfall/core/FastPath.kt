package dev.skyfall.core

object FastPath {
    private val split = Regex(
        """(?i)\s+(?:and then|then)\s+|\s+and\s+(?=(?:tap|press|click|touch|hit|open|launch|start|scroll|swipe|go|type|enter|write)\b)""",
    )
    private val back = Regex("""(?i)(?:go |press |navigate )?back""")
    private val scroll = Regex("""(?i)(?:scroll|swipe) (up|down)""")
    private val open = Regex("""(?i)(?:open|launch|start) (?:the )?(.+?)(?: app)?""")
    private val tap = Regex("""(?i)(?:tap|press|click|touch|hit|go to) (?:on )?(?:the )?(.+)""")
    private val send = Regex("""(?i)(?:(?:tap|press|click|touch|hit) (?:on )?(?:the )?)?(?:send(?: (?:the )?message)?|enviar(?: mensaje)?)(?: button)?""")
    private val type = Regex("""(?is)^(?:please\s+)?(?:type|enter|write)\s+""")
    private val field = Regex("""(?i)\s+(?:into|in|on)\s+(?:the\s+)?""")
    private val screen = Regex("""(?i)(?:what(?:['’]s| is) on (?:my|this|the) screen|describe (?:my|this|the) screen|¿?qué hay en mi pantalla)""")
    private val pixels = Regex("""(?i)\b(?:color|colour|photo|picture|image|look)\b""")
    private val question = Regex("""(?i)^(?:what|which|who|why|when|where|how|describe|is|are|can you see|do you see|¿)\b""")

    // Dictation owns the rest of the utterance. Its contents cannot become another command.
    fun splitClauses(utterance: String): List<String> = buildList {
        var rest = utterance.trim()
        while (rest.isNotEmpty()) {
            val boundary = if (type.containsMatchIn(rest)) null else split.find(rest)
            if (boundary == null) {
                add(rest)
                break
            }
            add(rest.substring(0, boundary.range.first).trim())
            rest = rest.substring(boundary.range.last + 1).trim()
        }
    }

    private fun clean(value: String) = value.trim().replace(Regex("""\s+"""), " ")
        .trimEnd('.', '!', '?').replaceFirst(Regex("(?i)^please "), "")

    fun isScreenQuestion(utterance: String) = screen.matches(clean(utterance))

    fun isQuestion(utterance: String) = isScreenQuestion(utterance) || question.containsMatchIn(clean(utterance))

    fun needsPixels(utterance: String, nodes: List<UiNode>): Boolean =
        isQuestion(utterance) && (pixels.containsMatchIn(utterance) ||
            isScreenQuestion(utterance) && nodes.none { it.label.isNotBlank() })

    fun isWriteRequest(clause: String): Boolean =
        type.containsMatchIn(clause.trim()) || send.matches(clean(clause))

    fun match(utterance: String, nodes: List<UiNode>): AgentAction? {
        val clause = clean(utterance)
        if (clause.isEmpty() || isQuestion(clause)) return null
        if (back.matches(clause)) return AgentAction.Back
        scroll.matchEntire(clause)?.let { return AgentAction.Scroll(it.groupValues[1].lowercase()) }

        if (send.matches(clause)) {
            val button = nodes.singleOrNull { node ->
                node.clickable && !node.editable && node.packageName != "dev.skyfall" &&
                    (listOf(node.text, node.contentDescription).any {
                        norm(it) in setOf("send", "send message", "send button", "enviar", "enviar mensaje")
                    } || node.viewId in setOf("send", "send_button", "send_message"))
            }
            return button?.let { AgentAction.Tap(it.id) }
        }

        if (type.containsMatchIn(utterance.trim())) {
            val rest = type.replaceFirst(utterance.trim(), "")
            val fields = nodes.filter { it.editable && it.packageName != "dev.skyfall" }
            val sep = field.findAll(rest).lastOrNull()
            if (sep != null) {
                val target = rest.substring(sep.range.last + 1).trimEnd('.', '!', '?')
                val node = bestNode(target, fields, editableOnly = true)
                if (node != null) return typeInto(node, rest.substring(0, sep.range.first))
                if (target.lowercase() in setOf("search", "message", "email", "password")) return null
            }
            val editor = if (fields.any { it.packageName == AppRoutes.WHATSAPP }) {
                fields.singleOrNull(AppRoutes::messageField)
            } else {
                fields.singleOrNull { it.focused } ?: fields.singleOrNull()
            } ?: return null
            return typeInto(editor, rest)
        }

        open.matchEntire(clause)?.let {
            val name = it.groupValues[1].trim()
            SettingsIntents.resolve(name)?.let { intent -> return AgentAction.OpenSettings(intent) }
            if (name.isBlank() || Regex("""(?i)\b(?:and|then)\b""").containsMatchIn(name)) return null
            return AgentAction.OpenApp(name)
        }
        tap.matchEntire(clause)?.let {
            val node = bestNode(it.groupValues[1], nodes, editableOnly = false) ?: return null
            return AgentAction.Tap(node.id)
        }
        return null
    }

    private fun typeInto(editor: UiNode, content: String): AgentAction.Type? {
        val text = content.trim().removeSurrounding("\"")
        return if (text.isBlank()) null else AgentAction.Type(editor.id, text)
    }

    fun bestNode(query: String, nodes: List<UiNode>, editableOnly: Boolean): UiNode? {
        val q = norm(query)
        if (q.isEmpty()) return null
        val hits = nodes.filter { if (editableOnly) it.editable else it.clickable }
            .map { node ->
                val score = listOf(node.text, node.contentDescription, node.primaryLabel).maxOf {
                    val label = norm(it)
                    when {
                        label == q -> 4
                        label == q + "s" || label == q + "es" -> 3
                        label.startsWith("$q tab") || label.startsWith("$q button") -> 2
                        q.length >= 3 && label.startsWith("$q ") -> 1
                        else -> 0
                    }
                }
                node to score
            }
        val best = hits.maxOfOrNull { it.second } ?: return null
        return hits.singleOrNull { it.second == best && best > 0 }?.first
    }

    internal fun norm(value: String): String = value.lowercase().replace("&", " and ")
        .replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
}
