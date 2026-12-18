package dev.skyfall

import com.google.gson.JsonParser
import dev.skyfall.model.VisionClient
import dev.skyfall.prefs.SkyfallPrefs
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The connection is an in-memory fixture, with no network or access to device preferences. */
class VisionClientTest {
    private val placeholder = UUID.randomUUID().toString()
    private val question = "What color is \"Alarm\"?\nShow me."
    private val jpeg = byteArrayOf(1, 2, 3)

    @Test
    fun geminiUsesHeaderAndSkipsPrivateReasoningParts() {
        val response = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"hidden"},{"text":"Red"}]},"finishReason":"STOP"}]}"""
        val http = Stub(response)
        val result = http.client.ask(SkyfallPrefs.PROVIDER_GEMINI, "models/example", "", placeholder, jpeg, question)
        assertEquals("Red", result.text)
        assertNull(result.error)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/example:generateContent", http.destination)
        assertEquals(placeholder, http.getRequestProperty("x-goog-api-key"))
        assertNull(http.getRequestProperty("Authorization"))
        assertFalse(http.instanceFollowRedirects)
        assertFalse(http.body.contains(placeholder))
        val parts = JsonParser.parseString(http.body).asJsonObject
            .getAsJsonArray("contents")[0].asJsonObject.getAsJsonArray("parts")
        assertTrue(parts[0].asJsonObject.get("text").asString.endsWith(question))
        assertEquals("AQID", parts[1].asJsonObject.getAsJsonObject("inline_data").get("data").asString)
    }

    @Test
    fun openAiPreservesModelAndNormalizesCommonBaseUrls() {
        val response = """{"choices":[{"message":{"content":[{"type":"text","text":"Green"}]}}]}"""
        for (base in listOf("https://example.org/api", "https://example.org/api/v1/", "https://example.org/api/v1/chat/completions")) {
            val http = Stub(response)
            val result = http.client.ask(SkyfallPrefs.PROVIDER_OPENAI, "custom-model", base, placeholder, jpeg, question)
            assertEquals("https://example.org/api/v1/chat/completions", http.destination)
            assertEquals("Green", result.text)
            assertFalse(http.instanceFollowRedirects)
            assertEquals("Bearer $placeholder", http.getRequestProperty("Authorization"))
            val body = JsonParser.parseString(http.body).asJsonObject
            assertEquals("custom-model", body.get("model").asString)
            assertTrue(body.has("max_tokens"))
            assertTrue(http.body.contains("data:image/jpeg;base64,AQID"))
            assertFalse(http.body.contains(placeholder))
        }
        val official = Stub("""{"choices":[{"message":{"content":"Red"}}]}""")
        val result = official.client.ask(SkyfallPrefs.PROVIDER_OPENAI, "model", "", placeholder, jpeg, question)
        assertEquals("Red", result.text)
        assertTrue(official.body.contains("max_completion_tokens"))
    }

    @Test
    fun cancellationBeforeConnectionSendsNothing() {
        val http = Stub("unused")
        http.client.cancel()
        val result = http.client.ask(SkyfallPrefs.PROVIDER_GEMINI, "example", "", placeholder, jpeg, question)
        assertEquals("stopped", result.error)
        assertTrue(http.destination.isEmpty())
        assertTrue(http.body.isEmpty())
    }

    @Test
    fun invalidDestinationAndMissingKeyOrScreenshotFailBeforeConnection() {
        val client = VisionClient { error("No connection expected") }
        for (base in listOf("http://example.org", "https://user@example.org", "https://example.org?q=1", "https:/nohost")) {
            val result = client.ask(SkyfallPrefs.PROVIDER_OPENAI, "model", base, placeholder, jpeg, question)
            assertTrue(result.error.orEmpty().contains("HTTPS"))
        }
        val invalid = client.ask(SkyfallPrefs.PROVIDER_GEMINI, "model?extra", "", placeholder, jpeg, question)
        assertTrue(invalid.error.orEmpty().contains("model"))
        val missing = client.ask(SkyfallPrefs.PROVIDER_GEMINI, "example", "", "", jpeg, question)
        assertTrue(missing.error.orEmpty().contains("key"))
        val empty = client.ask(SkyfallPrefs.PROVIDER_GEMINI, "example", "", placeholder, byteArrayOf(), question)
        assertTrue(empty.error.orEmpty().contains("Screenshot"))
    }

    @Test
    fun redirectsProviderErrorsAndMalformedResultsDoNotExposeResponses() {
        for (http in listOf(
            Stub(placeholder, 302), Stub(placeholder, 401), Stub(placeholder, 429), Stub(placeholder),
            Stub("x".repeat(70_000)), Stub("""{"choices":[{"message":{"content":"$placeholder"}}]}"""),
            Stub("""{"choices":[{"message":{"content":"partial"},"finish_reason":"length"}]}"""),
        )) {
            val result = http.client.ask(SkyfallPrefs.PROVIDER_OPENAI, "model", "", placeholder, jpeg, question)
            assertEquals("", result.text)
            assertFalse(result.error.isNullOrBlank())
            assertFalse(result.error.orEmpty().contains(placeholder))
            assertFalse(http.instanceFollowRedirects)
        }
    }

    private class Stub(private val reply: String, private val status: Int = 200) :
        HttpURLConnection(URL("https://fixture.invalid")) {
        var destination = ""
        val client = VisionClient { destination = it.toString(); this }
        private val buffer = ByteArrayOutputStream()
        val body get() = buffer.toString("UTF-8")
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getOutputStream() = buffer
        override fun getInputStream() = reply.byteInputStream()
    }
}
