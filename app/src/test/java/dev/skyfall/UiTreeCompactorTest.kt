package dev.skyfall

import dev.skyfall.core.RawNode
import dev.skyfall.core.Screen
import dev.skyfall.core.UiTreeCompactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTreeCompactorTest {
    private fun raw(
        className: String,
        text: String = "",
        description: String = "",
        clickable: Boolean = false,
        editable: Boolean = false,
        scrollable: Boolean = false,
        visible: Boolean = true,
        checked: Boolean? = null,
        selected: Boolean = false,
        children: List<RawNode> = emptyList(),
    ) = RawNode(
        className = className,
        text = text,
        contentDescription = description,
        clickable = clickable,
        editable = editable,
        scrollable = scrollable,
        visible = visible,
        checked = checked,
        selected = selected,
        children = children,
    )

    private fun lines(root: RawNode): String = UiTreeCompactor.serialize(Screen(UiTreeCompactor.compact(root)))

    @Test
    fun keepsWhatCanBeUsedAndSkipsContainers() {
        val root = raw("android.widget.FrameLayout", children = listOf(raw("android.widget.Button", "Settings", clickable = true)))
        assertEquals("[1] button \"Settings\"", lines(root))
    }

    @Test
    fun aMaterialTabTakesItsLabelFromItsChildrenVisibleFirst() {
        val tab = raw(
            "com.google.android.material.navigation.NavigationBarItemView",
            clickable = true,
            selected = true,
            children = listOf(
                raw("android.widget.TextView", "ALARM", visible = false),
                raw("android.widget.TextView", "Alarm"),
            ),
        )
        val nodes = UiTreeCompactor.compact(tab)
        assertEquals(1, nodes.size)
        assertEquals("Alarm", nodes[0].title)
        assertTrue(nodes[0].clickable)
        assertEquals("[1] item \"Alarm\" {selected}", lines(tab))
    }

    @Test
    fun aLabelThatOnlyExistsHiddenIsStillALabel() {
        val tab = raw("android.view.View", clickable = true, children = listOf(raw("android.widget.TextView", "ALARM", visible = false)))
        assertEquals("ALARM", UiTreeCompactor.compact(tab).single().title)
    }

    @Test
    fun aRowKeepsItsLinesApartAndItsChildrenAreNotRepeated() {
        val row = raw(
            "android.widget.LinearLayout",
            clickable = true,
            children = listOf(
                raw("android.widget.TextView", "Network & internet"),
                raw("android.widget.TextView", "Wi-Fi, mobile"),
            ),
        )
        val nodes = UiTreeCompactor.compact(row)
        assertEquals(1, nodes.size)
        assertEquals(listOf("Network & internet", "Wi-Fi, mobile"), nodes[0].parts)
        assertEquals("Network & internet", nodes[0].title)
        assertEquals("Network & internet Wi-Fi, mobile", nodes[0].text)
        assertEquals("[1] item \"Network & internet\" — Wi-Fi, mobile", lines(row))
    }

    @Test
    fun aButtonInsideARowStaysItsOwnElement() {
        val row = raw(
            "android.view.ViewGroup",
            clickable = true,
            children = listOf(
                raw("android.widget.TextView", "Nadia Okafor"),
                raw("android.widget.TextView", "Shipping tonight"),
                raw("android.widget.ImageButton", description = "Reply", clickable = true),
            ),
        )
        val nodes = UiTreeCompactor.compact(row)
        assertEquals(2, nodes.size)
        assertEquals(listOf("Nadia Okafor", "Shipping tonight"), nodes[0].parts)
        assertEquals("Reply", nodes[1].title)
    }

    @Test
    fun skipsInvisibleNodesButKeepsVisibleDescendants() {
        val root = raw(
            "android.view.ViewGroup",
            visible = false,
            children = listOf(raw("android.widget.EditText", description = "Search", clickable = true, editable = true)),
        )
        assertEquals("[1] field \"Search\"", lines(root))
    }

    @Test
    fun aListIsKeptForScrollingButNotShownToAModelWithoutAName() {
        val root = raw(
            "androidx.recyclerview.widget.RecyclerView",
            scrollable = true,
            children = listOf(raw("android.widget.TextView", "Today")),
        )
        val nodes = UiTreeCompactor.compact(root)
        assertEquals(2, nodes.size)
        assertTrue(nodes[0].scrollable)
        assertEquals("[2] text \"Today\"", lines(root))
    }

    @Test
    fun switchesSayWhetherTheyAreOn() {
        val root = raw(
            "android.widget.LinearLayout",
            children = listOf(
                raw("android.widget.Switch", description = "Wi-Fi", clickable = true, checked = true),
                raw("android.widget.Switch", description = "Bluetooth", clickable = true, checked = false),
            ),
        )
        assertEquals("[1] switch \"Wi-Fi\" {on}\n[2] switch \"Bluetooth\" {off}", lines(root))
    }

    @Test
    fun nothingIsCutOffHoweverLongTheScreenIs() {
        val items = (1..500).map { raw("android.widget.Button", "Item $it", clickable = true) }
        val root = raw("android.widget.LinearLayout", children = items + raw("android.widget.Button", "Send", clickable = true))
        val nodes = UiTreeCompactor.compact(root)
        assertEquals(501, nodes.size)
        assertEquals("Send", nodes.last().title)
        assertEquals(3, UiTreeCompactor.compact(root, maxNodes = 3).size)
    }

    @Test
    fun quotesAndNewlinesCannotBreakALine() {
        val root = raw("android.widget.Button", "Say \"hi\"\nnow", clickable = true)
        assertEquals("[1] button \"Say 'hi' now\"", lines(root))
        assertTrue(UiTreeCompactor.compact(null).isEmpty())
        assertNull(UiTreeCompactor.compact(root).single().bounds)
        assertFalse(UiTreeCompactor.shouldKeep(raw("android.widget.FrameLayout", "label on a container")))
    }
}
