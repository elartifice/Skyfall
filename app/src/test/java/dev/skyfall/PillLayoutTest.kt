package dev.skyfall

import dev.skyfall.core.PillLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PillLayoutTest {
    @Test
    fun wideTopBarCoversBothBackEdges() {
        val screen = 1080
        val inset = 48
        val width = (screen * 0.92f).toInt()
        val x = (screen - width) / 2
        assertTrue(PillLayout.coversBackEdge(x, width, screen, inset))
    }

    @Test
    fun smallCenteredPillStaysClearOfTheEdges() {
        val screen = 1080
        val inset = 48
        val width = 220
        val x = (screen - width) / 2
        assertFalse(PillLayout.coversBackEdge(x, width, screen, inset))
        assertEquals(x, PillLayout.clampX(x, width, screen, inset))
    }

    @Test
    fun maxWidthStaysInsideTheGestureInsets() {
        val screen = 1080
        val inset = 48
        val width = PillLayout.maxWidth(screen, inset)
        assertEquals((screen * 0.8f).toInt(), width)
        assertFalse(PillLayout.coversBackEdge(PillLayout.clampX(0, width, screen, inset), width, screen, inset))
        val centered = (screen - width) / 2
        assertFalse(PillLayout.coversBackEdge(centered, width, screen, inset))
    }

    @Test
    fun narrowScreenUsesTheSafeWidth() {
        val width = PillLayout.maxWidth(200, 48)
        assertEquals(200 - 96, width)
        assertFalse(PillLayout.coversBackEdge(PillLayout.clampX(0, width, 200, 48), width, 200, 48))
    }

    @Test
    fun clampPullsAPillOutOfTheGestureStrip() {
        assertEquals(48, PillLayout.clampX(0, 220, 1080, 48))
        assertEquals(1080 - 48 - 220, PillLayout.clampX(2000, 220, 1080, 48))
        assertEquals(80, PillLayout.clampY(0, 48, 2400, minY = 80, bottomInsetPx = 48))
        val rest = PillLayout.restingY(2400, 48, minY = 80, bottomInsetPx = 48)
        assertTrue(rest > 2400 / 2)
        assertTrue(rest < 2400 - 48 - 48)
        assertEquals(2400 - 48 - 48, PillLayout.clampY(9000, 48, 2400, minY = 80, bottomInsetPx = 48))
    }
}
