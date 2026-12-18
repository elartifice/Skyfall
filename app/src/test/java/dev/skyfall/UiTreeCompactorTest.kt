package dev.skyfall

import dev.skyfall.core.RawNode
import dev.skyfall.core.UiTreeCompactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeCompactorTest {
    @Test
    fun serializesInteractiveNodesAndSkipsContainers() {
        val root = RawNode(
            className = "android.widget.FrameLayout",
            text = "",
            contentDescription = "",
            clickable = false,
            editable = false,
            scrollable = false,
            children = listOf(
                RawNode(
                    className = "android.widget.Button",
                    text = "Settings",
                    contentDescription = "",
                    clickable = true,
                    editable = false,
                    scrollable = false,
                ),
            ),
        )
        val nodes = UiTreeCompactor.compact(root)
        assertEquals("[1] button \"Settings\"", UiTreeCompactor.serialize(nodes))
    }

    @Test
    fun pixelClockUsesVisibleLabelInsteadOfHiddenSibling() {
        val tab = RawNode(
            className = "com.google.android.material.navigation.NavigationBarItemView",
            text = "",
            contentDescription = "",
            clickable = true,
            editable = false,
            scrollable = false,
            children = listOf(
                RawNode(
                    className = "android.widget.TextView",
                    text = "ALARM",
                    contentDescription = "",
                    clickable = false,
                    editable = false,
                    scrollable = false,
                    visible = false,
                ),
                RawNode(
                    className = "android.widget.TextView",
                    text = "Alarm",
                    contentDescription = "",
                    clickable = false,
                    editable = false,
                    scrollable = false,
                ),
            ),
        )
        val nodes = UiTreeCompactor.compact(tab)
        assertEquals(1, nodes.size)
        assertEquals("Alarm", nodes[0].text)
        assertTrue(nodes[0].clickable)
    }

    @Test
    fun clickableParentKeepsNonClickableChildLabel() {
        val tab = RawNode(
            className = "android.view.View",
            text = "",
            contentDescription = "tab",
            clickable = true,
            editable = false,
            scrollable = false,
            children = listOf(
                RawNode(
                    className = "android.widget.TextView",
                    text = "ALARM",
                    contentDescription = "",
                    clickable = false,
                    editable = false,
                    scrollable = false,
                ),
            ),
        )
        val nodes = UiTreeCompactor.compact(tab)
        assertEquals(1, nodes.size)
        assertTrue(nodes[0].clickable)
        assertEquals("ALARM", nodes[0].text)
        assertEquals("tab", nodes[0].contentDescription)
    }

    @Test
    fun inheritsRowTextAndDropsCoveredChildren() {
        val row = RawNode(
            className = "android.widget.LinearLayout",
            text = "",
            contentDescription = "",
            clickable = true,
            editable = false,
            scrollable = false,
            children = listOf(
                RawNode(
                    className = "android.widget.TextView",
                    text = "Network & internet",
                    contentDescription = "",
                    clickable = false,
                    editable = false,
                    scrollable = false,
                ),
                RawNode(
                    className = "android.widget.TextView",
                    text = "Wi-Fi, mobile",
                    contentDescription = "",
                    clickable = false,
                    editable = false,
                    scrollable = false,
                ),
            ),
        )
        val list = RawNode(
            className = "androidx.recyclerview.widget.RecyclerView",
            text = "",
            contentDescription = "",
            clickable = false,
            editable = false,
            scrollable = true,
            children = listOf(row),
        )
        val nodes = UiTreeCompactor.compact(list)
        val item = nodes.first { it.clickable }
        assertEquals("Network & internet · Wi-Fi, mobile", item.text)
        assertEquals("item", item.role)
        assertEquals("[${item.id}] item \"Network & internet · Wi-Fi, mobile\"", UiTreeCompactor.serialize(nodes))
        assertTrue(!UiTreeCompactor.serialize(nodes).contains("RecyclerView"))
    }

    @Test
    fun skipsInvisibleNodesButKeepsVisibleDescendants() {
        val root = RawNode(
            className = "android.view.ViewGroup",
            text = "",
            contentDescription = "",
            clickable = false,
            editable = false,
            scrollable = false,
            visible = false,
            children = listOf(
                RawNode(
                    className = "android.widget.EditText",
                    text = "",
                    contentDescription = "Search",
                    clickable = true,
                    editable = true,
                    scrollable = false,
                    visible = true,
                ),
            ),
        )
        val line = UiTreeCompactor.serialize(UiTreeCompactor.compact(root))
        assertEquals("[1] field \"Search\"", line)
    }

    @Test
    fun keepsScrollableContainersAndStandaloneText() {
        val root = RawNode(
            className = "androidx.recyclerview.widget.RecyclerView",
            text = "",
            contentDescription = "",
            clickable = false,
            editable = false,
            scrollable = true,
            children = listOf(
                RawNode(
                    className = "android.widget.TextView",
                    text = "Today",
                    contentDescription = "",
                    clickable = false,
                    editable = false,
                    scrollable = false,
                ),
            ),
        )
        val nodes = UiTreeCompactor.compact(root)
        assertEquals(2, nodes.size)
        assertEquals("[2] text \"Today\"", UiTreeCompactor.serialize(nodes))
    }

    @Test
    fun capsTheTreeAndStripsPipes() {
        val children = (1..10).map { index ->
            RawNode(
                className = "android.widget.Button",
                text = "Item $index | extra",
                contentDescription = "",
                clickable = true,
                editable = false,
                scrollable = false,
            )
        }
        val root = RawNode(
            className = "android.widget.LinearLayout",
            text = "",
            contentDescription = "",
            clickable = false,
            editable = false,
            scrollable = false,
            children = children,
        )
        val nodes = UiTreeCompactor.compact(root, maxNodes = 3)
        assertEquals(3, nodes.size)
        assertEquals("[1] button \"Item 1 / extra\"", UiTreeCompactor.serialize(nodes).lineSequence().first())
    }
}
