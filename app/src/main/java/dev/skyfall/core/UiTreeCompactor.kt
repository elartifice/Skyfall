package dev.skyfall.core

object UiTreeCompactor {
    const val DEFAULT_MAX_NODES = 48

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

    fun compact(root: RawNode?, maxNodes: Int = DEFAULT_MAX_NODES): List<UiNode> {
        if (root == null || maxNodes <= 0) return emptyList()
        val enriched = enrich(root)
        val kept = ArrayList<RawNode>()
        fun visit(node: RawNode, ancestorLabel: String?) {
            if (kept.size >= maxNodes) return
            if (!node.visible) {
                node.children.forEach { visit(it, ancestorLabel) }
                return
            }
            val label = displayLabel(node)
            val covered = !node.clickable && !node.editable && !node.scrollable &&
                ancestorLabel != null &&
                label.isNotBlank() &&
                ancestorLabel.lowercase().contains(label.lowercase())
            val keep = !covered && shouldKeep(node)
            if (keep) kept += node
            val nextAncestor = if (keep && label.isNotBlank()) label else ancestorLabel
            node.children.forEach { visit(it, nextAncestor) }
        }
        visit(enriched, null)
        return kept.mapIndexed { index, node ->
            UiNode(
                id = index + 1,
                className = shortClass(node.className),
                text = collapse(node.text).take(80),
                contentDescription = collapse(node.contentDescription).take(80),
                clickable = node.clickable,
                editable = node.editable,
                scrollable = node.scrollable,
                packageName = node.packageName,
                sourceKey = node.sourceKey,
            )
        }
    }

    fun serialize(nodes: List<UiNode>): String = nodes.joinToString("\n") { node ->
        val flags = buildList {
            if (node.clickable) add("clickable")
            if (node.editable) add("editable")
            if (node.scrollable) add("scrollable")
        }.joinToString("+").ifBlank { "-" }
        "[${node.id}] ${node.className} | ${sanitize(node.label)} | $flags"
    }

    fun shouldKeep(node: RawNode): Boolean {
        if (!node.visible) return false
        if (node.clickable || node.editable || node.scrollable) return true
        val hasLabel = node.text.isNotBlank() || node.contentDescription.isNotBlank()
        return hasLabel && shortClass(node.className) !in containers
    }

    private fun enrich(node: RawNode): RawNode {
        val children = node.children.map { enrich(it) }
        if (!(node.clickable || node.editable) || node.text.isNotBlank()) {
            return node.copy(children = children)
        }
        // A tab is often a clickable parent whose visible word ("ALARM") sits on a
        // non-clickable child. Put that word on the parent so the tap hits it.
        val inherited = collectText(children)
            .map { collapse(it) }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .joinToString(" ")
            .take(80)
        if (inherited.isBlank()) return node.copy(children = children)
        return node.copy(children = children, text = inherited)
    }

    private fun collectText(nodes: List<RawNode>): List<String> {
        val out = ArrayList<String>()
        fun walk(node: RawNode) {
            when {
                node.text.isNotBlank() -> out += node.text.trim()
                node.contentDescription.isNotBlank() -> out += node.contentDescription.trim()
            }
            node.children.forEach { walk(it) }
        }
        nodes.forEach { walk(it) }
        return out
    }

    private fun displayLabel(node: RawNode): String = when {
        node.text.isNotBlank() -> node.text
        else -> node.contentDescription
    }

    private fun shortClass(className: String): String =
        className.substringAfterLast('.').substringAfterLast('$').ifBlank { "View" }

    private fun collapse(value: String): String = value.replace(Regex("\\s+"), " ").trim()

    private fun sanitize(label: String): String = collapse(label).replace("|", "/").take(80)
}
