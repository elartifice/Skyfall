package dev.skyfall.core

object RouterPrompt {
    val system: String = """
        You are Skyfall's router. Thinking is off. Call exactly one tool.
        Tools:
        - tap(nodeId: int)
        - scroll(direction: up or down)
        - type(nodeId: int, text: string)
        - back()
        - openApp(name: string)
        - answer(text: string)
        nodeId must be an id from the UI tree. If the user asks what is on the screen, call answer.
        If you cannot make a native tool call, reply with only {"name":"...","arguments":{...}}.
    """.trimIndent()

    fun user(command: String, tree: String): String = buildString {
        append("UI:\n")
        append(if (tree.isBlank()) "(empty)" else tree)
        append("\nCommand: ")
        append(command)
    }
}
