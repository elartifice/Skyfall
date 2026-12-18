package dev.skyfall.core

/**
 * Keeps the status pill off the left and right back-gesture strips.
 * [x] is the pill's left edge in screen pixels.
 */
object PillLayout {
    const val MAX_WIDTH_FRACTION = 0.8f
    const val TRANSCRIPT_LINES = 3

    /** Widest the pill may grow: 80% of the screen, and never into the gesture strips. */
    fun maxWidth(screenWidth: Int, insetPx: Int, fraction: Float = MAX_WIDTH_FRACTION): Int {
        if (screenWidth <= 0) return 0
        val safe = (screenWidth - 2 * insetPx.coerceAtLeast(0)).coerceAtLeast(0)
        val portion = (screenWidth * fraction.coerceIn(0f, 1f)).toInt().coerceAtLeast(0)
        return minOf(safe, portion)
    }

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

    /**
     * Default top of the pill, low enough that it does not cover the app's top bar
     * and high enough to clear a bottom tab row.
     */
    fun restingY(screenHeight: Int, pillHeight: Int, minY: Int, bottomInsetPx: Int): Int {
        if (screenHeight <= 0) return minY
        val preferred = (screenHeight * 0.62f).toInt()
        return clampY(preferred, pillHeight, screenHeight, minY, bottomInsetPx)
    }

    fun clampY(y: Int, height: Int, screenHeight: Int, minY: Int, bottomInsetPx: Int): Int {
        if (screenHeight <= 0) return y
        val span = height.coerceAtLeast(0)
        val min = minY.coerceAtLeast(0)
        val max = (screenHeight - bottomInsetPx.coerceAtLeast(0) - span).coerceAtLeast(min)
        return y.coerceIn(min, max)
    }
}
