package dev.skyfall.bench

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.Strictness
import dev.skyfall.core.ActionSelector
import dev.skyfall.core.AgentAction
import dev.skyfall.core.Decision
import dev.skyfall.core.Observation
import dev.skyfall.core.SelectionPrompt
import dev.skyfall.core.SelectorBenchmark
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.Base64
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Test

private val json = GsonBuilder().setStrictness(Strictness.STRICT).serializeNulls().create()

/** Opt-in JVM client for a developer's loopback llama-server. No phone control or user data. */
class GgufProbe {
    @Test fun compare() = runBlocking {
        val selector = LlamaSelector(requireNotNull(System.getProperty("ggufProbe")))
        val result = SelectorBenchmark.run(selector, "llama.cpp-loopback")
        val output = File("build/reports/gguf/${selector.id}.json")
        output.parentFile?.mkdirs()
        output.writeText(json.toJson(result))
        check(result.trials.size == 10)
    }
}

internal class LlamaSelector(override val id: String) : ActionSelector {
    override val ready = true

    override suspend fun select(input: Observation): Decision {
        val vision = id != "andy"
        val prompt = SelectionPrompt(input)
        val system = if (id == "owl") """
            Choose one action on this Android screen. Coordinates range from 0 to 1000.
            Use <tool_call>{"name":"mobile_use","arguments":{"action":"click","coordinate":[500,411]}}</tool_call>.
            Other actions: type with text, swipe with coordinate and coordinate2, system_button with button Back.
        """.trimIndent() else if (vision) """
            Choose one Android action. Output <summary>short description</summary> followed by
            <tool_call>{"action_type":"click","coordinate":[500,411]}</tool_call>.
            Use 0..1000 coordinates. Other actions: input_text with text, scroll with direction,
            navigate_back or status. Do not invent text.
        """.trimIndent() else SelectionPrompt.system
        val user = if (vision) listOf(
            mapOf("type" to "text", "text" to "Task: ${input.goal}\nPrevious steps: none"),
            mapOf("type" to "image_url", "image_url" to mapOf("url" to Rows.image(input))),
        ) else prompt.user
        val request = mutableMapOf<String, Any>(
            "model" to id, "temperature" to 0, "max_tokens" to if (vision) 256 else 24,
            "chat_template_kwargs" to mapOf("enable_thinking" to (id == "sico")),
            "messages" to listOf(
                mapOf("role" to "system", "content" to system),
                mapOf("role" to "user", "content" to user),
            ),
        )
        if (!vision) request["grammar"] = "root ::= " + prompt.replies.joinToString(" | ") { json.toJson(it) }
        val response = post(json.toJson(request))
        check(response["model"]?.asString == id) { "llama-server alias must match the requested model" }
        val message = response.getAsJsonArray("choices").single().asJsonObject.getAsJsonObject("message")
        val text = message["content"]?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
        val decision = if (vision) Rows.parse(text, input, owl = id == "owl") else prompt.parse(text)
        val timings = response.getAsJsonObject("timings")
        return decision.copy(prefillMs = timings?.get("prompt_ms")?.asLong, decodeMs = timings?.get("predicted_ms")?.asLong)
    }

    private fun post(body: String): JsonObject {
        val url = URL("http://127.0.0.1:18080/v1/chat/completions")
        val connection = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 120_000
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
            check(connection.responseCode == 200) { "llama-server HTTP ${connection.responseCode}" }
            connection.inputStream.bufferedReader().use { json.fromJson(it, JsonObject::class.java) }
        } finally {
            connection.disconnect()
        }
    }
}

/** Synthetic screens pair the same numbered fixture with unambiguous hit boxes, in pixels. */
internal object Rows {
    private const val WIDTH = 576
    private const val HEIGHT = 1280
    private fun top(i: Int) = 120 + 160 * i

    fun image(input: Observation): String {
        val bitmap = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
        with(bitmap.createGraphics()) {
            color = Color.WHITE
            fillRect(0, 0, WIDTH, HEIGHT)
            font = Font("SansSerif", Font.PLAIN, 25)
            color = Color.BLACK
            drawString(input.nodes.first().packageName, 36, 68)
            input.nodes.forEachIndexed { index, node ->
                color = if (node.editable) Color.WHITE else Color(0xe4efff)
                fillRect(36, top(index), 504, 120)
                color = Color.BLACK
                drawRect(36, top(index), 504, 120)
                drawString(node.label, 60, top(index) + 70)
            }
            dispose()
        }
        val bytes = ByteArrayOutputStream()
        ImageIO.write(bitmap, "png", bytes)
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes.toByteArray())
    }

    private fun point(call: JsonObject, key: String): Pair<Double, Double> {
        val coords = call.getAsJsonArray(key)
        require(coords.size() == 2 && coords.all { it.asJsonPrimitive.isNumber && it.asDouble in 0.0..1000.0 })
        return coords[0].asDouble to coords[1].asDouble
    }

    fun parse(text: String, input: Observation, owl: Boolean = false): Decision {
        val action = runCatching {
            val suffix = text.substringAfterLast("</think>").trim()
            val block = Regex("""<tool_call>(.*?)</tool_call>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(suffix).singleOrNull() ?: return@runCatching null
            require(block.range.last == suffix.lastIndex)
            val raw = json.fromJson(block.groupValues[1], JsonObject::class.java)
            val call = if (owl) {
                require(raw["name"].asString == "mobile_use")
                raw.getAsJsonObject("arguments")
            } else raw
            when (call[if (owl) "action" else "action_type"].asString) {
                "click" -> {
                    val (nx, ny) = point(call, "coordinate")
                    val x = nx * WIDTH / 1000
                    val y = ny * HEIGHT / 1000
                    val index = input.nodes.indices.single { x in 36.0..540.0 && y >= top(it) && y < top(it) + 120 }
                    AgentAction.Tap(input.nodes[index].id)
                }
                "swipe" -> {
                    val (x1, y1) = point(call, "coordinate")
                    val (x2, y2) = point(call, "coordinate2")
                    require(owl && kotlin.math.abs(y2 - y1) > kotlin.math.abs(x2 - x1))
                    AgentAction.Scroll(if (y1 > y2) "down" else "up")
                }
                "scroll" -> AgentAction.Scroll(call["direction"].asString)
                "system_button" -> AgentAction.Back.takeIf { owl && call["button"].asString == "Back" }
                "navigate_back" -> AgentAction.Back
                "input_text", "type" -> input.candidates.filterIsInstance<AgentAction.Type>()
                    .singleOrNull { it.text == call["text"].asString }
                else -> null
            }
        }.getOrNull()?.takeIf { it in input.candidates }
        return Decision(action, detail = if (action == null) "unmapped or unsupported" else "ok")
    }
}
