package dev.skyfall.core

/** A step, phrased for a person. The UI fills in the translated sentence. */
sealed class StepCopy {
    data class Opened(val name: String) : StepCopy()
    data class Tapped(val label: String) : StepCopy()
    data class Scrolled(val up: Boolean) : StepCopy()
    data class Typed(val text: String) : StepCopy()
    data object Back : StepCopy()
    data class OpenedSettings(val name: String) : StepCopy()
    data class Answer(val text: String) : StepCopy()
    data object Cancelled : StepCopy()
    data object Stopped : StepCopy()
    data object Failed : StepCopy()
}

object StepPhrase {
    fun of(step: StepLog): StepCopy {
        val detail = step.detail.trim()
        if (detail.equals("cancelled", ignoreCase = true)) return StepCopy.Cancelled
        if (detail.equals("stopped", ignoreCase = true)) return StepCopy.Stopped
        if (!step.executed && step.tool != "answer") return StepCopy.Failed
        return when (step.tool) {
            "openApp" -> {
                val name = detail.ifBlank { step.args["name"].orEmpty() }
                if (name.isBlank() || name.startsWith("no app", ignoreCase = true)) StepCopy.Failed
                else StepCopy.Opened(pretty(name))
            }
            "tap" -> {
                val label = pretty(detail.ifBlank { step.args["nodeId"].orEmpty() })
                if (label.isBlank()) StepCopy.Failed else StepCopy.Tapped(label)
            }
            "scroll" -> {
                val direction = step.args["direction"].orEmpty().ifBlank { detail }
                StepCopy.Scrolled(direction.equals("up", ignoreCase = true))
            }
            "type" -> StepCopy.Typed(step.args["text"].orEmpty())
            "back" -> StepCopy.Back
            "openSettings" -> StepCopy.OpenedSettings(settingsName(step.args["action"].orEmpty()))
            "answer" -> {
                val text = step.args["text"].orEmpty().ifBlank { detail }
                if (text.isBlank()) StepCopy.Failed else StepCopy.Answer(text)
            }
            else -> if (detail.isBlank()) StepCopy.Failed else StepCopy.Answer(detail)
        }
    }

    fun onDevice(path: String): Boolean = path != Paths.VLM

    /** Rounded to a tenth of a second, so 200 ms reads as 0.2s. */
    fun duration(totalMs: Long): String {
        val ms = totalMs.coerceAtLeast(0)
        if (ms == 0L) return "0s"
        val tenths = ((ms + 50) / 100).toInt().coerceAtLeast(1)
        val whole = tenths / 10
        val frac = tenths % 10
        return if (whole >= 10) "${whole}s" else "$whole.${frac}s"
    }

    fun pretty(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return trimmed
        val letters = trimmed.filter { it.isLetter() }
        if (letters.isEmpty() || letters.any { it.isLowerCase() }) return trimmed
        return trimmed.lowercase().split(" ").joinToString(" ") { word ->
            word.replaceFirstChar { char -> if (char.isLowerCase()) char.titlecase() else char.toString() }
        }
    }

    fun settingsName(action: String): String = when (action) {
        SettingsIntents.BLUETOOTH -> "Bluetooth"
        SettingsIntents.WIFI -> "Wi-Fi"
        SettingsIntents.NETWORK -> "Network"
        SettingsIntents.DISPLAY -> "Display"
        SettingsIntents.SOUND -> "Sound"
        SettingsIntents.BATTERY -> "Battery"
        SettingsIntents.LOCATION -> "Location"
        else -> ""
    }
}

/** Which short label the status pill shows for a runtime title. */
object PillChrome {
    fun chipKey(title: String): String = when (title) {
        "Idle" -> "ready"
        "Listening" -> "listening"
        "Working" -> "working"
        "Confirm" -> "confirm"
        "Stopping" -> "stopping"
        "Speech" -> "speech"
        "Model benchmark" -> "checking"
        else -> "raw"
    }

    /** Idle with nothing heard: the pill shrinks to its dot. It grows back the moment there is something to show. */
    fun compact(title: String, transcript: String): Boolean = chipKey(title) == "ready" && transcript.isEmpty()

    fun showSubtitle(title: String, subtitle: String, listenHint: String): Boolean {
        if (subtitle.isBlank()) return false
        if (title == "Idle" && (subtitle == "CPU" || subtitle == "GPU")) return false
        if (title == "Listening" && subtitle == listenHint) return false
        return true
    }
}
