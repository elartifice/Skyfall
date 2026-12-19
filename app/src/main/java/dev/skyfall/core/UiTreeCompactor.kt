package dev.skyfall.core

object UiTreeCompactor {
    const val DEFAULT_MAX_NODES = 160
    private const val LABEL_LIMIT = 60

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

    private val lists = setOf("RecyclerView", "ListView", "GridView")

    private val composerControls = setOf("voice_note_btn", "send", "send_button", "send_target")
    private val contactContext = setOf(
        "community_navigation_header", "community_navigation_communityName",
        "message_list", "message_text", "conversation_row_name", "msg_from_tv", "group_icon", "group_photo", "contactpicker_row_name",
        "contact_picker_toolbar", "search_section_header", "search_result_header", "conversations_row_header",
        "search_result_message", "search_grouped_message_result", "search_loading_row", "search_loading_state",
        "search_progress", "contactpicker_button_one", "contactpicker_button_two",
        "conversation_list", "conversations_list", "TabBarButton_Chats", "new_chat_fab",
        "conversation_row_container", "conversations_row", "contact_row_container",
        "conversations_row_content", "contactpicker_row_container", "chat_row",
    )

    fun compact(root: RawNode?, maxNodes: Int = DEFAULT_MAX_NODES, onTrim: () -> Unit = {}): List<UiNode> {
        if (root == null || maxNodes <= 0) return emptyList()
        val enriched = enrich(root)
        val kept = ArrayList<RawNode>()
        fun visit(node: RawNode, ancestorLabel: String?, inList: Boolean, depth: Int) {
            if (!node.visible) {
                node.children.forEach { visit(it, ancestorLabel, inList, depth + 1) }
                return
            }
            val label = displayLabel(node)
            val preserve = (node.packageName == "com.whatsapp" && node.resourceId in composerControls) ||
                node.resourceId.endsWith("contact_name") ||
                node.resourceId in contactContext
            val covered = !preserve && !node.clickable && !node.editable && !node.scrollable &&
                ancestorLabel != null &&
                label.isNotBlank() &&
                ancestorLabel.lowercase().contains(label.lowercase())
            val keep = preserve || !covered && shouldKeep(node)
            if (keep) kept += node.copy(depth = depth)
            val nextAncestor = if (keep && label.isNotBlank()) label else ancestorLabel
            val childInList = inList || shortClass(node.className) in lists
            node.children.forEach { visit(it, nextAncestor, childInList, depth + 1) }
        }
        visit(enriched, null, inList = false, depth = 0)
        // A long timeline can place the composer after dozens of message rows.
        // Keep actionable controls before trimming passive text, then restore screen order.
        if (kept.size > maxNodes) onTrim()
        val selected = if (kept.size <= maxNodes) kept else kept.sortedBy {
            when {
                it.editable || it.focused || it.resourceId.endsWith("contact_name") || it.resourceId in contactContext -> 0
                it.checkable || it.selected || it.resourceId.contains("send") -> 1
                it.clickable -> 2
                else -> 3
            }
        }.take(maxNodes)
        val ordered = if (selected.any { !it.bounds.isEmpty }) {
            selected.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        } else {
            selected
        }
        return ordered.mapIndexed { index, node -> toUi(index + 1, node) }
    }

    /**
     * Numbered rows for the model. Class names, packages, and coordinates stay off
     * the line. A blank scroll container is omitted; the executor can still scroll it.
     */
    fun observe(nodes: List<UiNode>): String = nodes.mapNotNull { line(it) }.joinToString("\n")

    fun line(node: UiNode): String? {
        val label = sanitize(node.label)
        if (label.isBlank() && !node.clickable && !node.editable) return null
        val state = buildList {
            if (node.selected) add("selected")
            if (node.checked) add("checked")
            if (node.focused) add("focused")
        }
        val suffix = if (state.isEmpty()) "" else " {${state.joinToString(", ")}}"
        return "[${node.id}] ${node.role} \"$label\"$suffix"
    }

    fun serialize(nodes: List<UiNode>): String = observe(nodes)

    fun shouldKeep(node: RawNode): Boolean {
        if (!node.visible) return false
        if (node.clickable || node.editable || node.scrollable) return true
        if (node.selected || node.checked || node.focused) return true
        val hasLabel = node.text.isNotBlank() || node.contentDescription.isNotBlank()
        return hasLabel && shortClass(node.className) !in containers
    }

    fun roleOf(node: RawNode, inList: Boolean): String = when {
        node.editable -> "field"
        node.checkable || classHas(node, "Switch", "CheckBox", "RadioButton", "CompoundButton") -> "switch"
        classHas(node, "Tab", "NavigationBar") ||
            node.resourceId.startsWith("tab_menu_") || node.contentDescription.endsWith("tab", ignoreCase = true) -> "tab"
        inList && node.clickable -> "item"
        node.clickable -> "button"
        node.scrollable -> "list"
        else -> "text"
    }

    private fun toUi(id: Int, node: RawNode): UiNode = UiNode(
        id = id,
        className = shortClass(node.className),
        text = collapse(node.text).take(LABEL_LIMIT),
        contentDescription = collapse(node.contentDescription).take(LABEL_LIMIT),
        clickable = node.clickable,
        editable = node.editable,
        scrollable = node.scrollable,
        packageName = node.packageName,
        sourceKey = node.sourceKey,
        role = roleOf(node, inList = node.listRow),
        selected = node.selected,
        checked = node.checked,
        focused = node.focused,
        bounds = node.bounds,
        depth = node.depth,
        resourceId = node.resourceId,
        windowId = node.windowId,
        enabled = node.enabled,
        inputValue = if (node.editable) node.text else "",
    )

    private fun enrich(node: RawNode, inList: Boolean = false): RawNode {
        val childInList = inList || shortClass(node.className) in lists
        val children = node.children.map { enrich(it, childInList) }
        val merged = if (node.clickable && !node.editable && node.text.isBlank()) {
            collectText(children)
                .map { collapse(it) }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
                .joinToString(" · ")
                .take(LABEL_LIMIT)
        } else {
            ""
        }
        val row = inList && node.clickable && !node.editable && !classHas(node, "Tab", "NavigationBar")
        return node.copy(
            children = children,
            text = merged.ifBlank { node.text },
            listRow = row,
        )
    }

    private fun collectText(nodes: List<RawNode>): List<String> {
        val out = ArrayList<String>()
        fun walk(node: RawNode) {
            if (node.clickable || node.editable) return
            if (!node.visible) { node.children.forEach { walk(it) }; return }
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

    private fun classHas(node: RawNode, vararg parts: String): Boolean {
        val name = node.className
        return parts.any { name.contains(it, ignoreCase = true) }
    }

    private fun shortClass(className: String): String =
        className.substringAfterLast('.').substringAfterLast('$').ifBlank { "View" }

    private fun collapse(value: String): String = value.replace(Regex("\\s+"), " ").trim()

    private fun sanitize(label: String): String = collapse(label).replace("|", "/").replace("\"", "'").take(LABEL_LIMIT)
}
