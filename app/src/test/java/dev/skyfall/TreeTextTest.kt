package dev.skyfall

import dev.skyfall.core.Bounds
import dev.skyfall.core.RawNode
import dev.skyfall.core.Screen
import dev.skyfall.core.TreeText
import dev.skyfall.core.UiTreeCompactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TreeTextTest {
    @Test
    fun everyShippedScreenReadsAndWritesBackTheSame() {
        assertEquals(7, Screens.names.size)
        for (name in Screens.names) {
            val screen = Screens.load(name)
            assertTrue(name, screen.nodes.isNotEmpty())
            assertTrue(name, screen.appLabel.isNotBlank() && screen.packageName.isNotBlank())
            assertTrue(name, screen.width > 0 && screen.height > 0)
            val again = TreeText.decode(TreeText.encode(screen))
            assertEquals(name, screen.nodes, again.nodes)
            assertEquals(name, TreeText.encode(screen), TreeText.encode(again))
        }
    }

    @Test
    fun aRecordedTreeSurvivesQuotesNewlinesAndFlags() {
        val root = RawNode(
            sourceKey = 0,
            className = "android.widget.FrameLayout",
            text = "",
            contentDescription = "",
            clickable = false,
            editable = false,
            scrollable = false,
            packageName = "com.example",
            children = listOf(
                RawNode(
                    sourceKey = 1,
                    className = "android.widget.EditText",
                    text = "She said \"hi\"\nand left # not a comment",
                    contentDescription = "Message [draft]",
                    clickable = true,
                    editable = true,
                    scrollable = false,
                    packageName = "com.example",
                    viewId = "com.example:id/entry",
                    bounds = Bounds(10, 20, 300, 80),
                    focused = true,
                ),
                RawNode(
                    sourceKey = 2,
                    className = "android.widget.Switch",
                    text = "",
                    contentDescription = "Wi‑Fi",
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    packageName = "com.example",
                    checked = false,
                    selected = true,
                ),
                RawNode(
                    sourceKey = 3,
                    className = "android.widget.TextView",
                    text = "behind a dialog",
                    contentDescription = "",
                    clickable = false,
                    editable = false,
                    scrollable = true,
                    visible = false,
                    packageName = "com.example",
                ),
            ),
        )
        val screen = Screen(
            nodes = UiTreeCompactor.compact(root),
            packageName = "com.example",
            appLabel = "Example",
            keyboardUp = true,
            width = 1080,
            height = 2400,
            raw = root,
        )
        val text = TreeText.encode(screen)
        val back = TreeText.decode(text)
        assertEquals(root, back.raw)
        assertEquals(screen.nodes, back.nodes)
        assertTrue(back.keyboardUp)
        assertEquals(1080, back.width)
        assertEquals("Example", back.appLabel)
    }

    @Test
    fun theFormatIsWhatTheHeaderCommentPromises() {
        val screen = TreeText.decode(
            """
            # a comment
            package com.whatsapp
            app WhatsApp
            size 1344x2992
            keyboard up

            FrameLayout
              EditText #com.whatsapp:id/entry click edit focused "Message" [168,2700,1010,2830]
              ImageButton #com.whatsapp:id/send click desc="Send"
            """.trimIndent(),
        )
        assertEquals(2, screen.nodes.size)
        val field = screen.nodes[0]
        assertTrue(field.editable && field.focused && field.clickable)
        assertEquals("entry", field.idName)
        assertEquals(Bounds(168, 2700, 1010, 2830), field.bounds)
        assertEquals("Send", screen.nodes[1].title)
        assertFalse(screen.nodes[1].editable)
        assertNotNull(screen.raw)
        assertEquals(field, screen.nodeAt(500, 2750))
    }

    @Test(expected = IllegalStateException::class)
    fun aTypoInAFixtureFailsLoudly() {
        TreeText.decode("FrameLayout\n  Button clik \"Send\"")
    }
}
