package dev.skyfall

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.SystemClock
import android.provider.CalendarContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.skyfall.core.WriteActionSafeguard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EverydayJourneyTest {
    /** Check the real outgoing intent without opening an account or writing to a calendar. */
    @Test
    fun requestsOneNewCalendarEventEditor() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        device.pressHome()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val launches = mutableListOf<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                launches += intent
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            runtime.localCommand("Create a new calendar event", "openApp")
            val editor = launches.single()
            assertEquals(Intent.ACTION_INSERT, editor.action)
            assertEquals(CalendarContract.Events.CONTENT_URI, editor.data)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun checkWifiWithoutChangingTheConnection() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        val settings = "com.android.settings"
        val wifi = By.pkg(settings).text("Wi-Fi")
        val connected = By.pkg(settings).hasChild(By.text("AndroidWifi")).hasChild(By.text("Connected"))
        val switch = By.res(settings, "switchWidget")
        device.pressHome()
        fun setting(name: String) = device.executeShellCommand("settings get global $name").trim()
        fun onDefaultNetwork() = device.executeShellCommand("cmd wifi status").lineSequence()
            .any { it.trim() == "Wifi is connected to \"AndroidWifi\"" }
        val mobile = setting("mobile_data")
        assumeTrue("Requires the emulator's default Wi-Fi connection", setting("wifi_on") == "1" && onDefaultNetwork())
        try {
            runtime.localCommand("Open Wi-Fi settings", "openSettings")
            assertTrue("Wi-Fi page not visible", device.wait(Until.hasObject(wifi), 8_000))
            assertTrue("No connected network", device.wait(Until.hasObject(connected), 8_000))
            assertTrue(device.findObject(switch).isChecked)
            // The test runner sees more than the app. A visible label is not a spoken answer.
            if (InstrumentationRegistry.getArguments().getString("requireWifiReadback") == "true") {
                val answer = runtime.localCommand("What's on my screen?", "answer").single().args["text"].orEmpty()
                assertTrue("The answer must identify the network", answer.contains("AndroidWifi"))
                assertTrue("The answer must include connection status", Regex("""\bconnected\b""", RegexOption.IGNORE_CASE).containsMatchIn(answer))
            }
            assertTrue(device.hasObject(connected) && device.findObject(switch).isChecked)
        } finally {
            device.pressHome()
            assertEquals("1", setting("wifi_on"))
            assertTrue("The network changed", onDefaultNetwork())
            assertEquals("Mobile data changed", mobile, setting("mobile_data"))
        }
    }

    @Test
    fun findAPlaceFromHomeWithoutStartingDirections() {
        assumeTrue("Pass -e mapsSearch true on a prepared emulator",
            InstrumentationRegistry.getArguments().getString("mapsSearch") == "true")
        withSkyfallService(emulatorOnly = true) { runtime, device ->
            val maps = "com.google.android.apps.maps"
            device.pressHome()
            try {
                device.executeShellCommand("am force-stop $maps")
                runtime.awaitHomeTree()
                val started = SystemClock.elapsedRealtime()
                runtime.localCommand("Find the Eiffel Tower in Paris on Maps", "openApp")
                assertTrue(SystemClock.elapsedRealtime() - started >= WriteActionSafeguard.HOLD_MS)
                val title = By.pkg(maps).text("Eiffel Tower")
                assertTrue("The landmark is missing", device.wait(Until.hasObject(title), 20_000))
                val directions = By.pkg(maps).descContains("Directions")
                assertTrue("Expected a place ready for directions", device.wait(Until.hasObject(directions), 8_000))
            } finally {
                device.pressHome()
            }
        }
    }

    /** Opt in on a disposable, signed-out Maps setup. Only the public place query goes to Maps. */
    @Test
    fun findTheParisLandmarkInMaps() {
        assumeTrue("Pass -e mapsSearch true on a prepared emulator",
            InstrumentationRegistry.getArguments().getString("mapsSearch") == "true")
        withSkyfallService(emulatorOnly = true) { runtime, device ->
            val maps = "com.google.android.apps.maps"
            val search = By.res(maps, "search_omnibox_edit_text")
            val query = "Eiffel Tower Paris"
            device.pressHome()
            try {
                device.executeShellCommand("am force-stop $maps")
                runtime.localCommand("Open Maps", "openApp")
                assertTrue("Start with Maps signed out on Explore", device.wait(
                    Until.hasObject(By.res(maps, "on_map_directions_button")), 12_000))
                runtime.localCommand("Tap Directions", "tap")
                assertTrue("Expected a blank destination", device.wait(
                    Until.hasObject(By.pkg(maps).text("Choose destination")), 6_000))
                runtime.localCommand("Tap Choose destination", "tap")
                assertTrue("No destination input", device.wait(Until.hasObject(search), 6_000))
                val current = device.findObject(search).text
                assertTrue("Don't overwrite a destination", current.isNullOrBlank() || current == "Choose destination")
                val started = SystemClock.elapsedRealtime()
                runtime.localCommand("Type $query", "type")
                assertTrue(SystemClock.elapsedRealtime() - started >= WriteActionSafeguard.HOLD_MS)
                assertEquals(query, device.findObject(search).text)
                val result = By.pkg(maps)
                    .hasDescendant(By.text("Eiffel Tower"), 2)
                    .hasDescendant(By.textContains("Paris, France"), 2)
                assertTrue("Expected the landmark and Paris address together", device.wait(
                    Until.hasObject(result), 12_000))
                // Leave the candidate list for review. No selection or navigation.
                assertTrue(device.hasObject(search))
            } finally {
                device.pressHome()
            }
        }
    }
}
