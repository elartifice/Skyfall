package dev.skyfall

import android.Manifest
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Looper
import dev.skyfall.core.VoiceLoop
import dev.skyfall.runtime.SkyfallRuntime
import dev.skyfall.voice.ListeningService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MicrophoneSessionTest {
    @Test
    fun resumeIsSilentAndBothStopAndTimeoutReleaseTheService() {
        val app = RuntimeEnvironment.getApplication()
        val services = shadowOf(app)
        services.grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        val runtime = SkyfallRuntime(app)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        runtime.onActivityResume(activity)
        assertNull(services.nextStartedService)

        val service = ListeningService::class.java.name
        runtime.onAccessibilityButton()
        assertEquals(service, services.nextStartedService?.component?.className)
        runtime.onMicServiceReady()
        assertTrue(runtime.listening.value)
        runtime.onAccessibilityButton()
        assertFalse(runtime.listening.value)
        assertEquals(service, services.nextStoppedService?.component?.className)

        runtime.startDictation()
        assertEquals(service, services.nextStartedService?.component?.className)
        runtime.onMicServiceReady()
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnReadyForSpeech(Bundle())
        shadowOf(Looper.getMainLooper()).idleFor(VoiceLoop.SILENCE_BUDGET_MS, TimeUnit.MILLISECONDS)
        assertFalse(runtime.listening.value)
        assertEquals(service, services.nextStoppedService?.component?.className)
    }
}
