package dev.skyfall

import android.speech.SpeechRecognizer
import dev.skyfall.core.SpeechErrors
import dev.skyfall.core.ListenNext
import dev.skyfall.core.VoiceLoop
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
    fun missingLanguageCanUseSystemSpeechButSilenceAndContentionStayLocal() {
        assertTrue(SpeechErrors.retryWithDefault(SpeechErrors.LANGUAGE_UNAVAILABLE))
        assertTrue(SpeechErrors.retryWithDefault(SpeechErrors.LANGUAGE_NOT_SUPPORTED))
        assertFalse(SpeechErrors.retryWithDefault(SpeechErrors.NO_MATCH))
        assertFalse(SpeechErrors.retryWithDefault(SpeechErrors.SPEECH_TIMEOUT))
        assertFalse(SpeechErrors.retryWithDefault(SpeechErrors.RECOGNIZER_BUSY))
        assertFalse(SpeechErrors.retryWithDefault(SpeechErrors.INSUFFICIENT_PERMISSIONS))
    }

    @Test
    fun recognizerRetriesBackOffAndStopOnRepeatedFailures() {
        fun after(failures: Int) = VoiceLoop.onRecognizerError(
            SpeechErrors.RECOGNIZER_BUSY, true, 1_000L, 2_000L, failures,
        )
        assertEquals(ListenNext.RETRY, after(1).next)
        assertTrue(VoiceLoop.retryDelayMs(2) > VoiceLoop.retryDelayMs(1))
        assertEquals(ListenNext.STOP, after(VoiceLoop.MAX_ERRORS).next)
        val quiet = VoiceLoop.onRecognizerError(SpeechErrors.NO_MATCH, true, 1_000L, 2_000L)
        assertEquals(ListenNext.RETRY, quiet.next)
        assertEquals(null, quiet.notice)
    }

    @Test
    fun interruptionMatchesOnlyAStopPhrase() {
        assertTrue(VoiceLoop.shouldStop("Stop.", final = false, running = true))
        assertTrue(VoiceLoop.shouldStop("Cancelar", final = true, running = true))
        assertFalse(VoiceLoop.shouldStop("stop", final = false, running = false))
        assertFalse(VoiceLoop.shouldStop("stopwatch", final = true, running = true))
        assertFalse(VoiceLoop.shouldStop("type stop", final = true, running = false))
    }

    @Test
    fun cancelPhrasesMustOccupyTheEntireRecognitionResult() {
        for (phrase in listOf(
            "cancel", "CANCEL IT.", "Please, cancel!", "Cancel that, please.", "cancel, cancel",
            "Stop!", "stop it", "Para", "¡Cancela!", "Cancelar", "Por favor, cancela eso.",
            "cancela esto", "cancélalo", "Cancélala, por favor", "cancela, cancela", "páralo",
        )) {
            assertTrue(phrase, VoiceLoop.shouldStop(phrase, final = false, running = true))
            assertTrue(phrase, VoiceLoop.shouldStop(phrase, final = true, running = true))
            assertFalse(phrase, VoiceLoop.shouldStop(phrase, final = false, running = false))
        }
        for (words in listOf(
            "", " ", "confirm", "yes", "confirmar", "type cancel", "tap cancel", "stopwatch",
            "don't cancel", "do not stop", "no canceles", "para mañana", "cancel and open Clock",
            "send cancel", "type please cancel", "cancelled", "cancel my appointment",
        )) {
            assertFalse(words, VoiceLoop.shouldStop(words, final = false, running = true))
            assertFalse(words, VoiceLoop.shouldStop(words, final = true, running = true))
        }
    }

    @Test
    fun silenceIsOnlyTimeoutAndNoMatch() {
        assertTrue(SpeechErrors.isSilence(SpeechErrors.SPEECH_TIMEOUT))
        assertTrue(SpeechErrors.isSilence(SpeechErrors.NO_MATCH))
        assertFalse(SpeechErrors.isSilence(SpeechErrors.LANGUAGE_UNAVAILABLE))
        assertFalse(SpeechErrors.isSilence(SpeechErrors.AUDIO))
    }
}
