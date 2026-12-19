package dev.skyfall

import android.app.Application
import android.content.Context
import dev.skyfall.prefs.SkyfallPrefs
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class VisionPreferencesTest {
    @Test
    fun blankGeminiDefaultsUpgradeWhileExplicitIdsAndKeysStayPut() {
        val prefs = SkyfallPrefs(RuntimeEnvironment.getApplication())
        val placeholder = UUID.randomUUID().toString()
        prefs.saveVision("gemini", placeholder, "", "", false)
        assertEquals("gemini-3.5-flash-lite", prefs.resolvedModel())
        for (id in listOf("gemini-2.5-flash", "gemini-3.8-flash", "models/my-custom-id")) {
            prefs.saveVision("gemini", placeholder, id, "", false)
            val reopened = SkyfallPrefs(RuntimeEnvironment.getApplication())
            assertEquals(id, reopened.resolvedModel())
            assertTrue(placeholder == reopened.vlmApiKey)
            assertFalse(reopened.navigationAdvice)
        }
    }

    @Test
    fun upgradePreservesExistingVisionSettingsWithoutOptingIntoNavigation() {
        val app = RuntimeEnvironment.getApplication()
        val placeholder = UUID.randomUUID().toString()
        app.getSharedPreferences("skyfall", Context.MODE_PRIVATE).edit()
            .putString("vlm_key", placeholder)
            .putString("vlm_provider", "openai")
            .putString("vlm_model", "explicit-model")
            .putString("vlm_base", "https://example.org/v1")
            .apply()
        val prefs = SkyfallPrefs(app)
        assertEquals("openai", prefs.vlmProvider)
        assertEquals("explicit-model", prefs.resolvedModel())
        assertEquals("https://example.org/v1", prefs.vlmBaseUrl)
        assertEquals(placeholder, prefs.vlmApiKey)
        assertFalse(prefs.navigationAdvice)
        prefs.saveVision("openai", placeholder, "explicit-model", prefs.vlmBaseUrl, true)
        assertTrue(SkyfallPrefs(app).navigationAdvice)
        prefs.saveVision("openai", placeholder, "explicit-model", "https://other.example.org", true)
        assertFalse(prefs.navigationAdvice)
        assertTrue(prefs.vlmApiKey.isEmpty())
    }

    @Test
    fun changingProviderCannotReuseThePreviousProvidersKeyOrConsent() {
        val prefs = SkyfallPrefs(RuntimeEnvironment.getApplication())
        val placeholder = UUID.randomUUID().toString()
        prefs.saveVision("gemini", placeholder, "", "", true)
        assertTrue(prefs.navigationAdvice)
        prefs.saveVision("openai", placeholder, "", "", true)
        assertTrue(prefs.vlmApiKey.isEmpty())
        assertFalse(prefs.navigationAdvice)
        prefs.saveVision("openai", placeholder, "", "", true)
        assertTrue(prefs.navigationAdvice)
        prefs.saveVision("openai", "", "", "", true)
        assertFalse(prefs.navigationAdvice)
    }
}
