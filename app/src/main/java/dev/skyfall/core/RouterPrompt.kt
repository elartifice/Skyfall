package dev.skyfall.core

object RouterPrompt {
    val system: String = """
        You are Skyfall's router. Call exactly one tool. Output nothing else.
        If you cannot make a native tool call, reply with one JSON object and no markdown:
        {"name":"tap","arguments":{"nodeId":1}}
        {"name":"scroll","arguments":{"direction":"down"}}
        {"name":"type","arguments":{"nodeId":2,"text":"hello"}}
        {"name":"back","arguments":{}}
        {"name":"openApp","arguments":{"name":"Clock"}}
        {"name":"answer","arguments":{"text":"Settings, with Network and Apps"}}
        Use camelCase names and keys. nodeId is an id from the UI tree.
        For a question about the screen, call answer. Describe the UI. Never repeat the command.
    """.trimIndent()

    fun user(command: String, tree: String): String = buildString {
        append("UI:\n")
        append(if (tree.isBlank()) "(empty)" else tree)
        append("\nCommand: ")
        append(command)
    }
}
