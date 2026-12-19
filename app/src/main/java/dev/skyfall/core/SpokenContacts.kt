package dev.skyfall.core

import java.text.Normalizer

/** Suggest contacts for explicit review. A display name alone never establishes someone's identity. */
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
    fun candidates(spoken: String, people: List<Person>): List<Person> {
        val request = tokens(spoken) ?: return emptyList()
        val matches = people.filter { person ->
            val saved = tokens(person.name) ?: return@filter false
            matchesPrefix(request, saved)
        }
        if (matches.isEmpty()) return emptyList()
        // Distinct IDs with identical names are distinct choices. A repeated ID (even under a
        // different label) cannot identify one trusted row. Never silently pick the first one.
        val ids = matches.mapTo(mutableSetOf()) { it.id }
        if (ids.any { it <= 0 } || people.count { it.id in ids } != ids.size) return emptyList()
        return matches
    }

    fun validName(name: String): Boolean = tokens(name) != null

    private fun tokens(value: String): List<String>? {
        if (value.length !in 2..59) return null
        val words = spaces.replace(value.trim(' '), " ")
        if (!name.matches(words)) return null
        val folded = Normalizer.normalize(words.lowercase(), Normalizer.Form.NFD).replace(latinAccents, "")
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
