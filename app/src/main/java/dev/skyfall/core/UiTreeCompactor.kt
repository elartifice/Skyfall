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
            if (!node.visible) {
                node.children.forEach { visit(it, ancestorLabel) }
                return
            }
            val label = displayLabel(node)
            // The parent can inherit the words, but not the child's identity (e.g. a chat title).
            val covered = node.viewId.isEmpty() && !node.clickable && !node.editable && !node.scrollable &&
                ancestorLabel != null &&
                label.isNotBlank() &&
                ancestorLabel.lowercase().contains(label.lowercase())
            val keep = !covered && shouldKeep(node)
            if (keep) kept += node
            val nextAncestor = if (keep && label.isNotBlank()) label else ancestorLabel
            node.children.forEach { visit(it, nextAncestor) }
        }
        visit(enriched, null)
        // Preserve tree order, but do not let a long transcript evict the editor and buttons.
        val selected = if (kept.size <= maxNodes) kept.indices.toList() else kept.indices.sortedBy { index ->
            val node = kept[index]
            when {
                node.editable -> 0
                node.clickable || node.scrollable -> 1
                else -> 2
            }
        }.take(maxNodes).sorted()
        return selected.mapIndexed { index, position ->
            val node = kept[position]
            UiNode(
                id = index + 1,
                className = shortClass(node.className),
                // Keep the entire draft in memory for the post-countdown equality check.
                text = if (node.editable) node.text else collapse(node.text).take(80),
                contentDescription = collapse(node.contentDescription).take(80),
                clickable = node.clickable,
                editable = node.editable,
                scrollable = node.scrollable,
                packageName = node.packageName,
                sourceKey = node.sourceKey,
                viewId = node.viewId,
                focused = node.focused,
                selected = node.selected,
                windowId = node.windowId,
                primaryLabel = node.primaryLabel.ifBlank { displayLabel(node) }.take(80),
            )
        }
    }

    fun serialize(nodes: List<UiNode>): String = nodes.take(DEFAULT_MAX_NODES).joinToString("\n") { node ->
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
        return node.copy(
            children = children,
            text = inherited.joinToString(" ").take(80),
            primaryLabel = inherited.firstOrNull().orEmpty(),
        )
    }

    private fun collectText(nodes: List<RawNode>): List<String> {
        val out = ArrayList<String>()
        fun walk(node: RawNode) {
            if (node.clickable || node.editable) return
            if (node.visible) when {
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
