package dev.skyfall.core

/**
 * Pixel's Clock puts the Alarm tab name on [tooltip] (Material navigation bar)
 * while text and contentDescription stay empty. AOSP Clock puts "ALARM" on a
 * child TextView, which the compactor already inherits.
 */
object NodeLabels {
    fun textAndDescription(
        text: String,
        contentDescription: String,
        tooltip: String = "",
        hint: String = "",
        preserveInput: Boolean = false,
    ): Pair<String, String> {
        val visible = if (preserveInput) text else text.trim()
        val described = contentDescription.trim().ifBlank { tooltip.trim() }.ifBlank {
            if (visible.isBlank()) hint.trim() else ""
        }
        return visible to described
    }
}
