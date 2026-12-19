package dev.skyfall.core

/** Identify one chat for navigation. A malformed lookup must never become an app name or a model prompt. */
object WhatsAppOpen {
    // Java 21's default word boundary can split María into Marí + the preposition "a".
    // Match Unicode letters and combining marks consistently on Android and desktop Java.
    private const val START = """(?<![\p{L}\p{M}\p{N}_])"""
    private const val END = """(?![\p{L}\p{M}\p{N}_])"""
    private const val APP = """(?:what'?s ?app|wasap|gu[aá]sap)"""
    private const val FIND = """(?:search(?: for)?|look up|look for|find|busca(?:r)?|b[uú]scame|encuentra|encontrar|localiza)"""
    private const val OPEN = """(?:open(?: up)?|go to|take me to|show(?: me)?|pull up|abre|abrir|[aá]breme|ve a|ir a|mu[eé]strame|mostrar)"""
    private const val VERB = """(?:$FIND|$OPEN|launch|select|tap(?: on)?|click(?: on)?|toca|selecciona)"""
    private const val NOUN = """(?:chat|thread|conversation|contact|conversaci[oó]n|contacto)"""
    private const val ARTICLE = """(?:the|my|a|el|la|mi|un|una)"""
    private const val PREP = """(?:with the name|with|for|of|named|called|con el nombre de|con|de|llamad[oa])"""
    private const val WHERE = """(?:in|on|en|por)"""
    private val spaces = Regex("""\p{Zs}+""")
    private val unsafe = Regex("""[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]""")
    private val polite = Regex("""^(?:please|por favor),? |,? (?:please|por favor)$""")
    private val question = Regex("""^(?:(?:can|could|would) you|(?:me )?(?:puedes|podr[ií]as)) """)
    private val verb = Regex("""^$VERB """)
    private val search = Regex("""^$FIND """)
    private val app = Regex("""${START}${APP}$END""")
    private val appOnly = Regex("""(?:$VERB )?(?:(?:my|mi) )?$APP""")
    private val appFirst = Regex("""^(?:$WHERE )?(?:(?:my|mi) )?$APP[,:]? """)
    private val appLast = Regex(""" $WHERE (?:(?:my|mi) )?$APP$""")
    private val spanishPossessive = Regex("""^(?:el |mi )?$APP de """)
    private val possessive = Regex("""'s $APP$""")
    private val appInside = Regex(""" (?:(?:$WHERE|de) )?$APP (?=$PREP |${NOUN}$END)""")
    private val continuation = Regex("""^(?:(?:and then|and|then|y luego|y|despu[eé]s) )?$VERB """)
    private val objectPrefix = Regex("""^(?:$ARTICLE )?$NOUN (?:$PREP )?""")
    private val byName = Regex("""^(?:(?:the|my) name|(?:el|mi) nombre(?: de)?|(?:the )?person (?:named|called)) """)
    private val objectSuffix = Regex("""(?:'s| s)? $NOUN$""")
    private val searchThenOpen = Regex(""" (?:and open (?:it|the chat|the conversation)|y abre (?:el chat|la conversaci[oó]n))$""")
    private const val CHAT = """(?:chat|conversation|thread|conversaci[oó]n)"""
    private val byPosition = Regex(
        """(?:the |my |el |la |mi )?(?:(?:visible )?$CHAT (?:number |n[uú]mero |# ?)?(\w+)|""" +
            """(\w+) (?:visible )?(?:$CHAT|one))(?: in the list| from the top| on the list| de la lista| visible)?""",
    )
    private val notName = Regex(
        """$START(?:new|chats|calls|archived|settings|updates|business|search|contacts|tap|press|click|select|""" +
            """type|write|send|call|delete|swipe|scroll|reply|add|block|post|go|open|launch|show|find|look|""" +
            """do|don't|not|never|no|or|and|then|on|in|to|for|with|my|a|the|un|una|mi|en|con|por|""" +
            """name|nombre|person|persona|named|called|llamad[oa]|saying|diciendo|without|sin|is|es|""" +
            """nuevo|nueva|ajustes|archivados|llamadas|contactos|buscar|abrir|enviar|envía|manda|""" +
            """escribe|escribir|borra|elimina|pulsa|luego|después|favor|$APP|$NOUN)$END""",
    )
    private val ui = Regex(
        """(?:$ARTICLE )?(?:new chat|new group|chats|calls|updates|communities|archived|favorites|unread|all|""" +
            """search|search bar|settings|contacts|messages|more|nuevo chat|nuevo grupo|llamadas|mensajes|novedades|""" +
            """comunidades|archivados|favoritos|no leídos|todos|buscar|ajustes|contactos)""",
    )
    private val appWords = Regex(
        """$START(?:google|android|play|store|maps|clock|alarms?|stopwatch|timer|settings|camera|calendar|""" +
            """messages|photos|gmail|youtube|skyfall|app|apps|wi-?fi|bluetooth|mapas|reloj|alarmas?|""" +
            """cronómetro|temporizador|configuraci[oó]n|c[aá]mara|calendario|mensajes|fotos|aplicaci[oó]n)$END""",
    )

    private fun normalize(command: String): String {
        val words = spaces.replace(command.lowercase().replace('’', '\''), " ")
            .trim(' ').trimStart('¿', '¡').trimEnd('.', '?', '!').trim(' ')
        return polite.replace(question.replaceFirst(polite.replace(words, ""), ""), "")
    }

    /** A single request for a visible chat. Never accept a name, trailing instruction or draft here. */
    fun ordinal(command: String): Int? {
        if (unsafe.containsMatchIn(command)) return null
        val words = normalize(command)
        val raw = when {
            app.containsMatchIn(words) -> explicitName(words)
            verb.containsMatchIn(words) -> verb.replaceFirst(words, "")
            else -> null
        } ?: return null
        val match = byPosition.matchEntire(raw) ?: return null
        return ChatTargets.positionOf(match.groupValues[1].ifBlank { match.groupValues[2] })
    }

    /** The refusal boundary is wider than the accepted grammar, including incomplete names and chains. */
    fun explicitLookup(command: String): Boolean {
        val words = normalize(command)
        if (!app.containsMatchIn(words) || appOnly.matches(words)) return false
        return verb.containsMatchIn(words) || appFirst.containsMatchIn(words) ||
            words.startsWith("don't ") || words.startsWith("do not ") || words.startsWith("no ")
    }

    /** Called only on a verified WhatsApp screen, after attempting recipient(). */
    fun contextualLookup(command: String): Boolean {
        val words = normalize(command)
        if (app.containsMatchIn(words) || !verb.containsMatchIn(words)) return false
        if (ChatTargets.isChatRequest(words) && ChatTargets.namedRecipient(words) == null) return false
        val rest = verb.replaceFirst(words, "")
        if (ui.matches(rest)) return false
        return search.containsMatchIn(words) || objectPrefix.containsMatchIn(rest) ||
            objectSuffix.containsMatchIn(rest) || ChatTargets.isChatRequest(words)
    }

    fun recipient(command: String, inWhatsApp: Boolean): String? {
        if (unsafe.containsMatchIn(command)) return null
        // The only allowed continuation denotes the same navigation, never an additional action.
        val words = searchThenOpen.replaceFirst(normalize(command), "")
        val raw = when {
            app.containsMatchIn(words) -> explicitName(words)
            inWhatsApp && contextualLookup(words) -> verb.replaceFirst(words, "")
            else -> null
        } ?: return null
        val name = when {
            objectPrefix.containsMatchIn(raw) -> objectPrefix.replaceFirst(raw, "")
            byName.containsMatchIn(raw) -> byName.replaceFirst(raw, "")
            objectSuffix.containsMatchIn(raw) -> objectSuffix.replaceFirst(raw, "")
            else -> raw.removePrefix("a ")
        }
        return validated(name)
    }

    private fun explicitName(words: String): String? {
        if (app.findAll(words).take(2).count() != 1) return null
        if (appFirst.containsMatchIn(words)) {
            // "In WhatsApp, open the chat with …"
            val rest = appFirst.replaceFirst(words, "")
            return if (verb.containsMatchIn(rest)) verb.replaceFirst(rest, "") else null
        }
        if (!verb.containsMatchIn(words)) return null
        val rest = verb.replaceFirst(words, "")
        return when {
            spanishPossessive.containsMatchIn(rest) -> spanishPossessive.replaceFirst(rest, "")
            // "Open WhatsApp and search for …", "Busca en WhatsApp a …"
            appFirst.containsMatchIn(rest) -> {
                val query = continuation.replaceFirst(appFirst.replaceFirst(rest, ""), "")
                query.removePrefix("for ").removePrefix("with ").removePrefix("con ").removePrefix("to ")
            }
            // "Open the chat with … on WhatsApp"
            appLast.containsMatchIn(rest) -> appLast.replaceFirst(rest, "")
            possessive.containsMatchIn(rest) -> possessive.replaceFirst(rest, "")
            // "Open the WhatsApp chat with …", "Abre el chat de WhatsApp con …"
            appInside.containsMatchIn(rest) -> appInside.replaceFirst(rest, " ")
            else -> null
        }
    }

    /** A bare name is only meaningful in WhatsApp. Never reinterpret known app or navigation names. */
    fun contextualFullName(command: String): String? {
        if (unsafe.containsMatchIn(command)) return null
        val words = normalize(command)
        if (!words.startsWith("open ") && !words.startsWith("abre ")) return null
        val name = words.substringAfter(' ')
        if (appWords.containsMatchIn(name)) return null
        return validated(name)
    }

    private fun validated(name: String): String? = name.takeIf {
        !ui.matches(it) && !notName.containsMatchIn(it) && SpokenContacts.validName(it)
    }
}
