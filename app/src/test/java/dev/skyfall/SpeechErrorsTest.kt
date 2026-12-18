package dev.skyfall

import android.speech.SpeechRecognizer
import dev.skyfall.core.SpeechErrors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechErrorsTest {
    @Test
    fun codesMatchSpeechRecognizer() {
        assertEquals(SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechErrors.NETWORK_TIMEOUT)
        assertEquals(SpeechRecognizer.ERROR_NETWORK, SpeechErrors.NETWORK)
        assertEquals(SpeechRecognizer.ERROR_AUDIO, SpeechErrors.AUDIO)
        assertEquals(SpeechRecognizer.ERROR_SERVER, SpeechErrors.SERVER)
        assertEquals(SpeechRecognizer.ERROR_CLIENT, SpeechErrors.CLIENT)
        assertEquals(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechErrors.SPEECH_TIMEOUT)
        assertEquals(SpeechRecognizer.ERROR_NO_MATCH, SpeechErrors.NO_MATCH)
        assertEquals(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechErrors.RECOGNIZER_BUSY)
        assertEquals(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechErrors.INSUFFICIENT_PERMISSIONS)
        assertEquals(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, SpeechErrors.TOO_MANY_REQUESTS)
        assertEquals(SpeechRecognizer.ERROR_SERVER_DISCONNECTED, SpeechErrors.SERVER_DISCONNECTED)
        assertEquals(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechErrors.LANGUAGE_NOT_SUPPORTED)
        assertEquals(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, SpeechErrors.LANGUAGE_UNAVAILABLE)
        assertEquals(SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT, SpeechErrors.CANNOT_CHECK_SUPPORT)
        assertEquals(
            SpeechRecognizer.ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS,
            SpeechErrors.CANNOT_LISTEN_TO_DOWNLOAD_EVENTS,
        )
    }

    @Test
    fun everyKnownCodeHasPlainWords() {
        for (code in SpeechErrors.NETWORK_TIMEOUT..SpeechErrors.CANNOT_LISTEN_TO_DOWNLOAD_EVENTS) {
            val text = SpeechErrors.plain(code)
            assertTrue(text.isNotBlank())
            assertFalse(text.contains("accessibility_service"))
            assertTrue(SpeechErrors.retryWithDefault(code))
        }
        assertEquals("No speech heard.", SpeechErrors.plain(SpeechErrors.SPEECH_TIMEOUT))
        assertEquals("No words recognized.", SpeechErrors.plain(SpeechErrors.NO_MATCH))
        assertEquals(
            "The speech language pack is not downloaded.",
            SpeechErrors.plain(SpeechErrors.LANGUAGE_UNAVAILABLE),
        )
        assertEquals("Speech recognition failed (99).", SpeechErrors.plain(99))
        assertFalse(SpeechErrors.retryWithDefault(99))
    }

    @Test
    fun silenceIsOnlyTimeoutAndNoMatch() {
        assertTrue(SpeechErrors.isSilence(SpeechErrors.SPEECH_TIMEOUT))
        assertTrue(SpeechErrors.isSilence(SpeechErrors.NO_MATCH))
        assertFalse(SpeechErrors.isSilence(SpeechErrors.LANGUAGE_UNAVAILABLE))
        assertFalse(SpeechErrors.isSilence(SpeechErrors.AUDIO))
    }
}
