package dev.skyfall

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Looper
import com.google.gson.JsonParser
import dev.skyfall.core.CommandRun
import dev.skyfall.core.LogExport
import dev.skyfall.core.Paths
import dev.skyfall.core.SelfTestResult
import dev.skyfall.core.StepLog
import dev.skyfall.runtime.SkyfallRuntime
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LogExportTest {
    @Test
    fun onlyAllowlistedCategoriesAndMetricsCanLeaveTheApp() {
        val privateText = "SYNTHETIC_PRIVATE_TEXT"
        val step = StepLog(
            command = privateText, step = 1, path = Paths.ANDY, action = privateText,
            tool = "type", args = mapOf("text" to privateText), ttftMs = 25, totalMs = 84,
            executed = true, pass = true, detail = privateText, prompt = privateText,
            raw = privateText, parsed = privateText,
        )
        val unknown = step.copy(step = 2, tool = privateText, path = privateText)
        val run = CommandRun(privateText, privateText, listOf(step, unknown), true, 123456789)
        val selfTest = SelfTestResult(privateText, privateText, privateText, true, true, 32, 35, privateText, privateText)
        val exported = LogExport.toJson(listOf(run), listOf(selfTest), privateText)
        assertFalse(exported.contains(privateText))
        assertFalse(exported.contains("123456789"))
        val json = JsonParser.parseString(exported).asJsonObject
        val steps = json.getAsJsonArray("commands")[0].asJsonObject.getAsJsonArray("steps")
        val kept = steps[0].asJsonObject
        assertEquals(setOf("step", "path", "tool", "ttftMs", "totalMs", "executed", "pass"), kept.keySet())
        assertEquals("type", kept.get("tool").asString)
        assertEquals(Paths.ANDY, kept.get("path").asString)
        assertEquals(84, kept.get("totalMs").asInt)
        assertTrue(kept.get("pass").asBoolean)
        assertEquals("unknown", steps[1].asJsonObject.get("tool").asString)
        assertEquals("unknown", steps[1].asJsonObject.get("path").asString)
    }

    @Test
    fun copyUsesSensitiveClipboardFlagWithoutWritingDiagnosticsToDisk() {
        val app = RuntimeEnvironment.getApplication()
        val runtime = SkyfallRuntime(app)
        runtime.runUtterance("SYNTHETIC_PRIVATE_TEXT")
        shadowOf(Looper.getMainLooper()).idle()
        val exported = runtime.exportLog()
        val clipboard = app.getSystemService(ClipboardManager::class.java)
        val clip = requireNotNull(clipboard.primaryClip)
        assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        assertEquals(exported, clip.getItemAt(0).text.toString())
        assertFalse(exported.contains("SYNTHETIC_PRIVATE_TEXT"))
        assertFalse(File(app.getExternalFilesDir(null) ?: app.filesDir, "benchmark/last-run.json").exists())
    }
}
