package dev.skyfall.core

import java.text.Normalizer

/** Text comparison for spoken commands: case, accents, plurals and one-letter slips do not matter. */
object Words {
    private val marks = Regex("\\p{M}+")
    private val apostrophes = Regex("['’`]")
    private val separators = Regex("[^\\p{L}\\p{N}]+")

    /** "Wi-Fi & Réseau" becomes "wi fi and reseau". */
    fun norm(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(marks, "")
            .lowercase()
            .replace("&", " and ")
            .replace(apostrophes, "")
            .replace(separators, " ")
            .trim()

    /** Speech splits names: "whats app" and "WhatsApp" are the same word. */
    fun squash(value: String): String = norm(value).replace(" ", "")

    fun singular(token: String): String =
        if (token.length > 3 && token.endsWith("s") && !token.endsWith("ss")) token.dropLast(1) else token

    fun singularAll(phrase: String): String = phrase.split(" ").joinToString(" ") { singular(it) }

    /**
     * True when speech recognition plausibly turned one word into the other:
     * "mark" and "marc". Short words are never fuzzy, because "on" and "in"
     * are one letter apart and mean different things.
     */
    fun near(a: String, b: String): Boolean {
        if (a == b) return false
        val shortest = minOf(a.length, b.length)
        if (shortest < 4) return false
        val allowed = if (shortest >= 8) 2 else 1
        return distance(a, b, allowed) <= allowed
    }

    /** Edit distance with swaps of neighbours counted once. Returns max + 1 once it is exceeded. */
    fun distance(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var twoBack = IntArray(b.length + 1)
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            var rowBest = current[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = minOf(value, twoBack[j - 2] + 1)
                }
                current[j] = value
                if (value < rowBest) rowBest = value
            }
            if (rowBest > max) return max + 1
            val spare = twoBack
            twoBack = previous
            previous = current
            current = spare
        }
        return previous[b.length]
    }
}
