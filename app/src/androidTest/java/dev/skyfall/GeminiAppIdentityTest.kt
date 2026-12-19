package dev.skyfall

import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonParser
import dev.skyfall.core.GeminiModel
import dev.skyfall.model.GeminiAppIdentity
import dev.skyfall.model.VisionClient
import dev.skyfall.model.testGemini
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GeminiAppIdentityTest {
    @Test
    @Suppress("DEPRECATION")
    fun usesTheInstalledAppsCurrentSigner() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val identity = checkNotNull(GeminiAppIdentity.read(context))
        assertEquals(context.packageName, identity.packageName)
        assertTrue(identity.cert.matches(Regex("[0-9A-F]{40}")))

        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signer = checkNotNull(info.signingInfo).apkContentsSigners.orEmpty().single()
        val expected = MessageDigest.getInstance("SHA-1").digest(signer.toByteArray())
        val actual = identity.cert.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertTrue(expected.contentEquals(actual))
    }

    @Test
    fun settingsProbeSendsOnlyASmallBlueImageAndKeepsKeyOutOfBody() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val key = UUID.randomUUID().toString()
        val sent = ByteArrayOutputStream()
        val http = object : HttpURLConnection(URL("https://fixture.invalid")) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = 200
            override fun getOutputStream() = sent
            override fun getInputStream() =
                """{"candidates":[{"content":{"parts":[{"text":"Blue"}]},"finishReason":"STOP"}]}""".byteInputStream()
        }
        val result = runBlocking {
            testGemini(context, GeminiModel.default.id, key, VisionClient { http })
        }
        assertTrue(result.text == "Blue" && result.error == null)
        val body = sent.toString("UTF-8")
        assertFalse(body.contains(key))
        val parts = JsonParser.parseString(body).asJsonObject.getAsJsonArray("contents")
            .single().asJsonObject.getAsJsonArray("parts")
        assertEquals(2, parts.size())
        val image = parts[1].asJsonObject.getAsJsonObject("inline_data")
        assertEquals("image/jpeg", image.get("mime_type").asString)
        val bytes = Base64.getDecoder().decode(image.get("data").asString)
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(64, bitmap.width)
            assertEquals(64, bitmap.height)
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            // JPEG conversion can shift a color channel by a few levels.
            assertTrue(pixels.all { Color.blue(it) >= 245 && Color.red(it) <= 10 && Color.green(it) <= 10 })
        } finally {
            bitmap.recycle()
        }
    }
}
