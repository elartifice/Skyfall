package dev.skyfall.core

/** Finds an installed app by the name a person would say. */
object AppIndex {
    data class Hit(val app: AppEntry, val exact: Boolean)

    /** Names people still use, keyed and valued in [Words.squash] form. */
    private val aliases = mapOf(
        "twitter" to "x",
        "whatsup" to "whatsapp",
        "watsapp" to "whatsapp",
    )
    private val fluff = Regex("""^(?:the|my)\s+|\s+(?:app|application)$""", RegexOption.IGNORE_CASE)

    fun find(query: String, apps: List<AppEntry>): Hit? {
        val raw = query.trim()
        if (raw.isEmpty()) return null
        apps.firstOrNull { it.packageName.equals(raw, ignoreCase = true) }?.let { return Hit(it, exact = true) }

        val name = raw.replace(fluff, "").replace(fluff, "")
        val key = Words.squash(name)
        if (key.isEmpty()) return null
        // The words as said come first: "whats app" is WhatsApp, not an app called "whats".
        val said = Words.squash(raw)
        val wanted = setOfNotNull(said, aliases[said], key, aliases[key])
        apps.firstOrNull { Words.squash(it.label) in wanted }?.let { return Hit(it, exact = true) }

        // "maps" for "Google Maps". The shortest label is the least surprising one.
        if (key.length < 3) return null
        val words = Words.norm(name)
        val partial = apps
            .filter { app ->
                val label = Words.norm(app.label)
                label.split(" ").contains(words) || label.startsWith("$words ") || label.endsWith(" $words") ||
                    Words.near(Words.squash(app.label), key)
            }
            .minByOrNull { it.label.length }
        return partial?.let { Hit(it, exact = false) }
    }
}
