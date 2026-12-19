package dev.skyfall.core

import java.time.LocalTime

/** Strict Google Calendar UI evidence. Never expose the event Save or picker OK buttons as actions. */
internal object CalendarControls {
    const val PACKAGE = "com.google.android.calendar"
    enum class Field { START, END }
    data class TimeButton(val node: UiNode, val time: LocalTime)
    data class Picker(
        val hour: UiNode,
        val minute: UiNode,
        val time: LocalTime,
        val field: Field?,
        val twelveHour: Boolean,
        private val amButton: UiNode?,
        private val pmButton: UiNode?,
        val modeSwitch: UiNode?,
    ) {
        fun periodFor(desired: LocalTime): UiNode? = if (desired.hour < 12) amButton else pmButton
        val numeric get() = hour.editable
        fun sameDialog(other: Picker): Boolean = hour.windowId == other.hour.windowId &&
            twelveHour == other.twelveHour && field == other.field
    }

    private val UiNode.resource get() = resourceId.substringAfterLast('/')
    private val UiNode.words get() = label.trim().lowercase()
    private val UiNode.button get() = enabled && clickable && !editable && !scrollable
    private val digits = Regex("[0-9]{1,2}")
    private val spaces = Regex("""\p{Zs}+""")
    private val periodLabels = setOf("am", "pm")
    private val headerIds = setOf("toolbar_title", "action_bar_title", "new_event_title", "event_editor_title")
    private val titleIds = setOf("title", "event_title", "title_input")
    private val startIds = setOf("start_time", "start_time_button", "start_time_text")
    private val endIds = setOf("end_time", "end_time_button", "end_time_text")

    fun verified(snap: ScreenSnap): Boolean {
        val window = snap.nodes.firstOrNull()?.windowId ?: return false
        return !snap.header.manual && !snap.header.windowUnavailable && !snap.header.protectedContent &&
            snap.header.packageName == PACKAGE &&
            window >= 0 && snap.nodes.all { it.packageName == PACKAGE && it.windowId == window } &&
            snap.nodes.distinctBy { it.id }.size == snap.nodes.size
    }

    /** Require the actual schedule toolbar. An event title can itself be "Search" or "Today". */
    fun toolbar(nodes: List<UiNode>, today: Boolean): UiNode? {
        val search = nodes.singleOrNull { it.resource == "action_search" } ?: return null
        val jump = nodes.singleOrNull { it.resource == "action_today" } ?: return null
        if (!search.button || !jump.button || search.words !in setOf("search", "buscar") ||
            jump.words !in setOf("jump to today", "go to today", "ir a hoy", "hoy") ||
            nodes.any { it.editable }) return null
        return if (today) jump else search
    }

    /** A title field and Save are also present on existing events. Require a separate new-event marker. */
    fun newEvent(nodes: List<UiNode>, field: Field): TimeButton? {
        if (nodes.count { it.resource in headerIds && !it.editable && it.words in setOf("new event", "nuevo evento") } != 1 ||
            nodes.count { it.resource in titleIds && it.editable } != 1 ||
            nodes.any { it.words in setOf("edit event", "editar evento", "delete event", "eliminar evento") ||
                it.resource in setOf("all_day", "all_day_switch") && (it.checked || it.selected) }) return null
        fun button(ids: Set<String>): TimeButton? {
            val control = nodes.singleOrNull { it.resource in ids }?.takeIf { it.button } ?: return null
            val time = CalendarDraft.correctionTime(spaces.replace(control.words, " ")) ?: return null
            return TimeButton(control, time)
        }
        val start = button(startIds) ?: return null
        val end = button(endIds) ?: return null
        return if (field == Field.START) start else end
    }

    /** Android TimePickerDialog, either its analog header or its two separate numeric inputs. */
    fun picker(nodes: List<UiNode>, known24Hour: Boolean = false): Picker? {
        fun control(id: String) = nodes.singleOrNull { it.resource == id }?.takeIf { it.enabled }
        val ok = control("button1") ?: return null
        val cancel = control("button2") ?: return null
        if (!ok.button || !cancel.button || ok.words !in setOf("ok", "aceptar") ||
            cancel.words !in setOf("cancel", "cancelar") ||
            nodes.any { it.words in setOf("save", "guardar", "delete", "eliminar") }) return null

        val numeric = nodes.any { it.editable }
        val hour = control(if (numeric) "input_hour" else "hours") ?: return null
        val minute = control(if (numeric) "input_minute" else "minutes") ?: return null
        if (hour.editable != numeric || minute.editable != numeric ||
            nodes.any { it.editable && it != hour && it != minute }) return null
        fun value(node: UiNode): Int? {
            // Android's keyboard mode initially exposes the current time as hints, not typed text.
            // An actual write must subsequently pass exact inputValue readback in CalendarCommands.
            val text = when {
                // Even the analog clock can expose its selected hour only as an accessibility label.
                !node.editable -> node.label
                node.inputValue.isEmpty() && node.text.isEmpty() -> node.contentDescription
                node.inputValue == node.text -> node.inputValue
                else -> return null
            }
            if (!digits.matches(text)) return null
            return text.toInt()
        }
        val h = value(hour) ?: return null
        val m = value(minute) ?: return null
        if (h !in 0..23 || m !in 0..59) return null

        val modeLabels = if (numeric) setOf("switch to clock mode", "switch to clock mode for the time input.", "cambiar al modo reloj")
            else setOf("switch to text input mode", "switch to text input mode for the time input.",
                "switch to keyboard mode", "cambiar al modo de entrada de texto")
        val mode = control("toggle_mode")?.takeIf { it.button && it.words in modeLabels }
        val periodIds = setOf("am_label", "pm_label", "am_pm_spinner")
        if (periodIds.any { id -> nodes.count { it.resource == id } > 1 }) return null
        val am = control("am_label")
        val pm = control("pm_label")
        val spinner = control("am_pm_spinner")
        val clock = when {
            am != null && pm != null && spinner == null && am.words == "am" && pm.words == "pm" &&
                (am.checked || am.selected) != (pm.checked || pm.selected) ->
                    if (pm.checked || pm.selected) "pm" else "am"
            am == null && pm == null && spinner != null && spinner.words in periodLabels -> spinner.words
            nodes.none { it.resource in periodIds || it.words in periodLabels } &&
                mode != null && hour.label.length == 2 && (known24Hour || h > 12 || hour.label.startsWith('0')) -> null
            else -> return null
        }
        if (clock != null && h !in 1..12) return null
        val hour24 = if (clock == null) h else h % 12 + if (clock == "pm") 12 else 0
        val titles = nodes.filter { it.resource in setOf("alertTitle", "time_picker_title", "dialog_title") }
        val field = when (titles.singleOrNull()?.words) {
            "start time", "hora de inicio" -> Field.START
            "end time", "hora de fin" -> Field.END
            "select time", "set time", "seleccionar hora", "establecer hora" -> null
            null -> if (titles.isEmpty()) null else return null
            else -> return null
        }
        return Picker(hour, minute, LocalTime.of(hour24, m), field, clock != null,
            am?.takeIf { it.button }, pm?.takeIf { it.button }, mode)
    }
}
