package dev.skyfall.core

object FastPath {
    private val clauseSplit = Regex(
        """\s+(?:and then|then)\s+|\s+and\s+(?=(?:tap|press|click|touch|hit|open|launch|start|scroll|swipe|go|type|enter|write|say|dictate|activate|turn|create|add)\b)""",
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
    private val openAnd = Regex(
        """^(?:please\s+)?((?:open|launch|start)\s+.+?)\s+and\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val verbHead = Regex(
        """^(?:open|launch|start|tap|press|click|touch|hit|type|enter|write|scroll|swipe|go)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val tapPattern = Regex(
        """^(?:please\s+)?(?:tap|press|click|touch|hit)\s+(?:on\s+)?(?:the\s+)?(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val sendPattern = Regex(
        """^(?:please\s+)?(?:(?:tap|press|click|touch|hit)\s+(?:on\s+)?(?:the\s+)?)?send(?:\s+(?:it|the message|a message|message))?(?:\s+button)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val publishPattern = Regex(
        """^(?:please )?(?:(?:tap|press|click|touch|hit) (?:on )?(?:the )?)?(?:post|publish|tweet)(?: it| now)?(?: button)?$""", RegexOption.IGNORE_CASE,
    )
    private val eventPattern = Regex(
        """^(?:please )?(?:create|add|start|schedule|make|open) (?:(?:a|an) )?(?:new )?(?:calendar )?event$""", RegexOption.IGNORE_CASE,
    )
    private val changeTab = Regex("""^(?:change|switch|go) to (?:the )?(.+)$""", RegexOption.IGNORE_CASE)
    private val show = Regex("""^(?:please )?(?:show(?: me)?|take me to) (?:the )?(.+)$""", RegexOption.IGNORE_CASE)
    private val connector = Regex("""\b(?:and|then)\b""", RegexOption.IGNORE_CASE)

    private val writePost = Regex(
        """^(?:please\s+)?(?:write|compose)\s+(?:a\s+)?post\s+on\s+(.+?)\s+saying\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val writePostBare = Regex(
        """^(?:please\s+)?(?:write|compose)\s+(?:a\s+)?post\s+on\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    fun splitClauses(utterance: String): List<String> {
        val trimmed = collapse(utterance)
        if (trimmed.isEmpty()) return emptyList()
        postSteps(trimmed)?.let { return it }
        if (isScreenQuestion(trimmed) || wholeSettings(trimmed)) return listOf(trimmed)
        if (DraftCommands.isType(trimmed)) return DraftCommands.split(trimmed)
        val split = clauseSplit.find(trimmed)
        if (split != null) {
            val left = trimmed.take(split.range.first).trimEnd(',', ' ')
            return (splitOpenAnd(left) ?: listOf(left)) + splitClauses(trimmed.substring(split.range.last + 1))
        }
        return splitOpenAnd(trimmed) ?: listOf(trimmed)
    }

    fun isScreenQuestion(utterance: String) = ScreenQuestions.isQuestion(utterance)
    fun needsPixels(utterance: String, nodes: List<UiNode>) = ScreenQuestions.needsPixels(utterance, nodes)
    fun isSend(clause: String) = sendPattern.matches(collapse(clause).trimEnd('.', '!', '?'))
    fun isPost(clause: String) = publishPattern.matches(collapse(clause).trimEnd('.', '!', '?'))

    fun match(utterance: String, nodes: List<UiNode>): AgentAction? {
        val collapsed = collapse(utterance).trimEnd('.', '!', '?').trim()
        if (collapsed.isEmpty() || isScreenQuestion(collapsed)) return null

        when (collapsed.lowercase()) {
            "open my calendar", "show my calendar", "show calendar", "open google calendar",
            "show google calendar", "go to my calendar", "open the calendar", "go to calendar",
            "abre el calendario", "abre mi calendario", "abre calendario", "muestra mi calendario" ->
                return AgentAction.OpenApp("Calendar")
            "abre las alarmas" -> return AgentAction.OpenPage(AgentAction.Page.ALARMS)
            "abre bluetooth" -> return AgentAction.OpenSettings(SettingsIntents.BLUETOOTH)
            "crea un evento" -> return AgentAction.OpenPage(AgentAction.Page.EVENT)
        }

        if (backPattern.matches(collapsed)) return AgentAction.Back
        if (StopwatchCommands.isControl(collapsed)) return StopwatchCommands.match(collapsed, nodes)
        if (AlarmTargets.isRequest(collapsed)) return AlarmTargets.match(collapsed, nodes)
        if (ChatTargets.isChatRequest(collapsed)) return ChatTargets.match(collapsed, nodes)
        if (eventPattern.matches(collapsed)) return AgentAction.OpenPage(AgentAction.Page.EVENT)
        if (DraftCommands.isCompose(collapsed)) return DraftCommands.composer(nodes)
        if (isSend(collapsed) || isPost(collapsed)) return DraftCommands.submit(nodes, isPost(collapsed))
        if (DraftCommands.isType(collapsed)) return DraftCommands.match(utterance, nodes)
        show.matchEntire(collapsed)?.let { match ->
            val name = norm(match.groupValues[1])
            val node = nodes.singleOrNull { it.enabled && it.clickable && name.isNotEmpty() &&
                (norm(it.label) == name || norm(it.contentDescription) == name) } ?: return null
            return AgentAction.Tap(node.id)
        }
        changeTab.matchEntire(collapsed)?.let { match ->
            val target = match.groupValues[1].lowercase()
            val clock = nodes.any { it.packageName.endsWith(".deskclock") }
            val name = if (clock && target in setOf("work lock", "world clock")) "world clock" else target
            return visibleTap(name, nodes)
        }

        scrollPattern.matchEntire(collapsed)?.let { match ->
            return AgentAction.Scroll(match.groupValues[1].lowercase())
        }

        tapPattern.matchEntire(collapsed)?.let { match ->
            val node = bestNode(match.groupValues[1], nodes, editableOnly = false) ?: return null
            return AgentAction.Tap(node.id)
        }

        openPattern.matchEntire(collapsed)?.let { match ->
            val name = stripAppFluff(match.groupValues[1])
            if (name.equals("alarm clock", true)) return AgentAction.OpenPage(AgentAction.Page.ALARMS)
            if (isAppName(name)) return AgentAction.OpenApp(name)
            SettingsIntents.resolve(name)?.let { return AgentAction.OpenSettings(it) }
            if (name.isBlank() || connector.containsMatchIn(name)) return null
            val query = targetQuery(name)
            val node = bestNode(query, navigationTargets(nodes), editableOnly = false)
            val label = node?.let { norm(it.label) }.orEmpty()
            val exactWord = node != null && label == query && !query.contains(" ")
            // A tab or a list row is on this screen. An exact app name ("Settings", "X")
            // still launches the app, even when its icon is visible.
            val onScreenControl = node?.role == "tab" || node?.role == "item"
            if (node != null && (node.clickable || node.editable) && (!exactWord || onScreenControl)) {
                return AgentAction.Tap(node.id)
            }
            return AgentAction.OpenApp(name)
        }

        return null
    }

    fun isAppName(name: String) = name.lowercase() in setOf("whatsapp", "calendar", "x", "settings")

    fun draftText(utterance: String): String? = DraftCommands.text(utterance)

    /** App name from "open X", used when Andy has to choose the launch. */
    fun openName(utterance: String): String? {
        val collapsed = collapse(utterance).trimEnd('.', '!', '?').trim()
        val match = openPattern.matchEntire(collapsed) ?: return null
        val name = stripAppFluff(match.groupValues[1])
        if (name.isBlank() || connector.containsMatchIn(name)) return null
        if (SettingsIntents.resolve(name) != null) return null
        return name
    }

    // A command in the composer or an earlier chat bubble may contain the app
    // name verbatim. Neither is a launcher or a navigation control.
    private fun navigationTargets(nodes: List<UiNode>) =
        nodes.filterNot { it.editable || it.packageName == "dev.skyfall" }

    fun visibleTap(name: String, nodes: List<UiNode>): AgentAction.Tap? {
        val query = targetQuery(stripAppFluff(name))
        val node = bestNode(query, navigationTargets(nodes), editableOnly = false) ?: return null
        if (!node.clickable && !node.editable) return null
        return AgentAction.Tap(node.id)
    }

    fun bestNode(query: String, nodes: List<UiNode>, editableOnly: Boolean): UiNode? {
        val normalized = targetQuery(query)
        if (normalized in setOf("clock", "world clock", "alarms", "alarm", "stopwatch", "timer", "timers", "bedtime")) {
            val name = normalized.removePrefix("world ").removeSuffix("s")
            val tab = nodes.singleOrNull { it.enabled && it.role == "tab" &&
                norm(it.label).removePrefix("world ").removeSuffix(" tab").removeSuffix("s") == name }
            if (tab != null && !editableOnly) return tab
        }
        val variants = queryVariants(normalized)
        if (variants.all { it.isBlank() }) return null
        val pool = nodes.filter { it.enabled && (!editableOnly || it.editable) }
        data class Hit(val quality: Int, val node: UiNode)
        val hits = pool.mapNotNull { node ->
            val labels = listOf(node.text, node.contentDescription, node.label)
                .map { norm(it) }
                .filter { it.isNotBlank() }
                .distinct()
            var quality = 0
            for (label in labels) {
                for (variant in variants) {
                    val score = scoreLabel(label, variant)
                    if (score > quality) quality = score
                }
            }
            if (quality == 0) null else Hit(quality, node)
        }
        if (hits.isEmpty()) return null
        val top = hits.maxOf { it.quality }
        var winners = hits.filter { it.quality == top }
        val clickable = winners.filter { it.node.clickable || it.node.editable }
        if (clickable.isNotEmpty() && (clickable.size == 1 || top >= 90)) winners = clickable
        val distinctIds = winners.map { it.node.id }.distinct()
        if (distinctIds.size > 1) {
            val tab = winners.singleOrNull { it.node.role == "tab" }
            return tab?.node
        }
        return winners.maxBy { if (it.node.clickable || it.node.editable) 1 else 0 }.node
    }

    /** "write a post on X saying …" is open, then compose, then draft. Publication needs its own command. */
    private fun postSteps(utterance: String): List<String>? {
        writePost.matchEntire(utterance)?.let { match ->
            val app = match.groupValues[1].trim()
            val text = match.groupValues[2].trim()
            if (app.isBlank() || text.isBlank()) return null
            val words = text.removeSurrounding("\"")
            return listOf("open $app", "tap compose", "type \"$words\"")
        }
        writePostBare.matchEntire(utterance)?.let { match ->
            val app = match.groupValues[1].trim()
            if (app.isBlank()) return null
            return listOf("open $app", "tap compose")
        }
        return null
    }

    private fun queryVariants(query: String): List<String> = when (query) {
        "world clock" -> listOf("world clock", "clock")
        "compose" -> listOf("compose", "new post")
        else -> listOf(query)
    }

    private fun splitOpenAnd(utterance: String): List<String>? {
        val match = openAnd.matchEntire(utterance) ?: return null
        val left = match.groupValues[1].trim()
        val rightRaw = match.groupValues[2].trim()
        if (wholeSettings(utterance) || wholeSettings(left)) return null
        val right = if (verbHead.containsMatchIn(rightRaw)) rightRaw else "open $rightRaw"
        return listOf(left) + (splitOpenAnd(right) ?: listOf(right))
    }

    private fun wholeSettings(utterance: String): Boolean {
        val match = openPattern.matchEntire(utterance) ?: return false
        return SettingsIntents.resolve(stripAppFluff(match.groupValues[1])) != null
    }

    private fun scoreLabel(label: String, query: String): Int {
        if (label.isEmpty() || query.isEmpty()) return 0
        val direct = when {
            label == query -> 100
            label == plural(query) || query == plural(label) -> 96
            label.startsWith("$query ") && suffixWord(label.removePrefix("$query ")) -> 92
            label.startsWith(query) && label.length <= query.length + 3 -> 90
            query.startsWith(label) && label.length >= 4 && query.length <= label.length + 8 -> 80
            else -> 0
        }
        if (direct > 0) return direct
        val words = label.split(" ")
        val queryWords = query.split(" ")
        if (query.length >= 4 && levenshtein(label, query) == 1) return 88
        if (queryWords.size == 1 && query.length >= 4) {
            val near = words.filter { it.length >= 4 }.any { levenshtein(it, query) == 1 }
            if (near) return 84
        }
        if (queryWords.size == 1 && query.length >= 3 && words.any { it == query || it == plural(query) }) return 70
        if (queryWords.size > 1 && words.size == 1 && label.length >= 4 && queryWords.any { it == label }) return 78
        if (query.length >= 3 && label.contains(query)) return 60
        return 0
    }

    private fun plural(word: String): String = when {
        word.endsWith("s") -> word
        word.endsWith("ch") || word.endsWith("sh") || word.endsWith("x") -> "${word}es"
        else -> "${word}s"
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > 1) return 2
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in a.indices) {
            cur[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] == b[j]) 0 else 1
                cur[j + 1] = minOf(cur[j] + 1, prev[j + 1] + 1, prev[j] + cost)
            }
            for (j in prev.indices) prev[j] = cur[j]
        }
        return prev[b.length]
    }

    private fun suffixWord(rest: String): Boolean {
        val first = rest.substringBefore(' ')
        return first in setOf("tab", "button", "icon", "page", "screen")
    }

    private fun targetQuery(raw: String): String {
        var value = norm(raw)
        if (value.removePrefix("the ") == "menu") return "menu"
        value = value.replace(Regex("""\s+s\b"""), " ")
        value = value.replace(Regex("""\b(?:chat|conversation|contact|tab|button|icon|menu)\b"""), " ")
        value = value.replace(Regex("""^(?:the|a|an)\s+"""), "")
        return value.trim().replace(Regex(" +"), " ")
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
