package dev.skyfall.core

/**
 * Finds the element a spoken name refers to. Scores are ordered by how
 * literally the label matches, so "Mark" taps "Mark Smith" before it guesses
 * that "Marc" was meant, and still finds "Marc" when he is the only candidate.
 */
object NodeMatcher {
    const val EXACT = 100
    /** Lowest score a tap is allowed to act on. */
    const val ACCEPT = 60
    /** A match in a row's second line (a message preview, a subtitle) counts for less than its title. */
    private const val SECONDARY_PENALTY = 12
    private const val PLURAL_PENALTY = 2
    /** The label is only the start, or only the end, of what was said: "world clock" for "Clock". */
    private const val LABEL_STARTS_QUERY = 78
    private const val LABEL_ENDS_QUERY = 74

    private val roleWords = setOf("tab", "button", "icon", "page", "screen", "option", "item", "link", "menu")

    data class Hit(val node: UiNode, val score: Int)

    /** [label] is the text that matched, and [partial] says it is only part of what was said. */
    private class Scored(val node: UiNode, val score: Int, val label: String, val partial: Boolean)

    /** Null when nothing matches, or when two different elements match equally well. */
    fun best(query: String, nodes: List<UiNode>): Hit? {
        val q = Words.norm(query)
        if (q.isBlank()) return null
        val scored = nodes.mapNotNull { score(q, it) }
        if (scored.isEmpty()) return null
        val top = scored.maxOf { it.score }
        var winners = scored.filter { it.score == top }
        val actionable = winners.filter { it.node.clickable || it.node.editable }
        if (actionable.isNotEmpty()) winners = actionable
        if (winners.size > 1 && top < EXACT) return null
        val winner = winners.first()
        // "new alarm" ends with "alarm", but so does "Add alarm". A label that is only
        // part of the request wins when it is the one control with those words.
        if (winner.partial && sharedByAnotherControl(winner, nodes)) return null
        return Hit(winner.node, winner.score)
    }

    private fun sharedByAnotherControl(winner: Scored, nodes: List<UiNode>): Boolean {
        val words = winner.label.split(" ")
        return nodes.any { other ->
            other !== winner.node && (other.clickable || other.editable) &&
                (other.parts + other.contentDescription).any { containsRun(Words.norm(it).split(" "), words) }
        }
    }

    private fun score(q: String, node: UiNode): Scored? {
        var best: Scored? = null
        fun offer(text: String, penalty: Int) {
            val label = Words.norm(text)
            val literal = tier(label, q)
            val trimmed = Words.singularAll(q)
            // Speech writes "Mark's chat" as "marks chat", so the name arrives as "marks". The
            // query is also tried without its plural endings, for a little less than a literal match.
            val loose = if (trimmed == q) 0 else tier(label, trimmed) - PLURAL_PENALTY
            val raw = maxOf(literal, loose)
            val tierUsed = if (literal >= loose) literal else loose + PLURAL_PENALTY
            val scored = raw - penalty
            if (scored > 0 && scored > (best?.score ?: 0)) {
                best = Scored(node, scored, label, partial = tierUsed == LABEL_STARTS_QUERY || tierUsed == LABEL_ENDS_QUERY)
            }
        }
        offer(node.contentDescription, 0)
        node.parts.forEachIndexed { index, part -> offer(part, if (index == 0) 0 else SECONDARY_PENALTY) }
        // All the lines of a row read as one, for a request that spans them. Never better than a title.
        if (node.parts.size > 1) offer(node.text, SECONDARY_PENALTY)
        return best
    }

    private fun tier(label: String, q: String): Int {
        if (label.isBlank()) return 0
        if (label == q) return EXACT
        if (Words.singularAll(label) == Words.singularAll(q)) return 96
        if (label.startsWith("$q ") && label.removePrefix("$q ").split(" ").all { it in roleWords }) return 92
        if (label.replace(" ", "") == q.replace(" ", "")) return 90
        if (label.startsWith("$q ")) return 80
        if (label.length >= 4 && q.startsWith("$label ")) return LABEL_STARTS_QUERY
        if (Words.near(label, q)) return 76
        if (label.length >= 4 && q.endsWith(" $label")) return LABEL_ENDS_QUERY
        val labelWords = label.split(" ")
        val queryWords = q.split(" ")
        if (containsRun(labelWords, queryWords)) return 70
        if (queryWords.size == 1 && labelWords.any { Words.near(it, q) }) return 64
        if (q.length >= 3 && label.contains(q)) return 60
        return 0
    }

    /** The query's words appear together and in order, plurals aside. */
    private fun containsRun(label: List<String>, query: List<String>): Boolean {
        if (query.isEmpty() || query.size > label.size) return false
        val wanted = query.map { Words.singular(it) }
        if (wanted.size == 1 && wanted[0].length < 3) return false
        for (start in 0..label.size - wanted.size) {
            if (wanted.indices.all { Words.singular(label[start + it]) == wanted[it] }) return true
        }
        return false
    }
}
