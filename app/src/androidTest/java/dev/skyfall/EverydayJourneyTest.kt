package dev.skyfall

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.skyfall.core.WriteActionSafeguard
import dev.skyfall.runtime.SkyfallRuntime
import dev.skyfall.ui.MainActivity
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EverydayJourneyTest {
    private val dentist = "Put Dentist on my calendar tomorrow from 9 to 9:30 AM. Let me review it first."

    @Test
    fun requestsOneNewCalendarEventEditor() = withHomeLaunchMonitor { runtime, launches ->
        runtime.localCommand("Create a new calendar event", "openApp")
        val editor = launches.single()
        assertEquals(Intent.ACTION_INSERT, editor.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, editor.data)
    }

    @Test
    fun preparesOneDentistDraftForReviewFromHome() = withHomeLaunchMonitor { runtime, launches ->
        checkDentistDraft(runtime, launches, dentist, "Dentist")
    }

    @Test
    fun acceptsOfflineSpeechMinutesInTheCalendarDraft() = withHomeLaunchMonitor { runtime, launches ->
        val transcript = "put dentist on my calendar tomorrow from 9 to 9 30 a.m. let me review it first"
        checkDentistDraft(runtime, launches, transcript, "dentist")
    }

    private fun checkDentistDraft(runtime: SkyfallRuntime, launches: List<Intent>, words: String, title: String) {
        val zone = ZoneId.systemDefault()
        val tomorrow = LocalDate.now(zone).plusDays(1)
        val step = runtime.localCommand(words, "openApp").single()
        assertTrue("An unsaved draft should open immediately", step.totalMs < WriteActionSafeguard.HOLD_MS)
        assertTrue("Leave the draft for review in Calendar", step.forReview)

        val editor = launches.single()
        assertEquals(Intent.ACTION_INSERT, editor.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, editor.data)
        assertEquals(title, editor.getStringExtra(CalendarContract.Events.TITLE))
        fun expected(minute: Int) = tomorrow.atTime(9, minute).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected(0), editor.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1))
        assertEquals(expected(30), editor.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1))
        assertEquals(zone.id, editor.getStringExtra(CalendarContract.Events.EVENT_TIMEZONE))
        val allowed = setOf(
            CalendarContract.Events.TITLE, CalendarContract.EXTRA_EVENT_BEGIN_TIME,
            CalendarContract.EXTRA_EVENT_END_TIME, CalendarContract.Events.EVENT_TIMEZONE,
        )
        assertTrue("Only title, date and time belong in the draft", editor.extras?.keySet() == allowed)
    }

    @Test
    fun cancellingAnExternalMapsSearchDoesNotLaunchMaps() = withHomeLaunchMonitor { runtime, launches ->
        val search = "Find the Eiffel Tower in Paris on Maps"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prior = runtime.runs.value.firstOrNull()
        instrumentation.runOnMainSync { runtime.runUtterance(search) }
        val result = runBlocking {
            withTimeout(10_000) {
                val preview = runtime.overlay.first { it.visible && it.busy && it.countdownSec != null }
                assertTrue("The preview should identify the search", preview.subtitle.contains("Eiffel Tower"))
                assertTrue("Maps opened during the countdown", launches.isEmpty())
                instrumentation.runOnMainSync { runtime.requestStop() }
                runtime.runs.first { it.isNotEmpty() && it.first() !== prior }.first()
            }
        }
        check(result.utterance == search) { "Unexpected command" }
        val step = result.steps.single()
        assertTrue("A cancelled search must stay on the device", !step.executed)
        assertEquals("cancelled", step.detail)
        assertTrue("Cancellation opened an activity", launches.isEmpty())
    }

    @Test
    fun localizedSuggestionsRunFromSkyfallItself() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(device.wait(Until.hasObject(By.pkg(context.packageName)), 5_000))
            monitorLaunches(runtime) { launches ->
                for (locale in listOf(Locale.US, Locale.forLanguageTag("es-ES"))) {
                    val config = Configuration(context.resources.configuration).apply { setLocale(locale) }
                    val localized = context.createConfigurationContext(config)
                    val before = launches.size
                    runtime.localCommand(localized.getString(R.string.suggest_alarm), "openApp")
                    runtime.localCommand(localized.getString(R.string.suggest_bluetooth), "openSettings")
                    runtime.localCommand(localized.getString(R.string.suggest_wifi), "answer")
                    runtime.localCommand(localized.getString(R.string.suggest_event), "openApp")
                    assertEquals(
                        listOf(AlarmClock.ACTION_SHOW_ALARMS, Settings.ACTION_BLUETOOTH_SETTINGS, Intent.ACTION_INSERT),
                        launches.drop(before).map { it.action },
                    )
                    assertEquals(CalendarContract.Events.CONTENT_URI, launches.last().data)
                }
            }
        }
    }

    private fun withHomeLaunchMonitor(
        test: (SkyfallRuntime, List<Intent>) -> Unit,
    ) = withSkyfallService(emulatorOnly = true) { runtime, device ->
        device.pressHome()
        runtime.awaitHomeTree()
        monitorLaunches(runtime) { launches -> test(runtime, launches) }
    }

    /** Capture and block every launch so neither a real account nor a calendar write is needed. */
    private fun monitorLaunches(runtime: SkyfallRuntime, test: (List<Intent>) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val launches = CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                launches += intent
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            test(launches)
        } finally {
            if (runtime.busy.value) instrumentation.runOnMainSync { runtime.requestStop() }
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun checkWifiFromHomeWithoutInventingAName() = withSkyfallService(emulatorOnly = true) { runtime, device ->
        device.pressHome()
        runtime.awaitHomeTree()
        fun setting(name: String) = device.executeShellCommand("settings get global $name").trim()
        fun connected() = device.executeShellCommand("cmd wifi status").lineSequence()
            .any { it.trim() == "Wifi is connected to \"AndroidWifi\"" }
        val mobile = setting("mobile_data")
        assumeTrue("Requires the emulator's default Wi-Fi connection", setting("wifi_on") == "1" && connected())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
        val network = requireNotNull(manager.activeNetwork) { "Missing default network" }
        val caps = requireNotNull(manager.getNetworkCapabilities(network))
        assertTrue("Expected Wi-Fi as the default transport", caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        try {
            val step = runtime.localCommand("Which Wi-Fi network am I connected to?", "answer").single()
            val status = when {
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> "This connection may need sign-in."
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "Android verified internet access."
                else -> "Android hasn't confirmed internet access."
            }
            // Only the test runner knows the SSID. Exact match rejects guessed names and unrelated labels.
            val expected = "You're connected to Wi-Fi. I can't see the Wi-Fi network name. Check Wi-Fi settings. $status"
            assertTrue("Expected a local Wi-Fi status with the name withheld", step.args["text"] == expected)
            runtime.awaitHomeTree()
        } finally {
            assertTrue("The default network changed", manager.activeNetwork == network)
            assertEquals("1", setting("wifi_on"))
            assertTrue("The Wi-Fi association changed", connected())
            assertEquals("Mobile data changed", mobile, setting("mobile_data"))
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
                val step = runtime.localCommand("Type $query", "type").single()
                assertTrue("Typing in a field should be immediate", step.totalMs < WriteActionSafeguard.HOLD_MS)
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
