package dev.skyfall.core

import dev.skyfall.core.CalendarControls.Field
import dev.skyfall.core.CalendarControls.Picker
import kotlinx.coroutines.delay

/** Follow-up commands only. An event draft is created separately by CalendarDraft and ACTION_INSERT. */
object CalendarCommands {
    private val spaces = Regex("""\p{Zs}+""")
    private val courtesy = Regex("""^(?:actually,? |(?:can|could|would) you )?(?:please,? |por favor,? )?""")
    private val today = Regex("""(?:go to|jump to|show|open|tap) today|(?:ir a|ve a|abre) hoy""")
    private val search = Regex("""(?:open|tap) (?:calendar )?search|(?:abrir|abre) (?:la )?búsqueda""")
    private val field = """(?:start|end) time|time|hora(?: de (?:inicio|fin))?"""
    private val open = Regex("""(?:open|tap|show|change|set|abre|toca|cambia) (?:the |la )?($field)(?: picker)?""")
    private val change = Regex(
        """(?:change|set|move|make|adjust|cambia|pon|ajusta) (?:the |la )?($field|it|that|this) """ +
            """(?:(?:to|at|a las|a la|a) )?(.+?)(?: instead)?""",
    )
    private val clockWords = Regex("""(?:[0-9]{1,2})(?:[: ][0-9]{1,2})?(?: ?[ap]\.? ?m\.?)?""")
    private val timeRequest = Regex("""\b(?:start time|end time|time picker|hora de inicio|hora de fin)\b""")
    private val timeVerb = Regex("""\b(?:change|set|move|make|adjust|open|tap|show|cambia|pon|ajusta|abre|toca)\b""")
    private val submission = Regex("""\b(?:save|submit|send|invite|delete|guardar|guarda|enviar|eliminar|invitar)\b""")
    private val applyPicker = Regex("""\b(?:ok|okay|accept|confirm|aceptar|confirmar)\b""")
    private val unsafe = Regex("""[\p{Cc}\p{Cf}]""")

    private fun words(command: String) = courtesy.replaceFirst(
        spaces.replace(command.lowercase(), " ").trim(' ').trimStart('¿', '¡').trimEnd('.', '?', '!'), "",
    )

    fun requested(command: String, snap: ScreenSnap): Boolean {
        val text = words(command)
        if (snap.header.packageName != CalendarControls.PACKAGE) {
            // Do not hand a calendar-specific correction on an unrelated screen to a general UI model.
            return !DraftCommands.isType(text) && timeVerb.containsMatchIn(text) &&
                (timeRequest.containsMatchIn(text) || change.matchEntire(text)?.groupValues?.get(1) in setOf("time", "hora"))
        }
        if (today.matches(text) || search.matches(text) || open.matches(text) || change.matches(text) ||
            clockWords.matches(text)) return true
        val inPicker = CalendarControls.looksLikePicker(snap.nodes)
        if (DraftCommands.isType(text)) return inPicker
        if (inPicker && applyPicker.containsMatchIn(text)) return true
        return submission.containsMatchIn(text) || timeVerb.containsMatchIn(text) &&
            (timeRequest.containsMatchIn(text) || "the time" in text || "la hora" in text || inPicker)
    }

    private fun field(value: String): Field? = when (value) {
        "start time", "hora de inicio" -> Field.START
        "end time", "hora de fin" -> Field.END
        else -> null
    }

    suspend fun run(
        command: String,
        initialSnap: ScreenSnap,
        port: DevicePort,
        signals: RunSignals,
    ): List<StepLog> {
        val start = System.nanoTime()
        fun result(reason: String, failure: Failure? = null, tool: String = "tap", review: Boolean = false): List<StepLog> {
            val elapsed = (System.nanoTime() - start) / 1_000_000L
            val ok = failure == null
            return listOf(StepLog(command, 1, Paths.FAST, "Calendar", if (ok) tool else "", emptyMap(),
                0, elapsed, ok, ok && elapsed < StandardEval.FAST_PATH_BUDGET_MS, reason,
                forReview = review, failure = failure))
        }
        fun cancelled() = result("cancelled", Failure.CANCELLED)
        fun changed() = if (signals.stopped()) cancelled() else
            result("Calendar changed. Check the time before continuing.", Failure.SCREEN_CHANGED)
        fun unsupported() = result(
            "Open the time picker in Calendar and switch to the keyboard. I left OK and Save untouched.",
            Failure.CALENDAR_TIME_UNSUPPORTED,
        )
        fun notReady() = result("Open a new event in Google Calendar and tap its start or end time.",
            Failure.CALENDAR_NOT_READY)
        if (signals.stopped()) return cancelled()
        if (!CalendarControls.verified(initialSnap)) return notReady()
        val text = words(command)
        if (unsafe.containsMatchIn(command) || submission.containsMatchIn(text)) {
            return result("Review and save the event yourself in Calendar.", Failure.UNSUPPORTED_REQUEST)
        }
        if (today.matches(text) || search.matches(text)) {
            signals.intent(CommandKind.CALENDAR_NAVIGATION)
            val button = CalendarControls.toolbar(initialSnap.nodes, today.matches(text)) ?: return notReady()
            if (port.captureScreen() != initialSnap || signals.stopped()) return changed()
            val done = port.execute(AgentAction.Tap(button.id), initialSnap.nodes)
            return if (done.ok) result(button.label) else result("Calendar did not open that control.", Failure.ACTION_FAILED)
        }

        val navigation = open.matchEntire(text)
        val edit = change.matchEntire(text)
        val requestedField = field((navigation ?: edit)?.groupValues?.get(1).orEmpty())
        var current = initialSnap
        if (current.header.treeLimited) return unsupported()
        var picker = CalendarControls.picker(current.nodes)
        val desired = CalendarDraft.correctionTime(
            edit?.groupValues?.get(2) ?: text,
            verified24HourPicker = picker != null && picker.material && !picker.twelveHour,
        )
        if (navigation == null && desired == null) {
            return result("Say a time with AM or PM, such as “Change the start time to 3:30 PM”.", Failure.UNSUPPORTED_REQUEST)
        }

        val selected = requestedField ?: picker?.field ?: Field.START
        val editor = if (picker == null) CalendarControls.newEvent(current.nodes, selected) else null
        if (picker == null && editor == null) {
            return if (CalendarControls.looksLikePicker(current.nodes)) unsupported() else notReady()
        }
        if (picker != null && requestedField != null && picker.field != requestedField) {
            return result("I can't verify which time is open. Check the picker, then say “Set the time to 3 PM”.",
                Failure.CALENDAR_TIME_UNSUPPORTED)
        }
        val label = when {
            picker != null && picker.field == null -> "time"
            selected == Field.START -> "start time"
            else -> "end time"
        }
        if (signals.stopped() || port.captureScreen() != current || signals.stopped()) return changed()
        if (desired != null && desired == (editor?.time ?: picker?.time))
            return result("The $label is already $desired.", tool = "done", review = true)
        signals.overlay("Working", "Calendar $label", null)

        // After switching modes, Android may move the picker to make room for the keyboard.
        // Allow only layout/focus changes, never changes to controls, their values, or the window.
        fun sameControls(next: ScreenSnap): Boolean {
            if (next == current) return true
            if (next.header.copy(keyboard = current.header.keyboard) != current.header ||
                next.nodes.size != current.nodes.size || CalendarControls.picker(current.nodes, picker?.twelveHour == false) == null)
                return false
            // Material reuses a single unnamed input. Recheck which chip is active after layout changes.
            if (picker?.material == true && CalendarControls.picker(next.nodes)?.material != true) return false
            return next.nodes.indices.all { i ->
                val old = current.nodes[i]
                next.nodes[i].copy(bounds = old.bounds, focused = old.focused) == old
            }
        }

        // One dispatch per verified control. Poll only for readback, never repeat a write.
        suspend fun perform(action: AgentAction, reselect: Boolean = false, check: (Picker) -> Boolean): Picker? {
            if (signals.stopped() || !sameControls(port.captureScreen()) || signals.stopped()) return null
            val known24Hour = picker?.twelveHour == false
            val executed = port.execute(action, current.nodes)
            if (!executed.ok && !executed.pendingReadback) return null
            repeat(10) { attempt ->
                if (attempt > 0) delay(80)
                if (signals.stopped()) return null
                val next = port.captureScreen()
                if (!CalendarControls.verified(next) || next.header.treeLimited) return null
                if (reselect || !sameControls(next)) {
                    val updated = CalendarControls.picker(next.nodes, known24Hour)
                    if (updated == null) {
                        // The keyboard may be laid out before the checked chip receives focus.
                        // Wait for that transition without repeating the tap or typing into a partial UI.
                        if (action is AgentAction.Tap && picker?.material == true &&
                            next.nodes.first().windowId == current.nodes.first().windowId &&
                            CalendarControls.looksLikePicker(next.nodes)) return@repeat
                        return null
                    }
                    if (!check(updated)) return null
                    current = next
                    return updated
                }
            }
            return null
        }

        if (editor != null) {
            picker = perform(AgentAction.Tap(editor.node.id)) {
                it.time == editor.time && (it.field == null || it.field == selected)
            } ?: return changed()
        }
        var state = picker ?: return unsupported()
        if (desired == null) return result("Calendar $label picker open.", review = true)
        suspend fun switchMode(): Picker? {
            val toggle = state.modeSwitch ?: return null
            return perform(AgentAction.Tap(toggle.id)) {
                it.sameDialog(state) && it.numeric != state.numeric && it.time == state.time
            }
        }
        if (!state.numeric && state.modeSwitch == null) return unsupported()
        if (state.numeric && state.twelveHour && state.time.hour / 12 != desired.hour / 12) {
            state = switchMode() ?: return if (signals.stopped()) cancelled() else unsupported()
            if (state.modeSwitch == null) return unsupported()
        }
        // Some Android clocks show PM while their keyboard is still initialized to AM.
        // Explicitly select the requested period even when already checked. Verify both
        // the clock and the numeric picker before allowing an hour or minute write.
        if (!state.numeric && state.twelveHour) {
            val target = state.periodFor(desired) ?: return unsupported()
            val alreadySelected = state.time.hour / 12 == desired.hour / 12
            val expected = if (alreadySelected) state.time else state.time.plusHours(12)
            state = perform(AgentAction.Tap(target.id), reselect = alreadySelected) {
                it.sameDialog(state) && it.time == expected && !it.numeric
            } ?: return changed()
        }
        if (!state.numeric) state = switchMode() ?: return if (signals.stopped()) cancelled() else unsupported()
        suspend fun activate(hour: Boolean): Picker? {
            val control = if (hour) state.hour else state.minute
            if (control.editable) return state
            if (!state.material || !state.numeric) return null
            return perform(AgentAction.Tap(control.id)) {
                it.sameDialog(state) && it.numeric && it.time == state.time &&
                    (if (hour) it.hour else it.minute).editable
            }
        }
        if (state.time.hour != desired.hour) {
            state = activate(hour = true) ?: return changed()
            val hour = if (state.twelveHour) ((desired.hour + 11) % 12 + 1).toString()
                else desired.hour.toString().padStart(2, '0')
            state = perform(AgentAction.Type(state.hour.id, hour)) {
                it.sameDialog(state) && it.numeric && it.hour.inputValue == hour &&
                    it.time == state.time.withHour(desired.hour)
            } ?: return changed()
        }
        if (state.time.minute != desired.minute) {
            state = activate(hour = false) ?: return changed()
            val minute = desired.minute.toString().padStart(2, '0')
            state = perform(AgentAction.Type(state.minute.id, minute)) {
                it.sameDialog(state) && it.numeric && it.minute.inputValue == minute && it.time == desired
            } ?: return changed()
        }
        if (state.time != desired || signals.stopped() || !sameControls(port.captureScreen())) return changed()
        return result("Set $label to $desired in the picker. Review it, then tap OK yourself. Nothing was saved.",
            tool = "type", review = true)
    }
}
