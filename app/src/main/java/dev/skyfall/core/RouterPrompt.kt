package dev.skyfall.core

object RouterPrompt {
    val system: String = """
        Return one JSON object following these examples. No prose or markdown.
        {"name":"tap","arguments":{"nodeId":1}}
        {"name":"scroll","arguments":{"direction":"down"}}
        {"name":"type","arguments":{"nodeId":2,"text":"hello"}}
        {"name":"back","arguments":{}}
        {"name":"openApp","arguments":{"name":"Clock"}}
        {"name":"answer","arguments":{"text":"Settings, with Network and Apps"}}
        Use camelCase names and keys.
    """.trimIndent()
}
