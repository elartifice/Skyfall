package dev.skyfall.core

object UiTreeCompactor {
    /** How many lines a model is shown. The deterministic path always sees every node. */
    const val PROMPT_MAX_NODES = 40
    private const val LABEL_CHARS = 80
    private const val MAX_PARTS = 6

    private val containers = setOf(
        "FrameLayout",
        "LinearLayout",
        "RelativeLayout",
        "ViewGroup",
        "ConstraintLayout",
        "ScrollView",
        "HorizontalScrollView",
        "NestedScrollView",
        "RecyclerView",
        "ListView",
        "GridView",
        "ViewPager",
        "ViewPager2",
        "CoordinatorLayout",
        "DrawerLayout",
        "Toolbar",
        "ActionBar",
        "ContentFrameLayout",
    )

    /**
     * Keeps what can be acted on or read, in tree order, with nothing cut off.
     * [maxNodes] is only for tests. A cap here used to drop whatever an app
     * draws last, which is the message field, Send, and the bottom tabs.
     */
    fun compact(root: RawNode?, maxNodes: Int = Int.MAX_VALUE): List<UiNode> {
        if (root == null || maxNodes <= 0) return emptyList()
        val kept = ArrayList<UiNode>()
        fun visit(node: RawNode, ancestorLabel: String?) {
            if (kept.size >= maxNodes) return
            if (!node.visible) {
                node.children.forEach { visit(it, ancestorLabel) }
                return
            }
            val parts = partsOf(node)
            val text = parts.joinToString(" ")
            val label = text.ifBlank { collapse(node.contentDescription) }
            val covered = !node.clickable && !node.editable && !node.scrollable &&
                ancestorLabel != null &&
                label.isNotBlank() &&
                ancestorLabel.contains(label.lowercase())
            val keep = !covered && shouldKeep(node)
            if (keep) {
                kept += UiNode(
                    id = kept.size + 1,
                    className = shortClass(node.className),
                    text = text.take(LABEL_CHARS),
                    contentDescription = collapse(node.contentDescription).take(LABEL_CHARS),
                    clickable = node.clickable,
                    editable = node.editable,
                    scrollable = node.scrollable,
                    packageName = node.packageName,
                    sourceKey = node.sourceKey,
                    parts = parts.take(MAX_PARTS).map { it.take(LABEL_CHARS) },
                    viewId = node.viewId,
                    bounds = node.bounds,
                    selected = node.selected,
                    focused = node.focused,
                    checked = node.checked,
                )
            }
            val next = if (keep && label.isNotBlank()) label.lowercase() else ancestorLabel
            node.children.forEach { visit(it, next) }
        }
        visit(root, null)
        return kept
    }

    /**
     * The screen as a model reads it: a header, then one line per element.
     *
     *     app: WhatsApp · keyboard up
     *     [3] item "Marc" — 12:41, how are you
     *     [9] field "Message" {focused}
     *
     * Ids are the node ids, so a reply of `tap 3` needs no translation. When the
     * screen has more than [maxNodes] elements, fields and labelled controls stay
     * and plain text goes first.
     */
    fun serialize(screen: Screen, maxNodes: Int = PROMPT_MAX_NODES): String {
        val shown = shown(screen, maxNodes)
        return buildString {
            val app = screen.appLabel.ifBlank { screen.packageName }
            if (app.isNotBlank()) {
                append("app: ").append(app)
                if (screen.keyboardUp) append(" · keyboard up")
                append('\n')
            }
            shown.forEachIndexed { index, node ->
                if (index > 0) append('\n')
                append(line(node))
            }
        }
    }

    /** The elements a model is shown, and so the only ids it may answer with. */
    fun shown(screen: Screen, maxNodes: Int = PROMPT_MAX_NODES): List<UiNode> {
        // An unnamed container is a line of prompt that says nothing. A field stays: "the only field" is information.
        val named = screen.nodes.filter { it.editable || it.label.isNotBlank() }
        if (named.size <= maxNodes) return named
        return named.sortedByDescending { priority(it) }.take(maxNodes).sortedBy { it.id }
    }

    fun line(node: UiNode): String = buildString {
        append('[').append(node.id).append("] ").append(node.role)
        val title = sanitize(node.title)
        if (title.isNotBlank()) append(" \"").append(title).append('"')
        val rest = node.parts.drop(1).joinToString(", ") { sanitize(it) }
        if (rest.isNotBlank()) append(" — ").append(rest.take(LABEL_CHARS))
        val state = buildList {
            if (node.selected) add("selected")
            if (node.focused) add("focused")
            when (node.checked) {
                true -> add("on")
                false -> add("off")
                null -> Unit
            }
        }
        if (state.isNotEmpty()) append(" {").append(state.joinToString(", ")).append('}')
    }

    fun shouldKeep(node: RawNode): Boolean {
        if (!node.visible) return false
        if (node.clickable || node.editable || node.scrollable) return true
        val hasLabel = node.text.isNotBlank() || node.contentDescription.isNotBlank()
        return hasLabel && shortClass(node.className) !in containers
    }

    private fun priority(node: UiNode): Int = when {
        node.editable -> 3
        node.clickable && node.label.isNotBlank() -> 2
        node.label.isNotBlank() -> 1
        else -> 0
    }

    /**
     * A tab or a list row is often a clickable parent whose words sit on
     * non-clickable children. Those words become the parent's parts. A child
     * that is clickable itself (a row's Like button) keeps its own words.
     *
     * Words the user can see come first. A hidden child still counts, last:
     * a Material bottom tab keeps a second, hidden copy of its label, and on
     * some screens that copy is the only one the tree reports.
     */
    private fun partsOf(node: RawNode): List<String> {
        val own = collapse(node.text)
        if (own.isNotBlank()) return listOf(own)
        if (!node.clickable && !node.editable) return emptyList()
        val seen = ArrayList<String>()
        val hidden = ArrayList<String>()
        fun walk(child: RawNode) {
            if (child.clickable || child.editable) return
            val words = collapse(child.text).ifBlank { collapse(child.contentDescription) }
            if (words.isNotBlank()) (if (child.visible) seen else hidden) += words
            child.children.forEach { walk(it) }
        }
        node.children.forEach { walk(it) }
        return (seen + hidden).distinctBy { it.lowercase() }
    }

    private fun shortClass(className: String): String =
        className.substringAfterLast('.').substringAfterLast('$').ifBlank { "View" }

    private fun collapse(value: String): String = value.replace(Regex("\\s+"), " ").trim()

    private fun sanitize(label: String): String = collapse(label).replace('"', '\'').take(LABEL_CHARS)
}
