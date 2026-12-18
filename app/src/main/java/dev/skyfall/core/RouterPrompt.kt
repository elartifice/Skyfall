package dev.skyfall.core

object RouterPrompt {
    /**
     * One action line. LiteRT-LM constrains the decode to [actionRegex] when that
     * format is available, and the tool-call parser still accepts Gemma's JSON.
     * No reasoning line: on CPU the extra tokens are the slow part.
     */
    val actionRegex: String =
        "(tap [0-9]+|type [0-9]+ [^\\n]+|scroll up|scroll down|back|open_app [^\\n]+|done|answer [^\\n]+)"

    val system: String = """
        You control an Android phone for someone speaking commands.
        Commands are usually: open an app, switch a tab, open a chat or contact, type, send, or go back.
        The screen is a numbered list. Reply with one action and nothing else:
        tap <id> | type <id> <text> | scroll up | scroll down | back | open_app <name> | done | answer <text>
        Use only ids on the screen. open_app only when that app is not showing. To send, tap Send. If it is already done, reply: done
        For a question about the screen, reply: answer <text>

        App: Clock — Alarm. Keyboard: hidden.
        [1] tab "Alarm" {selected}
        [2] tab "Clock"
        [3] tab "Timer"
        [4] tab "Stopwatch"
        Hint: Clock tabs are Alarm, Clock (world clock), Timer, Stopwatch.
        Last: none
        Command: open world clock
        tap 2

        App: WhatsApp — Chats. Keyboard: hidden.
        [7] item "Marc"
        [8] item "Anna"
        Hint: chats are list rows; the message field is editable; Send is the button beside it.
        Last: none
        Command: open Mark's chat
        tap 7

        App: WhatsApp — Marc. Keyboard: up.
        [5] field "Message" {focused}
        [6] button "Send"
        Last: tap 7
        Command: type how are you
        type 5 how are you

        App: WhatsApp — Marc. Keyboard: up.
        [5] field "how are you" {focused}
        [6] button "Send"
        Last: type 5 how are you
        Command: send
        tap 6

        App: Clock — Alarm. Keyboard: hidden.
        [1] tab "Alarm" {selected}
        Last: none
        Command: what is on this screen?
        answer Alarm tab
    """.trimIndent()

    fun user(command: String, observation: String, last: String): String = buildString {
        append(if (observation.isBlank()) "App: unknown. Keyboard: hidden.\n(no rows)" else observation.trimEnd())
        append("\nLast: ")
        append(last.ifBlank { "none" })
        append("\nCommand: ")
        append(command)
    }

    fun observation(nodes: List<UiNode>, header: ScreenHeader): String = buildString {
        val name = header.app.ifBlank { "unknown" }
        val screen = if (header.screen.isBlank()) "" else " — ${header.screen}"
        val keys = if (header.keyboard) "up" else "hidden"
        append("App: ").append(name).append(screen).append(". Keyboard: ").append(keys).append(".\n")
        val rows = UiTreeCompactor.observe(nodes)
        if (rows.isBlank()) append("(no rows)") else append(rows)
        if (header.hint.isNotBlank()) {
            append("\n")
            append(header.hint)
        }
    }
}
