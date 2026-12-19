package dev.skyfall

import android.app.UiAutomation
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import dev.skyfall.core.Paths
import dev.skyfall.core.UiNode
import dev.skyfall.model.ModelLocator
import dev.skyfall.runtime.SkyfallRuntime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real Google Clock app. Never clear a pre-existing measurement. */
@RunWith(AndroidJUnit4::class)
class StopwatchJourneyTest {
    private val clock = "com.google.android.deskclock"
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /** A conversational request on the real Clock screen, with the installed local weights. */
    @Test
    fun findStopwatchForAWorkoutWithAndy() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        assumeTrue("Install Andy-Select v2 first", ModelLocator.resolve(instrumentation.targetContext).isFile)
        runBlocking { runtime.backend.warm() }
        check(runtime.backend.ready) { "Local model unavailable" }
        device.pressHome()
        runtime.awaitHomeTree()
        runtime.localCommand("Open Clock", "openApp")
        val original = runtime.await("selected Clock tab") { it.tab() != null }.tab()!!
        try {
            if (original != "tab_menu_clock") runtime.localCommand("Switch to world clock", "tap")
            runtime.await("Clock with a visible stopwatch tab") {
                it.tab() == "tab_menu_clock" && it.any { node -> node.resourceId == "tab_menu_stopwatch" }
            }
            runtime.localCommand("I need the stopwatch for my workout", "tap", route = Paths.ANDY)
            runtime.await("Stopwatch selected") { it.tab() == "tab_menu_stopwatch" }
        } finally {
            if (runtime.busy.value) instrumentation.runOnMainSync { runtime.requestStop() }
            if (runtime.tree().tab() != original) {
                device.findObject(By.res(clock, original))?.click()
                runtime.await("original Clock tab restored") { it.tab() == original }
            }
        }
    }

    @Test
    fun timeAnIntervalThenStopAndReset() = timeAnInterval(fromHome = false)

    @Test
    fun startTheStopwatchFromHomeThenPauseAndResetIt() = timeAnInterval(fromHome = true)

    private fun timeAnInterval(fromHome: Boolean) = withSkyfallService(emulatorOnly = true) { runtime, device ->
        device.pressHome()
        runtime.awaitHomeTree()
        runtime.localCommand("Open Clock", "openApp")
        val original = runtime.await("selected Clock tab") { it.tab() != null }.tab()!!
        var started = false
        try {
            if (original != "tab_menu_stopwatch") runtime.localCommand("Open Stopwatch", "tap")
            val initial = runtime.await("Stopwatch controls") {
                it.tab() == "tab_menu_stopwatch" && it.control("start", "resume", "pause", "stop") != null
            }
            assumeTrue("Leave an existing stopwatch untouched", initial.control("start") != null &&
                initial.control("reset") == null)
            val zero = runtime.await("visible stopwatch digits") {
                it.control("start") != null && it.digits.isNotBlank()
            }.digits
            assumeTrue("Leave a paused measurement untouched", zero.all { it == '0' })

            if (fromHome) {
                // Leave Clock on another tab, then verify Home before giving one natural command.
                runtime.localCommand("Switch to world clock", "tap")
                runtime.await("Clock tab before leaving the app") { it.tab() == "tab_menu_clock" }
                device.pressHome()
                runtime.awaitHomeTree()
            }
            started = true
            if (fromHome) {
                val steps = runtime.localCommand("Start the stopwatch")
                assertEquals("Start must end with a control tap", "tap", steps.last().tool)
            } else {
                runtime.localCommand("Tap Start", "tap")
            }
            val running = runtime.await("elapsed time and Pause or Stop") {
                it.control("pause", "stop") != null && it.digits.any { digit -> digit != '0' }
            }
            Thread.sleep(1_100)
            val later = runtime.await("an advancing stopwatch") {
                it.control("pause", "stop") != null &&
                    (it.digits.toLongOrNull() ?: 0) > running.digits.toLong()
            }
            val pause = when {
                fromHome -> "Pause it"
                later.control("pause") != null -> "Tap Pause"
                else -> "Tap Stop"
            }
            runtime.localCommand(pause, "tap")
            val paused = runtime.await("paused time and Reset") {
                it.control("reset") != null && it.control("resume", "start") != null &&
                    it.digits.any { digit -> digit != '0' }
            }
            Thread.sleep(1_100)
            // Paused digits blink. Wait for the next visible sample before comparing.
            val still = runtime.await("paused digits to reappear") { it.digits.isNotEmpty() }
            assertEquals("The stopwatch kept counting after pause", paused.digits, still.digits)
            runtime.localCommand(if (fromHome) "Reset it" else "Tap Reset", "tap")
            runtime.await("Start with the elapsed time back at zero") {
                it.control("start") != null && it.digits == zero
            }
            started = false
        } finally {
            if (runtime.busy.value) instrumentation.runOnMainSync { runtime.requestStop() }
            try {
                if (started && runtime.tree().tab() == "tab_menu_stopwatch") {
                    // Independent cleanup even if a Skyfall command failed.
                    runtime.tree().control("pause", "stop")?.let { device.restoreTap(it) }
                    val stopped = runtime.await("stopwatch stopped for cleanup") { it.control("start", "resume") != null }
                    stopped.control("reset")?.let { device.restoreTap(it) }
                    runtime.await("stopwatch restored") {
                        it.control("start") != null && it.digits.matches(Regex("0+"))
                    }
                }
            } finally {
                if (runtime.tree().tab() != original) {
                    if (runtime.tree().tab() == null) {
                        runtime.localCommand("Open Clock", "openApp")
                        runtime.await("Clock reopened for cleanup") { it.tab() != null }
                    }
                    if (runtime.tree().tab() != original) device.findObject(By.res(clock, original))?.click()
                    runtime.await("original Clock tab restored") { it.tab() == original }
                }
            }
        }
    }

    private fun List<UiNode>.tab() = singleOrNull { it.selected && it.resourceId.startsWith("tab_menu_") }?.resourceId

    private fun List<UiNode>.control(vararg labels: String) = singleOrNull { node ->
        node.clickable && node.enabled && listOf(node.text, node.contentDescription).any {
            it.trim().lowercase().removeSuffix(" stopwatch") in labels
        }
    }

    // Sample the raw display once per poll. The compact tree merges identical "00" children.
    private class Sample(nodes: List<UiNode>, val digits: String) : List<UiNode> by nodes

    private fun readout(nodes: List<UiNode>): String {
        val flags = Configurator.getInstance().uiAutomationFlags or UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        val automation = instrumentation.getUiAutomation(flags)
        val root = automation.windows.asSequence()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            .mapNotNull { it.root }
            .firstOrNull { it.packageName?.toString() == clock }
            ?: automation.rootInActiveWindow?.takeIf { it.packageName?.toString() == clock }
        fun digits(id: String): String {
            val node = root?.findAccessibilityNodeInfosByViewId("$clock:id/$id")?.singleOrNull() ?: return ""
            if (!node.refresh() || !node.isVisibleToUser) return ""
            return node.text?.toString().orEmpty().filter(Char::isDigit)
        }
        val seconds = digits("stopwatch_time_text")
        val fraction = digits("stopwatch_hundredths_text")
        val display = if (seconds.isNotEmpty() && fraction.isNotEmpty()) seconds + fraction else {
            nodes.singleOrNull { it.resourceId == "stopwatch_time_wrapper" }?.text.orEmpty().filter(Char::isDigit)
        }
        return if (display.isEmpty()) "" else display.trimStart('0').ifEmpty { "0" }
    }

    private fun List<UiNode>.summary() = map { "${it.resourceId}:${it.role}" }.distinct().joinToString()

    private fun UiDevice.restoreTap(node: UiNode) {
        val selector = when {
            node.contentDescription.isNotBlank() -> By.pkg(clock).desc(node.contentDescription)
            node.text.isNotBlank() -> By.pkg(clock).text(node.text)
            else -> return
        }
        if (node.resourceId.isNotBlank()) selector.res(clock, node.resourceId)
        findObjects(selector).singleOrNull()?.click()
    }

    private fun SkyfallRuntime.tree(): Sample {
        var clockNodes = emptyList<UiNode>()
        instrumentation.runOnMainSync {
            clockNodes = service?.captureTree().orEmpty().filter { it.packageName == clock }
        }
        return Sample(clockNodes, if (clockNodes.tab() == "tab_menu_stopwatch") readout(clockNodes) else "")
    }

    private fun SkyfallRuntime.await(description: String, ready: (Sample) -> Boolean): Sample {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        do {
            val nodes = tree()
            if (ready(nodes)) return nodes
            Thread.sleep(100)
        } while (SystemClock.elapsedRealtime() < deadline)
        error("Timed out waiting for $description. ${tree().summary()}")
    }
}
