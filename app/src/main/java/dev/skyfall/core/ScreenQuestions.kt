package dev.skyfall.core

import kotlinx.coroutines.CancellationException

/** Read-only commands. Neither a missing key nor a failed answer can turn a question into a tap. */
object ScreenQuestions {
    private enum class Kind { COMMAND, OVERVIEW, APP, VISUAL, OTHER_QUESTION }

    // Java and Android disagree about whether accented letters are word characters in \b.
    private const val START = """(?<![\p{L}\p{M}\p{N}_])"""
    private const val END = """(?![\p{L}\p{M}\p{N}_])"""
    private val courtesy = Regex("""^(?:please |por favor |(?:can|could|would) you (?:please )?|puedes )+""")
    private val question = Regex(
        """^(?:what|whats|which|where|why|when|who|how|is|are|does|do (?:i|you|we|they)|describe|read|summari[sz]e|explain|tell me|""" +
            """(?:de )?qu[eé]|cu[aá]l|cu[aá]nt[ao]s?|d[oó]nde|c[oó]mo|lee|resume|dime)$END""",
    )
    private val overview = Regex(
        """(?:tell me )?(?:(?:what(?:'s|s| is| do (?:you|i) see| can you see)|describe|read|summari[sz]e) """ +
            """(?:on )?(?:(?:this|the|my|your) )?(?:phone )?(?:screen|display)|what (?:do you|can you|do i) see(?: here)?|""" +
            """(?:describe|lee|resume|(?:dime )?qu[eé] (?:hay|ves) en) (?:la|esta|mi) pantalla|qu[eé] ves(?: aqu[ií])?)""",
    )
    private val currentApp = Regex(
        """(?:(?:what|which) app (?:is (?:this|open)|am i (?:in|using))|(?:en )?qu[eé] (?:app|aplicación) (?:es esta|estoy|está abierta))""",
    )
    // Asking how to use a feature does not authorize sharing the screen, even for "photo" or "display".
    private val howTo = Regex(
        """^(?:(?:tell|show|teach) me |explain (?:to me )?|(?:me )?(?:puedes )?(?:decir|dime|explica|explícame) )?""" +
            """(?:how to|(?:how|where) (?:do|can|could|should|would) (?:i|we|you)(?! look in )|""" +
            """what (?:do|can|should) i (?:tap|press|click|open)|what(?:'s| is) (?:the |a )?(?:best )?way to|""" +
            """c[oó]mo (?!se ve$END|se ven$END|es$END|son$END|luce$END)\p{L}+|d[oó]nde (?:puedo|encuentro|debo))$END""",
    )
    // A general question about colours, photos or a menu is not permission to send a screenshot.
    private val visualReference = Regex(
        """$START(?:(?:on|in|from) (?:(?:my|your|the|this) )?(?:phone )?(?:screen|display)|""" +
            """(?:this|that|these|those) (?:screen|display|screenshot|photos?|pictures?|images?|icons?|buttons?|menu)|""" +
            """(?:shown|visible) here|en (?:mi |la |esta )?pantalla|""" +
            """(?:est[aeo]s?|es[aeo]s?) (?:pantalla|captura|fotos?|imagen|imágenes|iconos?|botón|menú)|""" +
            """(?:iconos?|imágenes|fotos?) (?:hay |ves )?aqu[ií])$END""",
    )
    private val navigation = Regex(
        """(?:open|show|find|locate|look for|go to|take me to|navigate to|switch to|tap|click|abre|muestra|busca|ve a|toca) """ +
            """[\p{L}][\p{L} -]{0,75}""",
    )
    private val sensitive = Regex(
        """(?i)$START(?:type|enter|write|dictate|paste|say|create|add|edit|save|share|message|chat|email|call|reply|""" +
            """send|submit|post|publish|tweet|compose|delete|remove|buy|purchase|pay|order|checkout|transfer|install|""" +
            """change|enable|disable|turn|set|toggle|confirm|accept|allow|agree|reset|cancel|sign|login|password|""" +
            """erase|clear|uninstall|apply|subscribe|join|block|report|forward|upload|download|grant|approve|unlock|""" +
            """pin|code|account|card|bank|wallet|key|enviar|envía|publicar|escribe|pagar|comprar|eliminar|""" +
            """borrar|borr[aá]|aceptar|confirmar|permitir|guardar|contraseña|clave|cuenta)$END""",
    )

    private fun kind(utterance: String): Kind {
        val text = utterance.lowercase().replace('’', '\'').replace(Regex("""[\s,.:;!?¿¡]+"""), " ").trim()
            .replaceFirst(courtesy, "").removeSuffix(" please").removeSuffix(" por favor")
        return when {
            // "Resume" can be the Spanish request to summarize. Only an exact control is a command.
            StopwatchCommands.isControl(utterance) -> Kind.COMMAND
            currentApp.matches(text) -> Kind.APP
            overview.matches(text) -> Kind.OVERVIEW
            howTo.containsMatchIn(text) -> Kind.OTHER_QUESTION
            !question.containsMatchIn(text) -> Kind.COMMAND
            visualReference.containsMatchIn(text) -> Kind.VISUAL
            else -> Kind.OTHER_QUESTION
        }
    }

    fun isQuestion(utterance: String) = kind(utterance) != Kind.COMMAND
    fun isOverview(utterance: String) = kind(utterance) == Kind.OVERVIEW

    fun needsPixels(utterance: String, nodes: List<UiNode>): Boolean = when (kind(utterance)) {
        Kind.VISUAL -> true
        Kind.OVERVIEW -> labels(nodes).size < 2
        else -> false
    }

    /** Do not read out input values. Selected controls are often the current tab. */
    private fun labels(nodes: List<UiNode>) = nodes.asSequence()
        .filterNot { it.editable }
        .sortedByDescending { it.selected }
        .map { it.label.trim() }
        .filter { it.isNotBlank() }
        .distinctBy { it.lowercase() }
        .take(6)
        .toList()

    /**
     * Optional last resort for a missed navigation command. The only possible output is an answer.
     * A provider cannot supply new wording, coordinates, a tool call, or a follow-up command.
     */
    suspend fun navigationAdvice(
        command: String,
        clause: String,
        snap: ScreenSnap,
        stepIndex: Int,
        vision: VisionFallback,
        signals: RunSignals,
    ): StepLog? {
        if (signals.stopped() || !vision.navigationAdvice || !vision.configured || isQuestion(clause)) return null
        signals.advice(AdviceDecision.INELIGIBLE)
        val request = clause.lowercase().trim().trimEnd('.', '?', '!').replaceFirst(courtesy, "")
        if (!navigation.matches(request) || sensitive.containsMatchIn(command) || sensitive.containsMatchIn(request)) return null
        if (snap.header.keyboard || snap.header.packageName == "dev.skyfall" ||
            snap.nodes.any { it.editable || it.packageName == "dev.skyfall" }
        ) {
            signals.advice(AdviceDecision.INPUT_VISIBLE)
            return null
        }
        val controls = snap.nodes.filter { it.clickable && it.label.isNotBlank() }
        val unique = controls.groupingBy { it.label.lowercase() }.eachCount()
        val allowed = controls.filter { node ->
            node.enabled && node.role in setOf("button", "tab", "item", "text") && node.label.length <= 48 &&
                !sensitive.containsMatchIn(node.label) && !sensitive.containsMatchIn(node.contentDescription) &&
                !sensitive.containsMatchIn(node.resourceId.replace('_', ' ')) &&
                !WriteActionSafeguard.requiresExplicitRequest(AgentAction.Tap(node.id), snap.nodes) &&
                unique[node.label.lowercase()] == 1
        }
        if (allowed.isEmpty()) {
            signals.advice(AdviceDecision.NO_VERIFIABLE_CONTROL)
            return null
        }
        signals.advice(AdviceDecision.CAPTURE_REQUESTED)
        val prompt = "Which visible navigation control helps with “$clause”? " +
            "Return only its exact label. Never suggest a change, submission, or purchase. If unsure return NONE."
        signals.overlay("Vision fallback", clause, null)
        val response = ask(vision, prompt)
        val label = response.text.trim().removeSurrounding("\"").removeSurrounding("“", "”")
        val control = allowed.singleOrNull { it.label.equals(label, ignoreCase = true) }
        val error = when {
            signals.stopped() || !vision.navigationAdvice -> "stopped"
            response.error != null -> response.error
            control == null || label.equals("NONE", true) -> "I couldn’t verify a navigation hint. No tap made."
            else -> null
        }
        val text = if (error == null && control != null) "Try “${control.label}”. No tap made." else ""
        val failure = when {
            error == null -> null
            error == "stopped" -> Failure.CANCELLED
            response.error != null -> response.failure ?: Failure.INVALID_RESPONSE
            else -> Failure.UNVERIFIED_HINT
        }
        return answerStep(command, stepIndex, Paths.VLM, text, error, response.totalMs).copy(
            failure = failure, visionUse = VisionUse.NAVIGATION_HINT, vision = response.trace,
        )
    }

    private suspend fun ask(vision: VisionFallback, question: String): VisionAnswer = try {
        // Only the screenshot and question are needed. Do not send extra accessibility metadata.
        vision.ask(question, "")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        VisionAnswer("", 0, "I couldn’t read the screenshot.", Failure.INVALID_RESPONSE)
    }

    private fun answerStep(
        command: String,
        stepIndex: Int,
        path: String,
        answer: String,
        error: String?,
        elapsed: Long,
    ): StepLog {
        val ok = error == null && answer.isNotBlank()
        return StepLog(
            command = command,
            step = stepIndex,
            path = path,
            action = if (ok) AgentAction.Answer(answer).display() else "answer()",
            tool = "answer",
            args = if (ok) mapOf("text" to answer) else emptyMap(),
            ttftMs = 0,
            totalMs = elapsed,
            executed = ok,
            pass = ok,
            detail = error ?: answer,
            parsed = if (ok) "answer $answer" else "",
        )
    }

    suspend fun answer(
        command: String,
        clause: String,
        snap: ScreenSnap,
        stepIndex: Int,
        vision: VisionFallback,
        signals: RunSignals,
    ): StepLog {
        val started = System.nanoTime()
        signals.intent(CommandKind.SCREEN_QUESTION)
        var path = Paths.FAST
        fun result(answer: String = "", error: String? = null, elapsed: Long = 0) =
            answerStep(command, stepIndex, path, answer, error, maxOf(elapsed, (System.nanoTime() - started) / 1_000_000L))

        if (signals.stopped()) return result(error = "stopped")
        if (snap.header.windowUnavailable) {
            return result(error = "Android hasn’t shared this screen with Skyfall. I can’t read it.")
        }
        val visible = labels(snap.nodes)
        when (kind(clause)) {
            Kind.APP -> return if (snap.header.app.isNotBlank()) result(snap.header.app)
                else result(error = "I can’t identify the current app.")
            Kind.OVERVIEW -> if (visible.size >= 2 || !vision.configured && visible.isNotEmpty()) {
                return result(visible.joinToString(", ") { "“$it”" })
            }
            Kind.VISUAL -> Unit
            else -> return result(error = "I can describe this screen. Try “What’s on my screen?”")
        }
        if (!vision.configured) return result(error = "I need a vision key in Settings to read the image.")
            .copy(failure = Failure.NO_KEY)

        path = Paths.VLM
        signals.overlay("Vision fallback", clause, null)
        val response = ask(vision, clause)
        if (signals.stopped()) return result(error = "stopped", elapsed = response.totalMs)
            .copy(failure = Failure.CANCELLED, visionUse = VisionUse.SCREEN_QUESTION)
        val text = response.text.trim()
        val error = response.error ?: if (AnswerText.isEcho(text, clause)) "No answer from vision." else null
        return result(text, error, response.totalMs).copy(
            failure = when {
                error == null -> null
                response.error != null -> response.failure ?: Failure.INVALID_RESPONSE
                else -> Failure.ECHO
            },
            visionUse = VisionUse.SCREEN_QUESTION,
            vision = response.trace,
        )
    }
}
