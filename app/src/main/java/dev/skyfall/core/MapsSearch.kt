package dev.skyfall.core

/** Match the whole, unmodified utterance before splitting any other commands. */
object MapsSearch {
    // Broader than the accepted syntax so a rejected request cannot fall through to a tap.
    private val request = Regex(
        """^(?:please\s+)?(?:find|search|look\s+up|navigate|directions?|route|drive|take me|get directions)\b""",
        RegexOption.IGNORE_CASE,
    )
    // Offline speech sometimes drops the final s from "Google Maps".
    private val maps = Regex("""\b(?:maps|google +map)\b""", RegexOption.IGNORE_CASE)
    private val lookup = Regex(
        """(?:please +)?(?:find|search +for|look +up) +([\p{L}\p{Nd}][\p{L}\p{M}\p{Nd} ,.-]{0,119}?)""" +
            """ +(?:on|in) +(?:maps|google +maps?)[.!?]?""",
        RegexOption.IGNORE_CASE,
    )
    private val ambiguous = Regex(
        """\b(?:and|then|or|after|before|also|next|maps|find|search|look +up|open|launch|tap|press|click|""" +
            """scroll|swipe|go|start|turn|navigate|navigation|directions?|routes?|drive|driving|walk|walking|""" +
            """from|to|via|take|send|type|write|enter|dictate|say|text|messages?|call|share|post|""" +
            """pay|buy|delete|publish|submit|compose|email|paste|reply|forward|save|whatsapp|""" +
            """my|me|home|work|contacts?|password|pin)\b|\.\p{L}|\d{7}""",
        RegexOption.IGNORE_CASE,
    )

    fun isRequest(utterance: String): Boolean =
        request.containsMatchIn(utterance.trimStart()) && maps.containsMatchIn(utterance)

    /** Return only a literal place query for the dedicated Maps search action. */
    fun query(utterance: String): String? {
        if (utterance.length > 180) return null
        val place = lookup.matchEntire(utterance.trim(' '))?.groupValues?.get(1) ?: return null
        return place.takeIf { it.any(Char::isLetter) && !ambiguous.containsMatchIn(it) }
    }
}
