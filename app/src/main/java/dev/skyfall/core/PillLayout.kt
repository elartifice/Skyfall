package dev.skyfall.core

/**
 * Keeps the status pill off the left and right back-gesture strips.
 * [x] is the pill's left edge in screen pixels.
 */
object PillLayout {
    fun coversBackEdge(x: Int, width: Int, screenWidth: Int, insetPx: Int): Boolean {
        if (width <= 0 || screenWidth <= 0 || insetPx < 0) return false
        val right = x.toLong() + width
        return x < insetPx || right > screenWidth.toLong() - insetPx
    }

    fun clampX(x: Int, width: Int, screenWidth: Int, insetPx: Int): Int {
        if (screenWidth <= 0) return x
        val span = width.coerceAtLeast(0)
        val inset = insetPx.coerceAtLeast(0)
        val max = (screenWidth - inset - span).coerceAtLeast(inset)
        return x.coerceIn(inset, max)
    }

    fun clampY(y: Int, height: Int, screenHeight: Int, minY: Int, bottomInsetPx: Int): Int {
        if (screenHeight <= 0) return y
        val span = height.coerceAtLeast(0)
        val min = minY.coerceAtLeast(0)
        val max = (screenHeight - bottomInsetPx.coerceAtLeast(0) - span).coerceAtLeast(min)
        return y.coerceIn(min, max)
    }
}
