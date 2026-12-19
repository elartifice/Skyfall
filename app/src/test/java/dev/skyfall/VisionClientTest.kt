package dev.skyfall

import com.google.gson.JsonParser
import dev.skyfall.core.Failure
import dev.skyfall.core.GeminiModel
import dev.skyfall.core.VisionTrace
import dev.skyfall.model.GeminiAppIdentity
import dev.skyfall.model.VisionClient
import dev.skyfall.prefs.SkyfallPrefs
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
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
    private val identity = GeminiAppIdentity("org.example.fixture", "AB".repeat(20))

    @Test
    fun routeIsAnnouncedOnlyWhenAProviderRequestActuallyStarts() {
        var requests = 0
        val http = Stub("""{"candidates":[{"content":{"parts":[{"text":"Blue"}]}}]}""")
        fun ask(key: String, image: ByteArray) = http.client.ask(
            SkyfallPrefs.PROVIDER_GEMINI, "models/example", "", key, image, question,
            onRequest = { requests++ },
        )
        ask("", jpeg)
        ask(placeholder, byteArrayOf())
        assertEquals(0, requests)
        assertEquals("Blue", ask(placeholder, jpeg).text)
        assertEquals(1, requests)
    }

    @Test
    fun geminiUsesHeaderAndSkipsPrivateReasoningParts() {
        val response = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"hidden"},{"text":"Red"}]},"finishReason":"STOP"}]}"""
        val http = Stub(response)
        val result = http.client.ask(SkyfallPrefs.PROVIDER_GEMINI, "models/example", "", placeholder, jpeg, question)
        assertEquals("Red", result.text)
        assertNull(result.error)
        assertEquals(VisionTrace(true, null, 200), result.trace)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/example:generateContent", http.destination)
        assertEquals(placeholder, http.getRequestProperty("x-goog-api-key"))
        assertNull(http.getRequestProperty("Authorization"))
        assertNull(http.getRequestProperty("X-Android-Package"))
        assertNull(http.getRequestProperty("X-Android-Cert"))
        assertFalse(http.instanceFollowRedirects)
        assertFalse(http.body.contains(placeholder))
        val parts = JsonParser.parseString(http.body).asJsonObject
            .getAsJsonArray("contents")[0].asJsonObject.getAsJsonArray("parts")
        assertTrue(parts[0].asJsonObject.get("text").asString.endsWith(question))
        assertEquals("AQID", parts[1].asJsonObject.getAsJsonObject("inline_data").get("data").asString)
    }

    @Test
    fun geminiUsesExactlyTheSelectedPresetAndAndroidHeadersOnce() {
        for (preset in GeminiModel.entries) {
            val http = Stub("""{"candidates":[{"content":{"parts":[{"text":"Blue"}]},"finishReason":"STOP"}]}""")
            val result = http.client.ask(
                SkyfallPrefs.PROVIDER_GEMINI, "models/${preset.id}", "", placeholder, jpeg, question, identity,
            )
            assertEquals("Blue", result.text)
            assertNull(result.failure)
            assertEquals(VisionTrace(true, preset, 200), result.trace)
            assertEquals("https://generativelanguage.googleapis.com/v1beta/models/${preset.id}:generateContent", http.destination)
            assertEquals(identity.packageName, http.getRequestProperty("X-Android-Package"))
            assertEquals(identity.cert, http.getRequestProperty("X-Android-Cert"))
            assertFalse(http.body.contains(identity.packageName))
            assertFalse(http.body.contains(identity.cert))
            assertEquals(1, http.attempts)
        }
    }

    @Test
    fun openAiPreservesModelAndNormalizesCommonBaseUrls() {
        val response = """{"choices":[{"message":{"content":[{"type":"text","text":"Green"}]}}]}"""
        for (base in listOf("https://example.org/api", "https://example.org/api/v1/", "https://example.org/api/v1/chat/completions")) {
            val http = Stub(response)
            val result = http.client.ask(SkyfallPrefs.PROVIDER_OPENAI, "custom-model", base, placeholder, jpeg, question, identity)
            assertEquals("https://example.org/api/v1/chat/completions", http.destination)
            assertEquals("Green", result.text)
            assertFalse(http.instanceFollowRedirects)
            assertEquals("Bearer $placeholder", http.getRequestProperty("Authorization"))
            assertNull(http.getRequestProperty("x-goog-api-key"))
            assertNull(http.getRequestProperty("X-Android-Package"))
            assertNull(http.getRequestProperty("X-Android-Cert"))
            assertEquals(VisionTrace(false, null, 200), result.trace)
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
        assertEquals(Failure.CANCELLED, result.failure)
        assertEquals(0, http.attempts)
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
        assertEquals(Failure.INVALID_CONFIG, invalid.failure)
        val missing = client.ask(SkyfallPrefs.PROVIDER_GEMINI, "example", "", "", jpeg, question)
        assertTrue(missing.error.orEmpty().contains("key"))
        assertEquals(Failure.NO_KEY, missing.failure)
        val unsafe = client.ask(SkyfallPrefs.PROVIDER_GEMINI, "example", "", "$placeholder\nextra", jpeg, question)
        assertEquals(Failure.KEY_REJECTED, unsafe.failure)
        assertFalse(unsafe.toString().contains(placeholder))
        val empty = client.ask(SkyfallPrefs.PROVIDER_GEMINI, "example", "", placeholder, byteArrayOf(), question)
        assertTrue(empty.error.orEmpty().contains("Screenshot"))
        assertEquals(Failure.SCREENSHOT_UNAVAILABLE, empty.failure)
    }

    @Test
    fun geminiClassifiesHttpErrorsWithoutEchoingProviderMessagesOrRetrying() {
        for ((status, reason, failure) in listOf(
            Triple(302, "", Failure.REQUEST_REJECTED),
            Triple(400, "API_KEY_INVALID", Failure.KEY_REJECTED),
            Triple(400, "API_KEY_EXPIRED", Failure.KEY_REJECTED),
            Triple(400, "UNKNOWN", Failure.REQUEST_REJECTED),
            Triple(401, "", Failure.KEY_REJECTED),
            Triple(403, "API_KEY_ANDROID_APP_BLOCKED", Failure.APP_RESTRICTED),
            Triple(403, "API_KEY_SERVICE_BLOCKED", Failure.SERVICE_DISABLED),
            Triple(403, "SERVICE_DISABLED", Failure.SERVICE_DISABLED),
            Triple(403, "UNKNOWN", Failure.ACCESS_DENIED),
            Triple(404, "", Failure.MODEL_UNAVAILABLE),
            Triple(429, "", Failure.RATE_LIMIT),
            Triple(503, "", Failure.PROVIDER_UNAVAILABLE),
        )) {
            val body = """{"error":{"message":"private-body $placeholder","details":[{},{"reason":"$reason"}]}}"""
            assertGeminiFailure(body, status, failure)
        }
        assertGeminiFailure("<html>private-body $placeholder</html>", 403, Failure.ACCESS_DENIED)
    }

    @Test
    fun geminiDiscardsPartialBlockedAndUnusableReplies() {
        for (reason in listOf("MAX_TOKENS", "SAFETY", "BLOCKLIST", "PROHIBITED_CONTENT", "RECITATION", "SPII", "IMAGE_SAFETY")) {
            val body = """{"candidates":[{"finishReason":"$reason","content":{"parts":[{"text":"private-body"}]}}]}"""
            assertGeminiFailure(body, 200, if (reason == "MAX_TOKENS") Failure.OUTPUT_LIMIT else Failure.BLOCKED)
        }
        assertGeminiFailure("""{"promptFeedback":{"blockReason":"SAFETY"}}""", 200, Failure.BLOCKED)
        assertGeminiFailure("""{"candidates":[]}""", 200, Failure.EMPTY_ANSWER)
        assertGeminiFailure("""{"candidates":[{"content":{"parts":[{"text":"private-body $placeholder"}]}}]}""",
            200, Failure.EMPTY_ANSWER)
        assertGeminiFailure("<html>private-body $placeholder</html>", 200, Failure.INVALID_RESPONSE)
        assertGeminiFailure("private-body".repeat(6000), 200, Failure.RESPONSE_TOO_LARGE)
    }

    private fun assertGeminiFailure(body: String, status: Int, failure: Failure) {
        val http = Stub(body, status)
        val result = http.client.ask(SkyfallPrefs.PROVIDER_GEMINI, "gemini-3.1-flash-lite", "", placeholder, jpeg, question)
        assertEquals(failure, result.failure)
        assertEquals(VisionTrace(true, GeminiModel.FLASH_31_LITE, status), result.trace)
        assertTrue(result.text.isEmpty())
        assertFalse(result.error.isNullOrBlank())
        assertFalse(result.toString().contains(placeholder))
        assertFalse(result.toString().contains("private-body"))
        assertFalse(http.instanceFollowRedirects)
        assertEquals(1, http.attempts)
    }

    @Test
    fun connectionFailuresDoNotBlameTheKeyOrExposeExceptionText() {
        for ((exception, failure) in listOf(
            SocketTimeoutException(placeholder) to Failure.TIMEOUT,
            IOException(placeholder) to Failure.NETWORK,
        )) {
            var attempts = 0
            val client = VisionClient {
                attempts++
                throw exception
            }
            val result = client.ask(SkyfallPrefs.PROVIDER_GEMINI, "example", "", placeholder, jpeg, question)
            assertEquals(failure, result.failure)
            assertEquals(VisionTrace(true), result.trace)
            assertFalse(result.toString().contains(placeholder))
            assertEquals(1, attempts)
        }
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
            assertEquals(1, http.attempts)
        }
    }

    private class Stub(private val reply: String, private val status: Int = 200) :
        HttpURLConnection(URL("https://fixture.invalid")) {
        var destination = ""
        var attempts = 0
        val client = VisionClient {
            attempts++
            destination = it.toString()
            this
        }
        private val buffer = ByteArrayOutputStream()
        val body get() = buffer.toString("UTF-8")
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getOutputStream() = buffer
        override fun getInputStream() = reply.byteInputStream()
        override fun getErrorStream() = reply.byteInputStream()
    }
}
