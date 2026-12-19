package dev.skyfall.core

import java.text.Normalizer

/** Resolve local contact candidates without using the order of the results to break ties. */
object SpokenContacts {
    data class Person(val id: Long, val name: String)

    private val name = Regex("""\p{L}[\p{L}\p{M}]*(?:[ ’'‐‑-]\p{L}[\p{L}\p{M}]*)*""")
    private val spaces = Regex(" +")
    private val latinAccents = Regex("""(?<=[a-z])\p{M}+""")
    private val nonNames = setOf(
        "group", "groups", "team", "family", "community", "everyone", "everybody", "friends",
        "grupo", "grupos", "equipo", "familia", "comunidad", "todos", "amigos",
        "me", "my", "myself", "you", "him", "her", "them", "us", "this", "that", "someone",
        "he", "she", "they", "it", "the", "all", "anyone", "nobody",
        "yo", "ella", "ellos", "ellas", "alguien", "and", "or", "then", "y", "luego",
        "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth",
        "next", "last", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "number", "primer", "primero", "primera", "segundo",
        "segunda", "tercero", "tercera", "ultimo", "ultima", "siguiente", "numero",
        "chat", "chats", "contact", "contacts", "unknown", "whatsapp", "message", "messages",
        "send", "type", "tell", "call", "tap", "open", "delete", "search", "please", "cancel",
        "contacto", "contactos", "mensaje", "enviar", "envia", "abre", "llama", "busca", "toca",
    )

    /** Match whole leading tokens. Even a contact saved as just a first name can have namesakes. */
    fun candidates(spoken: String, people: List<Person>): List<Person> = candidates(spoken, people, opening = false)

    /** Navigation only. Include both surnames in the ambiguity check, even for an exact match. */
    fun openingCandidates(spoken: String, people: List<Person>): List<Person> = candidates(spoken, people, opening = true)

    internal fun openingMatch(spoken: String, title: String): Boolean {
        val request = tokens(spoken) ?: return false
        val saved = tokens(title) ?: return false
        return matchesPrefix(request, saved) || matchesOneSurname(request, saved) ||
            openingVariant(spoken)?.matches(saved, title) == true
    }

    private fun candidates(spoken: String, people: List<Person>, opening: Boolean): List<Person> {
        val request = tokens(spoken) ?: return emptyList()
        val variant = if (opening) openingVariant(spoken) else null
        val matches = people.filter { person ->
            val saved = tokens(person.name) ?: return@filter false
            matchesPrefix(request, saved) || opening && matchesOneSurname(request, saved) ||
                variant?.matches(saved, person.name) == true
        }
        if (matches.isEmpty()) return emptyList()
        // Distinct IDs with identical names are distinct choices. A repeated ID (even under a
        // different label) cannot identify one trusted row. Never silently pick the first one.
        val ids = matches.mapTo(mutableSetOf()) { it.id }
        if (ids.any { it <= 0 } || people.count { it.id in ids } != ids.size) return emptyList()
        return matches
    }

    fun validName(name: String): Boolean = tokens(name) != null

    // For a three-part saved name, "Ana Ruiz" can identify "Ana Pérez Ruiz".
    // Allow an ASR-dropped z on the *first* surname only. Ties must stop navigation.
    private fun matchesOneSurname(request: List<String>, saved: List<String>): Boolean {
        if (request.size != 2 || saved.size != 3 || request.any { it.length < 2 }) return false
        if (!matchesPrefix(request.take(1), saved)) return false
        val surname = request.last()
        return surname == saved.last() || surname.length >= 3 && surname.endsWith('n') && saved[1] == surname + "z"
    }

    // English recognition can render an interior -nz as -m's or -n's. Check actual
    // word boundaries before tokenization can turn a possessive into two words.
    // This is a navigation hint only. It must never choose a recipient for a draft.
    private val middleSound = Regex("""([a-z]{3,}) ([a-z]{2,})([mn])['’]?s ([a-z]{3,})""")
    private fun openingVariant(spoken: String): OpeningVariant? {
        val words = spaces.replace(spoken.trim(' '), " ")
        val (first, stem, nasal, last) = middleSound.matchEntire(fold(words))?.destructured ?: return null
        return OpeningVariant(first, stem, nasal, last)
    }

    private data class OpeningVariant(val first: String, val stem: String, val nasal: String, val last: String) {
        fun matches(saved: List<String>, label: String): Boolean {
            if (saved.size !in 3..4 || saved.last() != last || !matchesPrefix(listOf(first), saved)) return false
            // Count literal spellings with and without the apostrophe as competitors too.
            if (saved.size == 4) return saved[1] == stem + nasal && saved[2] == "s" && openingVariant(label) != null
            return saved[1] == stem + "nz" || saved[1] == stem + nasal + "s"
        }
    }

    private fun fold(words: String) =
        Normalizer.normalize(words.lowercase(), Normalizer.Form.NFD).replace(latinAccents, "")

    private fun tokens(value: String): List<String>? {
        if (value.length !in 2..59) return null
        val words = spaces.replace(value.trim(' '), " ")
        if (!name.matches(words)) return null
        val folded = fold(words)
        if (" o " in folded) return null
        val tokens = folded.split(' ', '-', '‐', '‑', '’', '\'')
        if (tokens.any { it in nonNames } || tokens.none { word -> word.count { it.isLetter() } >= 2 }) return null
        return tokens
    }

    private fun matchesPrefix(request: List<String>, saved: List<String>): Boolean {
        if (request.size > saved.size) return false
        var omittedZ = false
        for (i in request.indices) {
            val heard = request[i]
            val actual = saved[i]
            if (heard == actual) continue
            // Terminal hard c/k, e.g. Eric and Erik. Do not equate arbitrary one-letter edits.
            if (heard.length >= 4 && heard.replaceSuffixC() == actual.replaceSuffixC()) continue
            // Speech can drop the z of -nz. Require the complete name and anchors on both sides.
            if (!omittedZ && request.size == saved.size && i > 0 && i < request.lastIndex &&
                request.first().length >= 2 && request.last().length >= 2 &&
                heard.length >= 3 && heard.endsWith('n') && actual == "${heard}z") {
                omittedZ = true
                continue
            }
            return false
        }
        return true
    }

    private fun String.replaceSuffixC() = if (endsWith('c')) dropLast(1) + "k" else this
}
