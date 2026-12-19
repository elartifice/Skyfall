package dev.skyfall.core

/**
 * A named chat is a single navigation request. Never reinterpret a confused search
 * as a command to tap a preview, message the contact or submit a draft.
 */
object WhatsAppOpen {
    private const val APP = """whats ?app"""
    private const val VERB = """(?:open|show|find|search for|go to|abre|abrir|busca)"""
    private val explicit = Regex(
        """(?:please |por favor )?(?:$VERB (.+?) (?:on|in|en) $APP|""" +
            """(?:open|abre|abrir) $APP (?:and |then |y )?(?:$VERB |search |tap (?:on )?|toca )?(.+))""",
    )
    private val chat = Regex("""(?:the |el |la )?(?:chat|conversation|contact|conversación|contacto) (?:with |for |de |con )?(.+)""")
    private val other = Regex("""\b(?:new|group|groups|chats|calls|archived|settings|updates|search|contacts|and|then|or|on|in|to|for|tap|press|send|type|write|message|whatsapp|open|call|delete|me|him|her|them|everyone|my|a|the|un|una|y|enviar)\b""")
    private val person = Regex("""\p{L}[\p{L}\p{M}]*(?:[ ’'-]\p{L}[\p{L}\p{M}]*)*""")

    private fun normalize(command: String) = command.trim().lowercase().replace('’', '\'')
        .trimEnd('.', '?', '!').replace(Regex(" +"), " ")

    /** Keep even an unparseable named lookup out of model and screenshot fallback. */
    fun explicitLookup(command: String) = explicit.matches(normalize(command))

    fun recipient(command: String, inWhatsApp: Boolean): String? {
        val words = normalize(command)
        val match = explicit.matchEntire(words)
        val raw = when {
            match != null -> match.groupValues.drop(1).first(String::isNotEmpty)
            inWhatsApp && ChatTargets.isChatRequest(words) -> ChatTargets.namedRecipient(words)
            inWhatsApp && words.startsWith("search for ") -> words.removePrefix("search for ")
            else -> null
        } ?: return null
        val name = (chat.matchEntire(raw)?.groupValues?.get(1) ?: raw)
            .removeSuffix(" chat").removeSuffix(" conversation").removeSuffix("'s").trim()
        return name.takeIf { it.length in 2..59 && person.matches(it) && !other.containsMatchIn(it) &&
            SpokenContacts.validName(it) }
    }
}
