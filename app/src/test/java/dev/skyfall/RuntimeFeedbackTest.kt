package dev.skyfall

import android.app.Application
import android.os.Looper
import dev.skyfall.runtime.SkyfallRuntime
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class RuntimeFeedbackTest {
    @Test
    fun missingServiceExplainsTheFixAndHistoryDropsOldestRuns() {
        val app = RuntimeEnvironment.getApplication()
        val runtime = SkyfallRuntime(app)
        val main = shadowOf(Looper.getMainLooper())
        repeat(52) {
            runtime.runUtterance("test $it")
            main.idle()
        }
        val runs = runtime.runs.value
        assertEquals(50, runs.size)
        assertEquals("test 51", runs.first().utterance)
        assertEquals("test 2", runs.last().utterance)
        assertFalse(runs.first().steps.single().executed)
        val reason = app.getString(R.string.command_needs_access)
        assertEquals(reason, runs.first().steps.single().detail)
        assertEquals(reason, runtime.overlay.value.subtitle)
        main.idleFor(5, TimeUnit.SECONDS)
        assertEquals("Idle", runtime.overlay.value.title)
        assertFalse(runtime.busy.value)
    }
}
