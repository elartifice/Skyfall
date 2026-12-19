package dev.skyfall

import android.app.KeyguardManager
import android.app.UiAutomation
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScreenOffTest {
    @Test
    fun screenOffCancelsPendingSendBeforeWake() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val power = context.getSystemService(PowerManager::class.java)
        fun secure() = keyguard.isDeviceSecure || keyguard.isKeyguardSecure

        // Check before the fixture enables Skyfall or launches the local form.
        assumeTrue("Requires API 35", Build.VERSION.SDK_INT == 35)
        assumeTrue("Requires an awake, unlocked emulator without credentials",
            power.isInteractive && !keyguard.isKeyguardLocked && !secure())
        val flags = Configurator.getInstance().uiAutomationFlags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        val automation = instrumentation.getUiAutomation(flags)
        val emulator = listOf("ro.boot.qemu", "ro.kernel.qemu").any { property ->
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("getprop $property"))
                .bufferedReader().use { it.readLine()?.trim() == "1" }
        }
        assumeTrue("Never switch off a physical device", emulator)

        withMessageTarget { target ->
            val device = UiDevice.getInstance(instrumentation)
            val draft = "Running ten minutes late"
            target.run("type $draft and send a message")
            target.awaitSendCountdown()
            target.onScreen {
                assertEquals(draft, it.field.text.toString())
                assertTrue(it.result.text.isEmpty())
            }
            check(!secure() && !keyguard.isKeyguardLocked && power.isInteractive)
            try {
                device.sleep()
                await("screen off") { !power.isInteractive }
                await("cancellation before wake") { !target.runtime.busy.value }
                assertFalse("The display woke before the command finished", power.isInteractive)
            } finally {
                device.wakeUp()
                await("screen on") { power.isInteractive }
                if (keyguard.isKeyguardLocked && !secure()) {
                    val x = device.displayWidth / 2
                    val height = device.displayHeight
                    device.swipe(x, height * 4 / 5, x, height / 5, 20)
                }
                await("nonsecure emulator unlocked") { !keyguard.isKeyguardLocked }
            }

            val steps = target.finish()
            assertEquals(listOf("type", "tap"), steps.map { it.tool })
            assertTrue(steps.first().executed)
            assertFalse(steps.last().executed)
            assertEquals("cancelled", steps.last().detail)
            target.awaitReady()
            target.onScreen {
                assertEquals("The draft must survive wake", draft, it.field.text.toString())
                assertTrue("The local outbox must remain empty", it.result.text.isEmpty())
            }
        }
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out waiting for $description" }
            SystemClock.sleep(50)
        }
    }
}
