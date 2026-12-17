package dev.skyfall.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

object ToolCallParser {
    private val fence = Regex("""```(?:json)?\s*([\s\S]*?)```""", RegexOption.IGNORE_CASE)
    private val reserved = setOf("name", "tool", "arguments", "parameters", "args", "function", "tool_calls")

    fun parse(raw: String): ParseOutcome {
        val slices = slices(raw)
        if (slices.isEmpty()) {
            return ParseOutcome(emptyList(), syntaxOk = false, error = "no json")
        }
        val calls = ArrayList<ParsedToolCall>()
        var syntaxError = false
        for (slice in slices) {
            if (hasLooseNumber(slice)) {
                syntaxError = true
                continue
            }
            val element = runCatching { JsonParser.parseString(slice) }.getOrNull()
            if (element == null) {
                syntaxError = true
                continue
            }
            calls += harvest(element)
        }
        val unique = calls.distinctBy { it.name to it.arguments }
        val syntaxOk = !syntaxError
        val error = when {
            syntaxError -> "invalid json"
            unique.isEmpty() -> "schema"
            else -> null
        }
        return ParseOutcome(unique, syntaxOk, error)
    }

    fun validate(name: String, arguments: Map<String, Any?>): ParsedToolCall? {
        val normalized = LinkedHashMap<String, String>()
        fun takeInt(key: String): Boolean {
            val value = asIntString(arguments[key]) ?: return false
            normalized[key] = value
            return true
        }
        fun takeText(key: String, allowBlank: Boolean): Boolean {
            val value = asText(arguments[key]) ?: return false
            if (!allowBlank && value.isBlank()) return false
            normalized[key] = value
            return true
        }
        val ok = when (name) {
            "tap" -> arguments.keys == setOf("nodeId") && takeInt("nodeId")
            "scroll" -> arguments.keys == setOf("direction") && takeDirection(arguments["direction"], normalized)
            "type" -> arguments.keys == setOf("nodeId", "text") && takeInt("nodeId") && takeText("text", allowBlank = true)
            "back" -> arguments.isEmpty()
            "openApp" -> arguments.keys == setOf("name") && takeText("name", allowBlank = false)
            "answer" -> arguments.keys == setOf("text") && takeText("text", allowBlank = false)
            else -> false
        }
        return if (ok) ParsedToolCall(name, normalized) else null
    }

    fun toAction(call: ParsedToolCall): AgentAction = when (call.name) {
        "tap" -> AgentAction.Tap(call.arguments.getValue("nodeId").toInt())
        "scroll" -> AgentAction.Scroll(call.arguments.getValue("direction"))
        "type" -> AgentAction.Type(
            call.arguments.getValue("nodeId").toInt(),
            call.arguments.getValue("text"),
        )
        "back" -> AgentAction.Back
        "openApp" -> AgentAction.OpenApp(call.arguments.getValue("name"))
        "answer" -> AgentAction.Answer(call.arguments.getValue("text"))
        else -> error("unknown tool ${call.name}")
    }

    private fun takeDirection(value: Any?, into: MutableMap<String, String>): Boolean {
        val direction = asText(value)?.lowercase() ?: return false
        if (direction != "up" && direction != "down") return false
        into["direction"] = direction
        return true
    }

    private val stringLiteral = Regex(""""(?:\\.|[^"\\])*"""")
    private val looseNumber = Regex("""(?:\d+\.(?!\d)|(?<!\d)\.\d+)""")

    /** Gson accepts `3.`; strict JSON, and the GPU corruption check, do not. */
    private fun hasLooseNumber(raw: String): Boolean =
        looseNumber.containsMatchIn(stringLiteral.replace(raw, ""))

    private fun slices(raw: String): List<String> {
        val found = ArrayList<String>()
        fence.findAll(raw).forEach { match ->
            balanced(match.groupValues[1], found)
        }
        balanced(raw, found)
        return found.map { it.trim() }.filter { it.startsWith("{") || it.startsWith("[") }.distinct()
    }

    private fun balanced(raw: String, into: MutableList<String>) {
        var index = 0
        while (index < raw.length) {
            val c = raw[index]
            if (c == '{' || c == '[') {
                val end = balancedEnd(raw, index)
                if (end < 0) {
                    into += raw.substring(index)
                    return
                }
                into += raw.substring(index, end + 1)
                index = end + 1
            } else {
                index++
            }
        }
    }

    private fun balancedEnd(raw: String, start: Int): Int {
        val open = raw[start]
        val close = if (open == '{') '}' else ']'
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (inString) {
                when {
                    escape -> escape = false
                    c == '\\' -> escape = true
                    c == '"' -> inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun harvest(element: JsonElement): List<ParsedToolCall> {
        if (element.isJsonArray) return element.asJsonArray.flatMap { harvest(it) }
        if (!element.isJsonObject) return emptyList()
        val obj = element.asJsonObject
        val calls = ArrayList<ParsedToolCall>()
        readCall(obj)?.let { calls += it }
        if (obj.has("tool_calls") && !obj.get("tool_calls").isJsonNull) {
            calls += harvest(obj.get("tool_calls"))
        }
        val function = obj.get("function")
        if (function != null && function.isJsonObject) {
            readCall(function.asJsonObject)?.let { calls += it }
        }
        return calls
    }

    private fun readCall(obj: JsonObject): ParsedToolCall? {
        val name = primitiveString(obj.get("name")) ?: primitiveString(obj.get("tool")) ?: return null
        val argsElement = obj.get("arguments") ?: obj.get("parameters") ?: obj.get("args")
        val arguments: Map<String, Any?> = when {
            argsElement == null || argsElement.isJsonNull -> flatArgs(obj)
            argsElement.isJsonObject -> argsElement.asJsonObject.entrySet()
                .associate { it.key to jsonValue(it.value) }
            argsElement.isJsonPrimitive && argsElement.asJsonPrimitive.isString -> {
                val parsed = runCatching { JsonParser.parseString(argsElement.asString) }.getOrNull()
                if (parsed == null || !parsed.isJsonObject) return null
                parsed.asJsonObject.entrySet().associate { it.key to jsonValue(it.value) }
            }
            else -> return null
        }
        return validate(name, arguments)
    }

    private fun flatArgs(obj: JsonObject): Map<String, Any?> =
        obj.entrySet().filter { it.key !in reserved }.associate { it.key to jsonValue(it.value) }

    private fun primitiveString(element: JsonElement?): String? {
        if (element == null || !element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
        return element.asString
    }

    private fun jsonValue(element: JsonElement): Any? {
        if (!element.isJsonPrimitive) return null
        val primitive = element.asJsonPrimitive
        return when {
            primitive.isBoolean -> primitive.asBoolean
            primitive.isNumber -> primitive.asNumber
            primitive.isString -> primitive.asString
            else -> null
        }
    }

    private fun asText(value: Any?): String? = when (value) {
        is String -> value
        is Number -> {
            val number = value.toDouble()
            if (!number.isFinite()) null
            else if (number % 1.0 == 0.0) number.toLong().toString()
            else number.toString()
        }
        is Boolean -> value.toString()
        else -> null
    }

    private fun asIntString(value: Any?): String? {
        val text = asText(value) ?: return null
        if (!text.matches(Regex("-?\\d+"))) return null
        val number = text.toIntOrNull() ?: return null
        return number.toString()
    }
}
