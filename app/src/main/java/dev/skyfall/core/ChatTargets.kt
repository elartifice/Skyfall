package dev.skyfall.core

import java.text.Normalizer

/** A chat command never searches inside a message, the row preview, or the user's draft. */
object ChatTargets {
    private val request = Regex(
        """(?:please |por favor )?(?:open|show|go to|tap|click|abre|abrir|toca) (?:on )?(?:(?:the|el|la) )?""" +
            """(?:whats ?app )?(.+?)(?: (?:in|on|en) whats ?app)?""",
    )
    private const val CHAT = "(?:chat|conversation|thread|conversación)"
    private val before = Regex("""(.+?) $CHAT""")
    private val after = Regex("""$CHAT (?:with |for |number |con |de |número )?(.+)""")
    private val position = Regex("""#?(\d{1,2})(?:st|nd|rd|th)?""")
    private val positions = listOf(
        listOf("first", "one", "primer", "primero", "primera"),
        listOf("second", "two", "segundo", "segunda"),
        listOf("third", "three", "tercero", "tercer", "tercera"),
        listOf("fourth", "four", "cuarto", "cuarta"),
        listOf("fifth", "five", "quinto", "quinta"),
        listOf("sixth", "six"), listOf("seventh", "seven"), listOf("eighth", "eight"),
        listOf("ninth", "nine"), listOf("tenth", "ten"),
    )
    private val packages = setOf("com.whatsapp", "com.whatsapp.w4b")
    private val rowIds = setOf("contact_row_container", "conversation_row_container", "conversations_row", "chat_row", "conversations_row_content")
    private val nameIds = setOf("conversations_row_contact_name", "conversation_row_name", "conversation_row_contact_name")
    private val groupIds = setOf("msg_from_tv", "group_icon", "group_photo")
    private val group = Regex("""(?i)\b(?:group|grupo|community|comunidad)\b|[&+]""")
    private val navigation = Regex(
        """(?i)(?:archived|archivados|archivadas|locked chats|chats bloqueados|chats|calls|updates|communities|""" +
            """search|ask meta ai or search|new chat|all|unread|favorites|groups|whatsapp)(?:\s*\(?\d+\)?)?""",
    )

    private data class Row(val node: UiNode, val title: String, val selectable: Boolean)

    fun isChatRequest(clause: String): Boolean = target(clause) != null

    internal fun namedRecipient(clause: String): String? = target(clause)?.takeUnless { value ->
        position.matches(value) || positions.any { value in it }
    }

    fun match(clause: String, nodes: List<UiNode>): AgentAction.Tap? {
        val phrase = target(clause) ?: return null
        val ordinal = position.matchEntire(phrase)?.groupValues?.get(1)?.toIntOrNull()
            ?: positions.indexOfFirst { phrase in it }.takeIf { it >= 0 }?.plus(1)
            ?: return matchName(phrase, nodes)
        val rows = rows(nodes)
        // Groups still occupy a position. Filtering them out would open the wrong person.
        return select(rows.getOrNull(ordinal - 1), rows)
    }

    /** A dictated recipient is a name only. Never reinterpret it as a position or command. */
    fun matchName(name: String, nodes: List<UiNode>): AgentAction.Tap? {
        val rows = rows(nodes)
        val recipient = spoken(name)
        if (recipient.isBlank()) return null
        val row = rows.singleOrNull { hasName(it.title, recipient) }
        return select(row, rows)
    }

    internal fun matchesName(name: String, title: String): Boolean = hasName(title, spoken(name))

    private fun hasName(title: String, recipient: String): Boolean {
        val full = spoken(title)
        return full == recipient || full.startsWith("$recipient ")
    }

    private fun select(row: Row?, rows: List<Row>): AgentAction.Tap? {
        if (row == null || !row.selectable) return null
        // A subsequent thread header cannot distinguish two identical contact names.
        if (rows.count { it.title.equals(row.title, true) } != 1) return null
        return AgentAction.Tap(row.node.id)
    }

    /** Return the complete visible title, even when the request contained only a first name. */
    fun titleFor(nodeId: Int, nodes: List<UiNode>): String? =
        rows(nodes).singleOrNull { it.node.id == nodeId && it.selectable }?.title

    internal fun isWhatsApp(pkg: String) = pkg in packages

    internal fun isEntry(pkg: String, resourceId: String) =
        pkg in packages && resourceId.substringAfterLast('/') == "entry"

    // A parent can keep the same bounds and accessibility label as its child title changes.
    // Preserve visible order for ordinals and reject newly ambiguous names before tapping.
    internal fun sameRow(old: UiNode, before: List<UiNode>, fresh: UiNode, after: List<UiNode>): Boolean {
        val original = rows(before)
        val row = original.singleOrNull { it.node.id == old.id }
            ?: return old.resource !in rowIds && old.resource !in nameIds
        val current = rows(after)
        val rebound = current.singleOrNull { it.node.id == fresh.id } ?: return false
        return row.selectable && row.title == rebound.title && select(rebound, current) != null &&
            original.map { it.title } == current.map { it.title }
    }

    internal fun sameThread(target: UiNode, before: List<UiNode>, after: List<UiNode>): Boolean {
        val title = before.singleOrNull { it.resource == "conversation_contact_name" }?.label ?: return false
        return listOf(before, after).all { nodes ->
            matchesThread(title, nodes) && nodes.any { it.editable && it.windowId == target.windowId &&
                it.packageName == target.packageName }
        }
    }

    /** For a chained write, require the actual thread header and composer in the same app. */
    fun matchesThread(title: String, nodes: List<UiNode>): Boolean {
        if (title.isBlank() || title.length >= 60 || title.endsWith("…") || title.endsWith("...")) return false
        val header = nodes.singleOrNull { it.resource == "conversation_contact_name" } ?: return false
        if (header.packageName !in packages || header.editable || !header.label.trim().equals(title.trim(), true)) return false
        val field = nodes.singleOrNull { it.editable } ?: return false
        return field.enabled && field.packageName == header.packageName && field.windowId == header.windowId &&
            field.resource == "entry" && nodes.none { it.resource in rowIds || it.resource in nameIds }
    }

    private fun target(clause: String): String? {
        val words = clause.lowercase().replace('’', '\'').trim().trimEnd('.', '?', '!').replace(Regex("""\s+"""), " ")
        val value = request.matchEntire(words)?.groupValues?.get(1) ?: return null
        val match = before.matchEntire(value) ?: after.matchEntire(value) ?: return null
        return match.groupValues[1].removeSuffix("'s").removeSuffix(" s").trim()
            .takeUnless { it in setOf("new", "a new", "nuevo", "un nuevo") }
    }

    private fun spoken(name: String): String {
        val normalized = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "").replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        // Speech recognition often renders Marc as Mark. Other near spellings are not guesses we can make.
        return normalized.replaceFirst(Regex("""^mar[ck]s?\b"""), "marc")
    }

    private val UiNode.resource get() = resourceId.substringAfterLast('/')

    private fun rows(nodes: List<UiNode>): List<Row> {
        val apps = nodes.map { it.packageName }.filter { it.isNotBlank() }.distinct()
        if (apps.size > 1 || apps.any { it !in packages }) return emptyList()
        if (nodes.map { it.windowId }.distinct().size > 1) return emptyList()
        if (nodes.any { it.resource == "conversation_contact_name" || it.resource == "entry" }) return emptyList()

        val titles = nodes.filter { it.resource in nameIds && !it.editable }
        val candidates = nodes.filter { node ->
            node.clickable && !node.editable && !node.scrollable &&
                (node.resource in rowIds || node.resource.isEmpty() && (node.role == "item" || titles.isNotEmpty()))
        }
        val rows = when {
            titles.isNotEmpty() -> {
                // Only the clickable row matters. Nested non-clickable containers can share its bounds.
                // The avatar beside the title opens a profile and must never be treated as a row.
                val tagged = titles.map { title ->
                    val enclosing = candidates.filter { it.contains(title) }
                    val parents = enclosing.filter { it.resource in rowIds }.ifEmpty { enclosing }
                    val row = parents.singleOrNull() ?: title.takeIf { it.clickable && parents.isEmpty() }
                        ?: return emptyList()
                    row to title.label.trim()
                }
                // A clipped/missing title must not shift the ordinal of later rows.
                if (candidates.any { row -> row.resource in rowIds && tagged.none { it.first == row } }) return emptyList()
                if (tagged.distinctBy { it.first.id }.size != tagged.size) return emptyList()
                tagged
            }
            candidates.isNotEmpty() -> candidates.map { it to it.firstLabel() }
            // Some accessibility providers supply only a list of anonymous clickable labels.
            apps.isEmpty() -> nodes.filter {
                it.clickable && !it.editable && !it.scrollable && it.resource.isEmpty() && it.role == "button"
            }.map { it to it.firstLabel() }
            else -> emptyList()
        }
        return rows.filterNot { (_, title) -> navigation.matches(title) }
            .sortedBy { it.first.bounds.top }
            .map { (node, title) ->
                val grouped = group.containsMatchIn(title) ||
                    group.containsMatchIn(node.contentDescription.substringBefore(',')) ||
                    nodes.any { it.resource in groupIds && node.contains(it) }
                Row(node, title, node.enabled && title.isNotBlank() && !grouped)
            }
    }

    private fun UiNode.firstLabel() = label.substringBefore(" · ").substringBefore('\n').substringBefore(',').trim()

    private fun UiNode.contains(child: UiNode): Boolean {
        if (bounds.isEmpty || child.bounds.isEmpty) return firstLabel().equals(child.label.trim(), ignoreCase = true)
        return bounds.left <= child.bounds.left && bounds.right >= child.bounds.right &&
            bounds.top <= child.bounds.top && bounds.bottom >= child.bounds.bottom
    }
}
