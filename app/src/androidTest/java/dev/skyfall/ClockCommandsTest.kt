package dev.skyfall

import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.skyfall.core.Paths
import dev.skyfall.core.StandardEval
import dev.skyfall.core.StepLog
import dev.skyfall.runtime.SkyfallRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClockCommandsTest {
    private val clock = "com.google.android.deskclock"
    private val settings = "com.android.settings"

    @Test
    fun settingsNavigationAndScroll() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        device.pressHome()
        val network = runtime.command("Open Settings and tap Network & internet")
        assertTrue(StandardEval.judge("open-network", network))
        assertTrue(device.wait(Until.hasObject(By.pkg(settings).text("Airplane mode")), 8_000))
        assertTrue(StandardEval.judge("go-back", runtime.command("Go back")))
        assertTrue(device.wait(Until.hasObject(By.pkg(settings).text("Connected devices")), 8_000))
        assertTrue(StandardEval.judge("scroll-both", runtime.command("Scroll down and then scroll up")))
    }

    @Test
    fun clockTabsAndLocalScreenReading() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        device.pressHome()
        runtime.command("Open Clock")
        assertTrue(device.wait(Until.hasObject(By.res(clock, "tab_menu_alarm")), 8_000))
        runtime.awaitClockTree()
        runtime.command("Open Stopwatch")
        device.expectTab("stopwatch")
        runtime.command("change to work lock")
        device.expectTab("clock")
        val steps = runtime.command("Open Clock and tap Alarm")
        assertTrue(StandardEval.judge("open-alarm", steps))
        device.expectTab("alarm")
        val answer = runtime.command("What is on this screen?").single()
        assertEquals("answer", answer.tool)
        assertTrue(answer.args["text"].orEmpty().contains("Alarm", ignoreCase = true))
    }

    @Test
    fun capturesClockLocallyWithoutSendingAnyPixels() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        runtime.command("Open the alarm clock")
        device.expectTab("alarm")
        val bytes = runBlocking {
            withTimeout(5_000) {
                withContext(Dispatchers.Main) {
                    val service = requireNotNull(runtime.service)
                    assertEquals(clock, service.captureScreen().header.packageName)
                    service.captureJpeg()
                }
            }
        }
        checkNotNull(bytes) { "Clock screenshot was unavailable" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        assertEquals("image/jpeg", bounds.outMimeType)
        assertTrue(bounds.outWidth > 0 && bounds.outHeight > 0)
    }

    @Test
    fun firstAlarmOnAndOffWithRealSwitchReadback() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        runtime.command("Open the alarm clock")
        device.expectTab("alarm")
        runtime.awaitClockTree()
        val switches = device.findObjects(By.res(clock, "onoff")).sortedBy { it.visibleBounds.top }
        val first = switches.firstOrNull()
        val label = first?.contentDescription.orEmpty()
        assumeTrue(
            "Requires a unique, disabled first alarm",
            first != null && first.isEnabled && first.isCheckable && !first.isChecked &&
                label.isNotBlank() && switches.count { it.contentDescription == label } == 1,
        )
        fun checked(value: Boolean) = device.wait(
            Until.hasObject(By.res(clock, "onoff").desc(label).checked(value)), 4_000,
        )
        try {
            runtime.command("Turn on the first alarm")
            assertTrue(checked(true))
            assertEquals("done", runtime.command("Turn on the first alarm").single().tool)
            assertTrue(checked(true))
            runtime.command("Turn off the $label")
            assertTrue(checked(false))
        } finally {
            val target = device.findObjects(By.res(clock, "onoff").desc(label)).singleOrNull()
            if (target?.isChecked == true) target.click()
            assertTrue("The original alarm must be off", checked(false))
        }
    }

    private fun UiDevice.expectTab(tab: String) {
        assertTrue("Clock did not select $tab", wait(Until.hasObject(By.res(clock, "tab_menu_$tab").selected(true)), 8_000))
    }

    private fun SkyfallRuntime.awaitClockTree() {
        val deadline = SystemClock.elapsedRealtime() + 4_000
        var tabs = 0
        do {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                tabs = service?.captureTree().orEmpty().count { it.packageName == clock && it.role == "tab" }
            }
            if (tabs >= 4) return
            Thread.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Clock window loaded but Skyfall found $tabs tabs. ${diagnostics()}")
    }

    /** Test-only counts, without window titles, text, unknown package names or screenshots. */
    private fun SkyfallRuntime.diagnostics(): String {
        var result = "Disconnected"
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val access = service ?: return@runOnMainSync
            fun counts(): String {
                val tree = access.captureTree()
                val tabs = tree.count { it.resourceId.startsWith("tab_menu_") }
                return "nodes=${tree.size},clock=${tree.count { it.packageName == clock }}," +
                    "tabs=$tabs,switches=${tree.count { it.resourceId == "onoff" }}"
            }
            val windows = access.windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.map {
                val root = it.root
                "id=${it.id},clock=${root?.packageName == clock},active=${it.isActive},children=${root?.childCount}"
            }
            val original = counts()
            val fresh = if (Build.VERSION.SDK_INT >= 33 && access.clearCache()) counts() else "unavailable"
            result = "windows=$windows before=$original fresh=$fresh"
        }
        return result
    }

    private fun SkyfallRuntime.command(text: String): List<StepLog> {
        val prior = runs.value.firstOrNull()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { runUtterance(text) }
        val run = runBlocking {
            withTimeout(12_000) { runs.first { it.isNotEmpty() && it.first() !== prior }.first() }
        }
        assertEquals(text, run.utterance)
        if (run.steps.isEmpty() || run.steps.any { it.path != Paths.FAST || !it.executed || !it.pass }) {
            // Never print screen labels, prompts, draft text, or generated answers.
            val summary = run.steps.map { "${it.path} ${it.tool} ${it.executed} ${it.totalMs}ms" }
            error("Failed $text. $summary ${diagnostics()}")
        }
        return run.steps
    }
}
