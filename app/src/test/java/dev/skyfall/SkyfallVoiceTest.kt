package dev.skyfall

import android.app.Application
import android.content.Intent
import android.content.pm.ResolveInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.skyfall.core.VoiceLoop
import dev.skyfall.prefs.SkyfallPrefs
import dev.skyfall.voice.SkyfallVoice
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSpeechRecognizer

/** Exercises actual listener lifetimes without an audio recording or speech service. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SkyfallVoiceTest {
    private lateinit var voice: SkyfallVoice
    private lateinit var prefs: SkyfallPrefs
    private val commands = mutableListOf<String>()
    private var stopped = 0

    @Before
    fun setup() {
        val app = RuntimeEnvironment.getApplication()
        prefs = SkyfallPrefs(app)
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
        shadowOf(app.packageManager).addResolveInfoForIntent(
            Intent(RecognitionService.SERVICE_INTERFACE),
            ResolveInfo().apply {
                serviceInfo = ServiceInfo().apply {
                    packageName = "dev.skyfall.test"
                    name = "TestSpeechService"
                    applicationInfo = app.applicationInfo
                }
            },
        )
        voice = SkyfallVoice(
            app,
            Handler(Looper.getMainLooper()),
            onListening = { _, _ -> },
            onNotice = {},
            onDictated = {},
            onCommand = { commands.add(it) },
            onStop = { stopped++; voice.stop() },
            onIdle = {},
            onMicDenied = {},
            allowSystemSpeech = { prefs.allowSystemSpeech },
        )
        voice.startCommand()
        advance(1)
    }

    @Test
    fun cancelOnlyWindowCannotLaunchAnotherCommand() {
        val first = current()
        first.triggerOnResults(words("type hello"))
        advance(400)
        val interrupt = current()
        assertNotSame(first, interrupt)
        first.triggerOnResults(words("send message"))
        interrupt.triggerOnResults(words("tap send"))
        advance(400)
        current().triggerOnPartialResults(words("stop"))
        assertEquals(listOf("type hello"), commands)
        assertEquals(1, stopped)
        assertFalse(voice.active)
        voice.onCommandFinished()
        advance(500)
        assertFalse(voice.active)
    }

    @Test
    fun retiredInterruptCannotRunAfterReturnToListening() {
        current().triggerOnResults(words("open clock"))
        advance(400)
        val interrupt = current()
        voice.onCommandFinished()
        advance(400)
        interrupt.triggerOnError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
        interrupt.triggerOnResults(words("tap send"))
        current().triggerOnPartialResults(words("stop"))
        current().triggerOnResults(words("stopwatch"))
        assertEquals(listOf("open clock", "stopwatch"), commands)
        assertEquals(0, stopped)
        voice.stop()
    }

    @Test
    fun disconnectedLocalProviderGetsOneRetryAndRetiredResultsAreIgnored() {
        val first = current()
        first.triggerOnError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED)
        advance(600)
        assertTrue(first.isDestroyed)
        val second = current()
        assertNotSame(first, second)
        first.triggerOnResults(words("tap send"))
        second.triggerOnError(SpeechRecognizer.ERROR_SERVER)
        advance(600)
        assertFalse(voice.active)
        assertTrue(commands.isEmpty())
        assertEquals(second, current())
    }

    @Test
    fun missingPackStopsWithoutNetworkPermissionFromTheUser() {
        assertFalse(prefs.allowSystemSpeech)
        val local = current()
        local.triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        advance(600)
        assertFalse(voice.active)
        assertTrue(local.isDestroyed)
        assertEquals(local, current())
    }

    @Test
    fun noLocalRecognizerCannotStartSystemDictationByDefault() {
        voice.stop()
        advance(1)
        val local = current()
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false)
        voice.startDictation()
        advance(400)
        assertFalse(voice.active)
        assertEquals(local, current())
    }

    @Test
    fun withdrawingPermissionBeforeRetryPreventsSystemSpeech() {
        prefs.allowSystemSpeech = true
        val local = current()
        local.triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        prefs.allowSystemSpeech = false
        advance(600)
        assertFalse(voice.active)
        assertEquals(local, current())
    }

    @Test
    fun withOptInLocalSilenceDoesNotSwitchRecognizersButMissingPackDoes() {
        prefs.allowSystemSpeech = true
        assertTrue(SkyfallPrefs(RuntimeEnvironment.getApplication()).allowSystemSpeech)
        assertTrue(current().lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        current().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        advance(400)
        assertTrue(current().lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        current().triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        advance(400)
        assertFalse(current().lastRecognizerIntent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false))
        current().triggerOnResults(words("open settings"))
        assertEquals(listOf("open settings"), commands)
        voice.stop()
    }

    @Test
    fun noWordsForThirtySecondsStopsEvenWhenServiceNeverReportsSilence() {
        current().triggerOnReadyForSpeech(Bundle())
        advance(VoiceLoop.SILENCE_BUDGET_MS)
        assertFalse(voice.active)
        assertTrue(current().isDestroyed)
    }

    private fun current() = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())

    private fun words(text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
    }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)
}
