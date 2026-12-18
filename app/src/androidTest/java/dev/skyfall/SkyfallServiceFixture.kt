package dev.skyfall

import android.Manifest
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import dev.skyfall.access.OverlayPill
import dev.skyfall.access.SkyfallAccessibilityService
import dev.skyfall.runtime.SkyfallRuntime
import org.junit.Assume.assumeTrue

/** Keep other services enabled. UiAutomation normally suppresses them, including Skyfall itself. */
internal fun withSkyfallService(
    emulatorOnly: Boolean = false,
    test: (SkyfallRuntime, UiDevice) -> Unit,
) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val config = Configurator.getInstance()
    val oldFlags = config.uiAutomationFlags
    val flags = oldFlags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
    config.setUiAutomationFlags(flags)
    try {
        val automation = instrumentation.getUiAutomation(flags)
        val device = UiDevice.getInstance(instrumentation)
        if (emulatorOnly) {
            val qemu = listOf("ro.kernel.qemu", "ro.boot.qemu").any {
                device.executeShellCommand("getprop $it").trim() == "1"
            }
            assumeTrue("Clock tests only run on Android emulators", qemu)
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val runtime = SkyfallApp.from(context).runtime
        val resolver = context.contentResolver
        val services = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val enabled = Settings.Secure.ACCESSIBILITY_ENABLED
        val original = Settings.Secure.getString(resolver, services)
        val previous = Settings.Secure.getString(resolver, enabled)
        val component = ComponentName(context, SkyfallAccessibilityService::class.java)
        val entries = original.orEmpty().split(':').filter { it.isNotBlank() }
        val present = entries.any { ComponentName.unflattenFromString(it) == component }
        fun set(key: String, value: String?) {
            automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
            try {
                check(Settings.Secure.putString(resolver, key, value)) { "Could not set $key" }
            } finally {
                automation.dropShellPermissionIdentity()
            }
        }

        try {
            if (!present) set(services, (entries + component.flattenToString()).joinToString(":"))
            if (previous != "1") set(enabled, "1")
            // onServiceConnected publishes the reference before the overlay's
            // window token is ready. Require the same usable service across ticks.
            val deadline = SystemClock.elapsedRealtime() + 15_000
            var candidate: SkyfallAccessibilityService? = null
            var settled = 0
            while (settled < 3 && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(100)
                instrumentation.runOnMainSync {
                    val current = runtime.service
                    settled = if (current != null && current === candidate &&
                        !runtime.busy.value && OverlayPill.canCancel()) settled + 1 else 0
                    candidate = current
                }
            }
            check(settled == 3) { "Skyfall never settled. Connected=${runtime.service != null} busy=${runtime.busy.value}" }
            test(runtime, device)
        } finally {
            if (runtime.busy.value) instrumentation.runOnMainSync { runtime.requestStop() }
            if (!present) set(services, original)
            if (previous != "1") set(enabled, previous)
            // Settings writes return before the old service receives onDestroy.
            if (!present) {
                val deadline = SystemClock.elapsedRealtime() + 5_000
                while (runtime.service != null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100)
                check(runtime.service == null) { "Skyfall accessibility did not disconnect" }
            }
        }
    } finally {
        config.setUiAutomationFlags(oldFlags)
    }
}
