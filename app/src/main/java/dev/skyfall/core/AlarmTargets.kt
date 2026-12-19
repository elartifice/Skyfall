package dev.skyfall.core

/** Match the alarm switch itself. A clock face, expand arrow or weekday chip is never a substitute. */
object AlarmTargets {
    private val clockPackages = setOf("com.google.android.deskclock", "com.android.deskclock")
    private val whitespace = Regex("""[\s\p{Z}\u200e\u200f]+""")
    private val prefix = Regex("""^(turn on|switch on|enable|activate|turn off|switch off|disable|deactivate) (.+)$""")
    private val suffix = Regex("""^(?:turn|switch) (.+) (on|off)$""")
    private val alarm = Regex("""\balarms?\b""")
    private val time = Regex("""(\d{1,2})\s*:\s*([0-5]\d)(?:\s*([ap])\.?\s*m\.?)?""")
    private val ordinals = listOf("first", "second", "third", "fourth", "fifth")
    private val numbers = listOf("1st", "2nd", "3rd", "4th", "5th")
    private data class Request(val enabled: Boolean, val target: String)
    private data class Alarm(val node: UiNode, val minute: Int, val showsHalfDay: Boolean)

    fun isRequest(clause: String): Boolean = request(clause) != null

    /** A named activation may open Clock. Only the resulting screen can authorize a tap. */
    fun needsClock(clause: String, nodes: List<UiNode>, sourcePackage: String = ""): Boolean {
        val request = request(clause) ?: return false
        if (!request.enabled) return false
        val parsed = time.matchEntire(request.label() ?: return false) ?: return false
        if (minuteOfDay(parsed) == null || parsed.ambiguousHalfDay()) return false
        val app = if (nodes.isEmpty()) sourcePackage else nodes.map { it.packageName }.distinct().singleOrNull()
            ?: return false
        if (app !in clockPackages) return app.isNotBlank()
        val tab = nodes.singleOrNull { it.selected && it.resourceId.startsWith("tab_menu_") }
        return tab?.resourceId in setOf("tab_menu_clock", "tab_menu_stopwatch", "tab_menu_timer", "tab_menu_bedtime")
    }

    fun match(clause: String, nodes: List<UiNode>): AgentAction? {
        val request = request(clause) ?: return null
        val target = resolve(request, nodes) ?: return null
        return if (target.node.checked == request.enabled) AgentAction.Done else AgentAction.Tap(target.node.id)
    }

    /** Re-resolve the same time even if Clock changed the numeric accessibility IDs. */
    fun isSatisfied(clause: String, before: List<UiNode>, after: List<UiNode>): Boolean {
        val request = request(clause) ?: return false
        val prior = resolve(request, before) ?: return false
        val current = resolve(request, after) ?: return false
        return prior.node.packageName == current.node.packageName &&
            prior.node.windowId == current.node.windowId &&
            prior.minute == current.minute && current.node.checked == request.enabled
    }

    private fun request(clause: String): Request? {
        val text = normalize(clause).removePrefix("please ").removeSuffix(" please")
        if (!alarm.containsMatchIn(text)) return null
        val (verb, target) = prefix.matchEntire(text)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: suffix.matchEntire(text)?.let { it.groupValues[2] to it.groupValues[1] }
            ?: return null
        val enabled = verb in setOf("turn on", "switch on", "enable", "activate", "on")
        return Request(enabled, target.removePrefix("the ").removePrefix("my "))
    }

    private fun Request.label(): String? = when {
        target.endsWith(" alarm") -> target.removeSuffix(" alarm")
        target.startsWith("alarm at ") -> target.removePrefix("alarm at ")
        target.startsWith("alarm for ") -> target.removePrefix("alarm for ")
        else -> null
    }

    private fun MatchResult.ambiguousHalfDay() =
        groupValues[3].isEmpty() && !value.startsWith("0") && groupValues[1].toInt() in 1..12

    private fun resolve(request: Request, nodes: List<UiNode>): Alarm? {
        val switches = nodes.filter {
            it.packageName in clockPackages && (it.role == "switch" || it.className.endsWith("Switch")) &&
                (it.resourceId.substringAfterLast('/') == "onoff" ||
                    it.resourceId.isBlank() && alarm.containsMatchIn(normalize(it.contentDescription)))
        }.sortedWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        // An unidentifiable switch could be the requested time or precede the
        // requested ordinal. Do not silently drop it and shift the other rows.
        val rows = switches.map { node ->
            val label = normalize(node.contentDescription.ifBlank { node.text })
            val displayed = label.removePrefix("alarm ").removeSuffix(" alarm")
            val parsed = time.matchEntire(displayed)
                ?: if (displayed.none(Char::isDigit)) adjacentTime(node, nodes, switches) else null
            if (parsed == null) return null
            Alarm(node, minuteOfDay(parsed) ?: return null, parsed.groupValues[3].isNotEmpty())
        }
        val target = request.label() ?: return null
        val index = maxOf(ordinals.indexOf(target), numbers.indexOf(target))
        val picked = if (index >= 0) {
            rows.getOrNull(index)
        } else {
            val parsed = time.matchEntire(target) ?: return null
            val minute = minuteOfDay(parsed) ?: return null
            val unspecified = parsed.ambiguousHalfDay()
            rows.singleOrNull {
                it.minute == minute || unspecified && it.showsHalfDay && it.minute % 720 == minute % 720
            }
        } ?: return null
        return picked.takeIf { it.node.enabled && it.node.clickable && rows.count { row -> row.minute == it.minute } == 1 }
    }

    // Some DeskClock layouts put the time on a separate TextView. Require a
    // unique switch and time in the same card, or unique alignment on one row.
    private fun adjacentTime(node: UiNode, nodes: List<UiNode>, switches: List<UiNode>): MatchResult? {
        val bounds = node.bounds
        if (bounds.isEmpty) return null
        val window = nodes.filter { it.packageName == node.packageName && it.windowId == node.windowId && !it.bounds.isEmpty }
        val cards = window.filter {
            (it.className.endsWith("CardView") || it.resourceId == "alarm_card_layout") &&
                it.bounds.contains(bounds)
        }
        fun aligned(left: Bounds, right: Bounds) =
            left.right <= right.left && left.top <= right.bottom && left.bottom >= right.top
        val candidate = window.filter {
            it.resourceId.substringAfterLast('/') in setOf("digital_clock", "alarm_time") ||
                it.resourceId.isBlank() && it.className.endsWith("TextView")
        }.mapNotNull { label ->
            val parsed = time.matchEntire(normalize(label.text.ifBlank { label.contentDescription }))
                ?: return@mapNotNull null
            val belongs = if (cards.isNotEmpty()) {
                cards.all { card ->
                    card.bounds.contains(label.bounds) && switches.count { card.bounds.contains(it.bounds) } == 1
                }
            } else {
                switches.singleOrNull { aligned(label.bounds, it.bounds) } == node
            }
            parsed.takeIf { belongs }
        }
        return candidate.singleOrNull()
    }

    private fun Bounds.contains(other: Bounds) = !other.isEmpty &&
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    private fun minuteOfDay(parsed: MatchResult): Int? {
        val (hour, minute, halfDay) = parsed.destructured
        val h = hour.toInt()
        val normalized = when {
            halfDay.isBlank() && h in 0..23 -> h
            h !in 1..12 -> return null
            halfDay == "a" -> h % 12
            halfDay == "p" -> h % 12 + 12
            else -> return null
        }
        return normalized * 60 + minute.toInt()
    }

    private fun normalize(text: String) = text.lowercase().replace(whitespace, " ").trim().trimEnd('.', '!', '?')
}
