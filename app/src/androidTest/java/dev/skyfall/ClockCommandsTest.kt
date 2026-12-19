package dev.skyfall

import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.provider.AlarmClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.skyfall.core.StandardEval
import dev.skyfall.runtime.SkyfallRuntime
import kotlinx.coroutines.Dispatchers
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
        val network = runtime.localCommand("Open Settings and tap Network & internet")
        assertTrue(StandardEval.judge("open-network", network))
        assertTrue(device.wait(Until.hasObject(By.pkg(settings).text("Airplane mode")), 8_000))
        assertTrue(StandardEval.judge("go-back", runtime.localCommand("Go back")))
        assertTrue(device.wait(Until.hasObject(By.pkg(settings).text("Connected devices")), 8_000))
        assertTrue(StandardEval.judge("scroll-both", runtime.localCommand("Scroll down and then scroll up")))
    }

    @Test
    fun clockTabsAndLocalScreenReading() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        device.pressHome()
        runtime.awaitHomeTree()
        runtime.localCommand("Open Clock")
        assertTrue(device.wait(Until.hasObject(By.res(clock, "tab_menu_alarm")), 8_000))
        runtime.awaitClockTree()
        runtime.localCommand("Open Stopwatch")
        device.expectTab("stopwatch")
        runtime.localCommand("change to work lock")
        device.expectTab("clock")
        val steps = runtime.localCommand("Open Clock and tap Alarm")
        assertTrue(StandardEval.judge("open-alarm", steps))
        device.expectTab("alarm")
        val answer = runtime.localCommand("What is on this screen?").single()
        assertEquals("answer", answer.tool)
        assertTrue(answer.args["text"].orEmpty().contains("Alarm", ignoreCase = true))
    }

    @Test
    fun capturesClockLocallyWithoutSendingAnyPixels() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        runtime.localCommand("Open the alarm clock")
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
        runtime.localCommand("Open the alarm clock")
        device.expectTab("alarm")
        runtime.awaitClockTree()
        fun alarms() = device.findObjects(By.res(clock, "onoff")).sortedBy { it.visibleBounds.top }
        val switches = alarms()
        val first = switches.firstOrNull()
        val label = first?.contentDescription.orEmpty()
        assumeTrue(
            "Requires two sample alarms with a unique, disabled first alarm",
            switches.size >= 2 && first != null && first.isEnabled && first.isCheckable && !first.isChecked &&
                label.isNotBlank() && switches.count { it.contentDescription == label } == 1,
        )
        fun otherAlarms() = alarms().filterNot { it.contentDescription == label }
            .map { it.contentDescription to it.isChecked }
        val unchanged = otherAlarms()
        fun expectState(enabled: Boolean) {
            assertTrue("Wrong state for target alarm", device.wait(
                Until.hasObject(By.res(clock, "onoff").desc(label).checked(enabled)), 4_000,
            ))
            assertTrue("Another alarm changed", unchanged == otherAlarms())
        }
        try {
            runtime.localCommand("Turn on the first alarm")
            expectState(true)
            assertEquals("done", runtime.localCommand("Turn on the first alarm").single().tool)
            expectState(true)
            runtime.localCommand("Turn off the $label")
            expectState(false)

            // Can a single request reach the same alarm starting outside Clock?
            device.pressHome()
            runtime.awaitHomeTree()
            runtime.localCommand("Open the alarm clock and turn on the $label", "openApp", "tap")
            expectState(true)
            runtime.localCommand("Turn off the $label", "tap")
            expectState(false)

            // This time Skyfall must infer the Clock launch from the time alone.
            device.pressHome()
            runtime.awaitHomeTree()
            val activate = "Turn on my $label"
            runtime.localCommand(activate, "openApp", "tap")
            expectState(true)
            runtime.localCommand(activate, "done")
            expectState(true)
            runtime.localCommand("Turn off the $label", "tap")
            expectState(false)
        } finally {
            // A failed launch can leave the emulator on Home. Reopen Clock for cleanup.
            if (!device.hasObject(By.res(clock, "onoff").desc(label))) {
                InstrumentationRegistry.getInstrumentation().targetContext.startActivity(
                    Intent(AlarmClock.ACTION_SHOW_ALARMS).setPackage(clock).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                device.expectTab("alarm")
            }
            val target = device.findObjects(By.res(clock, "onoff").desc(label)).singleOrNull()
            if (target?.isChecked == true) target.click()
            expectState(false)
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
}
