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
import dev.skyfall.core.Paths
import dev.skyfall.core.StepLog
import dev.skyfall.runtime.SkyfallRuntime
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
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
            assumeTrue("This journey requires an Android emulator", qemu)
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

/** Exercise the normal runtime after transcription. Check the target app separately. */
internal fun SkyfallRuntime.localCommand(
    text: String,
    vararg tools: String,
    route: String = Paths.FAST,
): List<StepLog> {
    val prior = runs.value.firstOrNull()
    InstrumentationRegistry.getInstrumentation().runOnMainSync { runUtterance(text) }
    val run = runBlocking {
        withTimeout(if (route == Paths.ANDY) 90_000 else 15_000) { runs.first { it.isNotEmpty() && it.first() !== prior }.first() }
    }
    check(text == run.utterance) { "Unexpected runtime command" }
    // Keep diagnostics free of screen contents, drafts and answers.
    val summary = run.steps.map { "${it.path}/${it.tool} ${it.executed} ${it.totalMs}ms" }
    check(run.steps.isNotEmpty() && run.steps.all { it.path == route && it.executed && it.pass }) {
        "Command failed. $summary"
    }
    if (tools.isNotEmpty()) assertEquals("Unexpected steps", tools.toList(), run.steps.map { it.tool })
    return run.steps
}

internal fun SkyfallRuntime.awaitHomeTree() {
    val launchers = setOf("com.google.android.apps.nexuslauncher", "com.android.launcher3")
    val deadline = SystemClock.elapsedRealtime() + 5_000
    var home = false
    do {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val snap = service?.captureScreen()
            home = snap != null && snap.header.packageName in launchers && snap.nodes.isNotEmpty()
        }
        if (home) return
        Thread.sleep(100)
    } while (SystemClock.elapsedRealtime() < deadline)
    error("Skyfall did not reach the launcher.")
}
