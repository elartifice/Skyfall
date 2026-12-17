package dev.skyfall.model

import android.util.Base64
import com.google.gson.JsonParser
import dev.skyfall.core.VisionAnswer
import dev.skyfall.prefs.SkyfallPrefs
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class HttpVisionFallback(private val prefs: SkyfallPrefs) {
    suspend fun ask(jpeg: ByteArray, question: String, uiTree: String): VisionAnswer = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        val key = prefs.vlmApiKey.trim()
        if (key.isBlank()) {
            return@withContext VisionAnswer("", 0, "no vision key")
        }
        try {
            val text = if (prefs.vlmProvider == SkyfallPrefs.PROVIDER_OPENAI) {
                openAi(key, jpeg, question, uiTree)
            } else {
                gemini(key, jpeg, question, uiTree)
            }
            VisionAnswer(text.trim(), elapsed(started), null)
        } catch (error: Throwable) {
            VisionAnswer("", elapsed(started), redact(error.message ?: "vision request failed", key))
        }
    }

    private fun gemini(key: String, jpeg: ByteArray, question: String, uiTree: String): String {
        val model = prefs.resolvedModel().removePrefix("models/")
        val encodedKey = URLEncoder.encode(key, Charsets.UTF_8.name())
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$encodedKey"
        val body = """
            {
              "contents": [{
                "role": "user",
                "parts": [
                  {"text": ${jsonString(prompt(question, uiTree))}},
                  {"inline_data": {"mime_type": "image/jpeg", "data": "${base64(jpeg)}"}}
                ]
              }],
              "generationConfig": {"temperature": 0.2, "maxOutputTokens": 256}
            }
        """.trimIndent()
        val raw = post(url, body, bearer = null)
        val root = JsonParser.parseString(raw).asJsonObject
        val candidates = root.getAsJsonArray("candidates") ?: error(snippet(raw))
        if (candidates.size() == 0) error(snippet(raw))
        val parts = candidates[0].asJsonObject
            .getAsJsonObject("content")
            ?.getAsJsonArray("parts")
            ?: error(snippet(raw))
        return buildString {
            for (index in 0 until parts.size()) {
                val text = parts[index].asJsonObject.get("text")
                if (text != null && text.isJsonPrimitive) append(text.asString)
            }
        }
    }

    private fun openAi(key: String, jpeg: ByteArray, question: String, uiTree: String): String {
        val base = prefs.vlmBaseUrl.trim().trimEnd('/').ifBlank { SkyfallPrefs.DEFAULT_OPENAI_BASE }
        val url = "$base/v1/chat/completions"
        val body = """
            {
              "model": ${jsonString(prefs.resolvedModel())},
              "temperature": 0.2,
              "max_tokens": 256,
              "messages": [{
                "role": "user",
                "content": [
                  {"type": "text", "text": ${jsonString(prompt(question, uiTree))}},
                  {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,${base64(jpeg)}"}}
                ]
              }]
            }
        """.trimIndent()
        val raw = post(url, body, bearer = key)
        val root = JsonParser.parseString(raw).asJsonObject
        val choices = root.getAsJsonArray("choices") ?: error(snippet(raw))
        if (choices.size() == 0) error(snippet(raw))
        val content = choices[0].asJsonObject.getAsJsonObject("message")?.get("content") ?: error(snippet(raw))
        return when {
            content.isJsonPrimitive -> content.asString
            content.isJsonArray -> buildString {
                val parts = content.asJsonArray
                for (index in 0 until parts.size()) {
                    val text = parts[index].asJsonObject.get("text")
                    if (text != null && text.isJsonPrimitive) append(text.asString)
                }
            }
            else -> error(snippet(raw))
        }
    }

    private fun post(url: String, body: String, bearer: String?): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 45_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (bearer != null) connection.setRequestProperty("Authorization", "Bearer $bearer")
            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(body) }
            val stream = if (connection.responseCode in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty().take(8_000)
            if (connection.responseCode !in 200..299) {
                error("HTTP ${connection.responseCode}: ${snippet(text)}")
            }
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun prompt(question: String, uiTree: String): String = buildString {
        append("Answer the question about this Android screenshot in one or two sentences.\n")
        append("UI tree (may be incomplete):\n")
        append(if (uiTree.isBlank()) "(empty)" else uiTree)
        append("\nQuestion: ")
        append(question)
    }

    private fun base64(jpeg: ByteArray): String = Base64.encodeToString(jpeg, Base64.NO_WRAP)

    private fun jsonString(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(char)
            }
        }
        append('"')
    }

    private fun snippet(raw: String): String = raw.replace(Regex("\\s+"), " ").take(180)

    private fun redact(message: String, key: String): String =
        if (key.isBlank()) message.take(300) else message.replace(key, "…").take(300)

    private fun elapsed(started: Long) = (System.nanoTime() - started) / 1_000_000L
}
