package dev.skyfall.core

object FastPath {
    private val clauseSplit = Regex(
        """\s+(?:and then|then)\s+|\s+and\s+(?=(?:tap|press|click|touch|hit|open|launch|start|scroll|swipe|go|type|enter|write)\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val backPattern = Regex(
        """^(?:please\s+)?(?:go\s+back|press\s+back|navigate\s+back|back)$""",
        RegexOption.IGNORE_CASE,
    )
    private val scrollPattern = Regex(
        """^(?:please\s+)?(?:scroll|swipe)\s+(up|down)$""",
        RegexOption.IGNORE_CASE,
    )
    private val openPattern = Regex(
        """^(?:please\s+)?(?:open|launch|start)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val typeHead = Regex(
        """^(?:please\s+)?(?:type|enter|write)\s+""",
        RegexOption.IGNORE_CASE,
    )
    private val typeSep = Regex(
        """\s+(?:into|in|on)\s+(?:the\s+)?""",
        RegexOption.IGNORE_CASE,
    )
    private val tapPattern = Regex(
        """^(?:please\s+)?(?:tap|press|click|touch|hit)\s+(?:on\s+)?(?:the\s+)?(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val screenQuestion = Regex(
        """^(?:what(?:'s| is) on (?:this|the) screen|describe (?:this|the) screen)\??$""",
        RegexOption.IGNORE_CASE,
    )
    private val visualCue = Regex(
        """\b(?:color|colour|photo|picture|image|look)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val connector = Regex("""\b(?:and|then)\b""", RegexOption.IGNORE_CASE)

    fun splitClauses(utterance: String): List<String> {
        val trimmed = utterance.trim()
        if (trimmed.isEmpty()) return emptyList()
        return trimmed.split(clauseSplit).map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun isScreenQuestion(utterance: String): Boolean {
        val collapsed = collapse(utterance).trimEnd('.', '!', '?').trim()
        return screenQuestion.matches(collapsed) || screenQuestion.matches("$collapsed?")
    }

    fun needsPixels(utterance: String, nodes: List<UiNode>): Boolean {
        if (!isScreenQuestion(utterance) && !visualCue.containsMatchIn(utterance)) return false
        val thin = nodes.count { it.label.isNotBlank() } < 2
        return thin || visualCue.containsMatchIn(utterance)
    }

    fun match(utterance: String, nodes: List<UiNode>): AgentAction? {
        val collapsed = collapse(utterance).trimEnd('.', '!', '?').trim()
        if (collapsed.isEmpty() || isScreenQuestion(collapsed)) return null

        if (backPattern.matches(collapsed)) return AgentAction.Back

        scrollPattern.matchEntire(collapsed)?.let { match ->
            return AgentAction.Scroll(match.groupValues[1].lowercase())
        }

        openPattern.matchEntire(collapsed)?.let { match ->
            val name = stripAppFluff(match.groupValues[1])
            SettingsIntents.resolve(name)?.let { return AgentAction.OpenSettings(it) }
            if (name.isBlank() || connector.containsMatchIn(name)) return null
            return AgentAction.OpenApp(name)
        }

        if (typeHead.containsMatchIn(collapsed)) {
            val rest = typeHead.replace(collapsed, "")
            val sep = typeSep.findAll(rest).lastOrNull() ?: return null
            val text = rest.substring(0, sep.range.first).trim().trim('"', '\'')
            val target = rest.substring(sep.range.last + 1).trim().trim('"', '\'')
            if (text.isEmpty() || target.isEmpty()) return null
            val node = bestNode(target, nodes, editableOnly = true) ?: return null
            return AgentAction.Type(node.id, text)
        }

        tapPattern.matchEntire(collapsed)?.let { match ->
            val node = bestNode(match.groupValues[1], nodes, editableOnly = false) ?: return null
            return AgentAction.Tap(node.id)
        }

        return null
    }

    fun bestNode(query: String, nodes: List<UiNode>, editableOnly: Boolean): UiNode? {
        val q = norm(query)
        if (q.isBlank()) return null
        val pool = if (editableOnly) nodes.filter { it.editable } else nodes
        data class Hit(val quality: Int, val node: UiNode)
        val hits = pool.mapNotNull { node ->
            val labels = listOf(node.text, node.contentDescription).map { norm(it) }.filter { it.isNotBlank() }
            var quality = 0
            for (label in labels) {
                val score = scoreLabel(label, q)
                if (score > quality) quality = score
            }
            if (quality == 0) null else Hit(quality, node)
        }
        if (hits.isEmpty()) return null
        val top = hits.maxOf { it.quality }
        var winners = hits.filter { it.quality == top }
        val clickable = winners.filter { it.node.clickable || it.node.editable }
        if (clickable.isNotEmpty() && (clickable.size == 1 || top >= 90)) winners = clickable
        val distinctIds = winners.map { it.node.id }.distinct()
        if (distinctIds.size > 1 && top < 100) return null
        return winners.maxBy { if (it.node.clickable || it.node.editable) 1 else 0 }.node
    }

    private fun scoreLabel(label: String, query: String): Int = when {
        label == query -> 100
        label == "${query}s" || label == "${query}es" -> 96
        label.startsWith("$query ") && suffixWord(label.removePrefix("$query ")) -> 92
        label.startsWith(query) && label.length <= query.length + 3 -> 90
        query.startsWith(label) && label.length >= 4 -> 80
        query.length >= 3 && label.split(" ").any { it == query || it == "${query}s" } -> 70
        query.length >= 3 && label.contains(query) -> 60
        else -> 0
    }

    private fun suffixWord(rest: String): Boolean {
        val first = rest.substringBefore(' ')
        return first in setOf("tab", "button", "icon", "page", "screen")
    }

    private fun stripAppFluff(name: String): String {
        var value = name.trim()
        value = Regex("""^the\s+""", RegexOption.IGNORE_CASE).replace(value, "")
        value = Regex("""\s+app$""", RegexOption.IGNORE_CASE).replace(value, "")
        return value.trim()
    }

    private fun collapse(value: String): String = value.trim().replace(Regex("\\s+"), " ")

    private fun norm(value: String): String = value.lowercase()
        .replace("&", " and ")
        .replace(Regex("[^a-z0-9]+"), " ")
        .trim()
        .replace(Regex(" +"), " ")
}
