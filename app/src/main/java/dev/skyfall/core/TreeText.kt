package dev.skyfall.core

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * A screen as a text file a person can read, diff and redact:
 *
 *     package com.whatsapp
 *     app WhatsApp
 *     size 1344x2992
 *     keyboard up
 *
 *     FrameLayout
 *       EditText #entry click edit focused desc="Message" [168,2700,1010,2830]
 *       ImageButton #send click desc="Send"
 *
 * One node per line, two spaces per level. After the class name, in any order:
 * `#viewId`, the flags `click edit scroll selected focused on off hidden`,
 * `"text"`, `desc="..."`, and `[left,top,right,bottom]`. Strings are JSON
 * strings. A line starting with `#` is a comment.
 *
 * The app writes this for each failed step of an exported run, and the replay tests
 * and the model benchmark read it, so a failure on a phone becomes a fixture
 * by copying a file. Recorded screens hold real names and messages: edit them
 * before committing one.
 */
object TreeText {
    fun encode(screen: Screen): String = buildString {
        if (screen.packageName.isNotBlank()) append("package ").append(screen.packageName).append('\n')
        if (screen.appLabel.isNotBlank()) append("app ").append(screen.appLabel).append('\n')
        if (screen.width > 0 && screen.height > 0) append("size ").append(screen.width).append('x').append(screen.height).append('\n')
        append("keyboard ").append(if (screen.keyboardUp) "up" else "hidden").append("\n\n")
        screen.raw?.let { write(it, 0, this) }
    }

    private fun write(node: RawNode, depth: Int, out: StringBuilder) {
        repeat(depth) { out.append("  ") }
        out.append(node.className.ifBlank { "View" })
        if (node.viewId.isNotBlank()) out.append(" #").append(node.viewId)
        if (node.clickable) out.append(" click")
        if (node.editable) out.append(" edit")
        if (node.scrollable) out.append(" scroll")
        if (node.selected) out.append(" selected")
        if (node.focused) out.append(" focused")
        when (node.checked) {
            true -> out.append(" on")
            false -> out.append(" off")
            null -> Unit
        }
        if (!node.visible) out.append(" hidden")
        if (node.text.isNotEmpty()) out.append(' ').append(JsonPrimitive(node.text).toString())
        if (node.contentDescription.isNotEmpty()) out.append(" desc=").append(JsonPrimitive(node.contentDescription).toString())
        node.bounds?.let { out.append(" [${it.left},${it.top},${it.right},${it.bottom}]") }
        out.append('\n')
        node.children.forEach { write(it, depth + 1, out) }
    }

    fun decode(text: String): Screen {
        var packageName = ""
        var app = ""
        var width = 0
        var height = 0
        var keyboardUp = false
        val roots = ArrayList<Draft>()
        val stack = ArrayList<Draft>()
        var key = 0
        for (line in text.lines()) {
            val body = line.trim()
            if (body.isEmpty() || body.startsWith("#")) continue
            if (!line.startsWith(" ")) {
                val value = body.substringAfter(' ', "").trim()
                when (body.substringBefore(' ')) {
                    "package" -> { packageName = value; continue }
                    "app" -> { app = value; continue }
                    "keyboard" -> { keyboardUp = value == "up"; continue }
                    "size" -> {
                        width = value.substringBefore('x').toIntOrNull() ?: 0
                        height = value.substringAfter('x').toIntOrNull() ?: 0
                        continue
                    }
                }
            }
            val depth = line.takeWhile { it == ' ' }.length / 2
            val draft = draft(body, key++, packageName)
            while (stack.size > depth) stack.removeAt(stack.size - 1)
            if (stack.isEmpty()) roots += draft else stack.last().children += draft
            stack += draft
        }
        val root = when (roots.size) {
            0 -> null
            1 -> roots[0].build()
            else -> RawNode(
                sourceKey = key,
                className = "Root",
                text = "",
                contentDescription = "",
                clickable = false,
                editable = false,
                scrollable = false,
                packageName = packageName,
                children = roots.map { it.build() },
            )
        }
        return Screen(
            nodes = UiTreeCompactor.compact(root),
            packageName = packageName,
            appLabel = app,
            keyboardUp = keyboardUp,
            width = width,
            height = height,
            raw = root,
        )
    }

    private class Draft(var node: RawNode) {
        val children = ArrayList<Draft>()
        fun build(): RawNode = node.copy(children = children.map { it.build() })
    }

    private fun draft(body: String, key: Int, packageName: String): Draft {
        val tokens = tokens(body)
        var node = RawNode(
            sourceKey = key,
            className = tokens.firstOrNull().orEmpty(),
            text = "",
            contentDescription = "",
            clickable = false,
            editable = false,
            scrollable = false,
            packageName = packageName,
        )
        for (token in tokens.drop(1)) {
            node = when {
                token.startsWith("\"") -> node.copy(text = unquote(token))
                token.startsWith("desc=") -> node.copy(contentDescription = unquote(token.removePrefix("desc=")))
                token.startsWith("#") -> node.copy(viewId = token.removePrefix("#"))
                token.startsWith("[") -> node.copy(bounds = bounds(token))
                token == "click" -> node.copy(clickable = true)
                token == "edit" -> node.copy(editable = true)
                token == "scroll" -> node.copy(scrollable = true)
                token == "selected" -> node.copy(selected = true)
                token == "focused" -> node.copy(focused = true)
                token == "on" -> node.copy(checked = true)
                token == "off" -> node.copy(checked = false)
                token == "hidden" -> node.copy(visible = false)
                else -> error("unknown token '$token' in: $body")
            }
        }
        return Draft(node)
    }

    /** Splits on spaces, keeping a quoted string, with its escapes, as one token. */
    private fun tokens(body: String): List<String> {
        val out = ArrayList<String>()
        var index = 0
        while (index < body.length) {
            if (body[index] == ' ') {
                index++
                continue
            }
            val start = index
            var inString = false
            var escape = false
            while (index < body.length) {
                val c = body[index]
                if (inString) {
                    when {
                        escape -> escape = false
                        c == '\\' -> escape = true
                        c == '"' -> inString = false
                    }
                } else if (c == '"') {
                    inString = true
                } else if (c == ' ') {
                    break
                }
                index++
            }
            out += body.substring(start, index)
        }
        return out
    }

    private fun unquote(token: String): String = JsonParser.parseString(token).asString

    private fun bounds(token: String): Bounds {
        val parts = token.trim('[', ']').split(',').map { it.trim().toInt() }
        require(parts.size == 4) { "bounds need four numbers: $token" }
        return Bounds(parts[0], parts[1], parts[2], parts[3])
    }
}
