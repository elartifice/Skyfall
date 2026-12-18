package dev.skyfall.core

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

object ToolCallParser {
    private val fence = Regex("""```(?:json)?\s*([\s\S]*?)```""", RegexOption.IGNORE_CASE)
    private val reserved = setOf("name", "tool", "arguments", "parameters", "args", "function", "tool_calls")

    fun parse(raw: String): ParseOutcome {
        val calls = ArrayList<ParsedToolCall>()
        calls += lineCalls(raw)
        calls += gemmaCalls(raw)
        val slices = slices(raw)
        if (slices.isEmpty() && calls.isEmpty()) {
            return ParseOutcome(emptyList(), syntaxOk = false, error = "no json")
        }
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
        val syntaxOk = unique.isNotEmpty() || !syntaxError
        val error = when {
            unique.isNotEmpty() -> null
            syntaxError -> "invalid json"
            else -> "schema"
        }
        return ParseOutcome(unique, syntaxOk, error)
    }

    fun validate(name: String, arguments: Map<String, Any?>): ParsedToolCall? {
        val tool = canonicalTool(name)
        val args = LinkedHashMap<String, Any?>().apply {
            arguments.forEach { (key, value) -> put(canonicalArg(key), value) }
        }
        val normalized = LinkedHashMap<String, String>()
        fun takeInt(key: String): Boolean {
            val value = asIntString(args[key]) ?: return false
            normalized[key] = value
            return true
        }
        fun takeText(key: String, allowBlank: Boolean): Boolean {
            val value = asText(args[key]) ?: return false
            if (!allowBlank && value.isBlank()) return false
            normalized[key] = value
            return true
        }
        val ok = when (tool) {
            "tap" -> args.keys == setOf("nodeId") && takeInt("nodeId")
            "scroll" -> args.keys == setOf("direction") && takeDirection(args["direction"], normalized)
            "type" -> args.keys == setOf("nodeId", "text") && takeInt("nodeId") && takeText("text", allowBlank = true)
            "back" -> args.isEmpty()
            "openApp" -> args.keys == setOf("name") && takeText("name", allowBlank = false)
            "answer" -> args.keys == setOf("text") && takeText("text", allowBlank = false)
            "done" -> args.isEmpty()
            else -> false
        }
        return if (ok) ParsedToolCall(tool, normalized) else null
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
        "done" -> AgentAction.Done
        else -> error("unknown tool ${call.name}")
    }

    private val actionLine = Regex(
        """^(tap|type|scroll|back|open_app|done|answer)\b\s*(.*)$""",
        RegexOption.IGNORE_CASE,
    )

    /** `tap 2` / `type 5 how are you` / `open_app Clock`, one action per line. */
    private fun lineCalls(raw: String): List<ParsedToolCall> = raw.lineSequence().mapNotNull { source ->
        val match = actionLine.matchEntire(source.trim()) ?: return@mapNotNull null
        val name = match.groupValues[1].lowercase()
        val rest = match.groupValues[2].trim()
        val args: Map<String, Any?> = when (name) {
            "tap" -> {
                val id = rest.toIntOrNull() ?: return@mapNotNull null
                mapOf("nodeId" to id)
            }
            "type" -> {
                val split = rest.split(Regex("\\s+"), limit = 2)
                val id = split.firstOrNull()?.toIntOrNull()
                if (id != null && split.size == 2) mapOf("nodeId" to id, "text" to split[1])
                else mapOf("nodeId" to 0, "text" to rest)
            }
            "scroll" -> mapOf("direction" to rest)
            "back", "done" -> emptyMap()
            "open_app" -> {
                if (rest.isBlank()) return@mapNotNull null
                mapOf("name" to rest)
            }
            "answer" -> {
                if (rest.isBlank()) return@mapNotNull null
                mapOf("text" to rest)
            }
            else -> return@mapNotNull null
        }
        validate(name, args)
    }.toList()

    private val gemmaCall = Regex("""call:([A-Za-z_][A-Za-z0-9_]*)\{([^{}]*)\}""")

    /**
     * Gemma 4 writes `<|tool_call>call:tap{nodeId:<|"|>3<|"|>}<tool_call|>` when the
     * SDK does not lift the call into [com.google.ai.edge.litertlm.Message.toolCalls].
     */
    private fun gemmaCalls(raw: String): List<ParsedToolCall> {
        val cleaned = raw
            .replace("<|\"|>", "\"")
            .replace("<|tool_call>", " ")
            .replace("<tool_call|>", " ")
        return gemmaCall.findAll(cleaned).mapNotNull { match ->
            validate(match.groupValues[1], gemmaArgs(match.groupValues[2]))
        }.toList()
    }

    private fun gemmaArgs(body: String): Map<String, Any?> {
        val args = LinkedHashMap<String, Any?>()
        var index = 0
        val source = body.trim()
        while (index < source.length) {
            val colon = source.indexOf(':', index)
            if (colon < 0) break
            val key = source.substring(index, colon).trim().trim(',')
            if (key.isEmpty()) break
            index = colon + 1
            while (index < source.length && source[index].isWhitespace()) index++
            if (index >= source.length) break
            val value: String
            if (source[index] == '"') {
                val end = quotedEnd(source, index)
                value = if (end < 0) source.substring(index + 1) else source.substring(index + 1, end)
                index = if (end < 0) source.length else end + 1
            } else {
                val comma = source.indexOf(',', index)
                val end = if (comma < 0) source.length else comma
                value = source.substring(index, end).trim()
                index = if (comma < 0) source.length else comma + 1
            }
            args[key] = value
            while (index < source.length && (source[index] == ',' || source[index].isWhitespace())) index++
        }
        return args
    }

    private fun quotedEnd(source: String, open: Int): Int {
        var escape = false
        for (i in open + 1 until source.length) {
            val c = source[i]
            when {
                escape -> escape = false
                c == '\\' -> escape = true
                c == '"' -> return i
            }
        }
        return -1
    }

    private fun canonicalTool(name: String): String = when (val trimmed = name.trim()) {
        "open_app", "open-app" -> "openApp"
        else -> trimmed
    }

    private fun canonicalArg(key: String): String = when (key) {
        "node_id", "nodeid" -> "nodeId"
        else -> key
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
