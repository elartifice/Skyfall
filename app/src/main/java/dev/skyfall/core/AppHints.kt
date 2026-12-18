package dev.skyfall.core

/** One line of app knowledge kept on the screen header. The fast path does not read these. */
object AppHints {
    fun line(packageName: String, appLabel: String): String {
        val pkg = packageName.lowercase()
        val label = appLabel.lowercase()
        return when {
            "deskclock" in pkg || label == "clock" ->
                "Hint: Clock tabs are Alarm, Clock (world clock), Timer, Stopwatch."
            "whatsapp" in pkg || label == "whatsapp" ->
                "Hint: chats are list rows; the message field is editable; Send is the button beside it."
            "twitter" in pkg || label == "x" ->
                "Hint: New post opens the composer. Type into the field. Post sends it."
            else -> ""
        }
    }
}
