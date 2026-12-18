package dev.skyfall

import dev.skyfall.core.SpeechErrors
import dev.skyfall.core.VoiceLoop
import dev.skyfall.core.VoiceLoop.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLoopTest {
    @Test
    fun silenceListensAgain() {
        assertEquals(Next.Listen(VoiceLoop.RELISTEN_MS), VoiceLoop.afterError(SpeechErrors.NO_MATCH, failures = 0))
        assertEquals(Next.Listen(VoiceLoop.RELISTEN_MS), VoiceLoop.afterError(SpeechErrors.SPEECH_TIMEOUT, failures = 9))
    }

    @Test
    fun aBusyOrDroppedRecognizerIsRetriedWithALongerPauseEachTime() {
        val codes = listOf(
            SpeechErrors.RECOGNIZER_BUSY,
            SpeechErrors.CLIENT,
            SpeechErrors.SERVER_DISCONNECTED,
            SpeechErrors.NETWORK,
            SpeechErrors.NETWORK_TIMEOUT,
            SpeechErrors.AUDIO,
            SpeechErrors.SERVER,
            SpeechErrors.TOO_MANY_REQUESTS,
        )
        for (code in codes) {
            val first = VoiceLoop.afterError(code, failures = 1) as Next.Listen
            val third = VoiceLoop.afterError(code, failures = 3) as Next.Listen
            assertTrue("code $code", first.delayMs >= VoiceLoop.RELISTEN_MS)
            assertTrue("code $code", third.delayMs > first.delayMs)
            assertEquals("code $code", Next.Stop, VoiceLoop.afterError(code, failures = VoiceLoop.MAX_RETRIES + 1))
        }
    }

    @Test
    fun errorsThatRetryingCannotFixStopListening() {
        assertEquals(Next.Stop, VoiceLoop.afterError(SpeechErrors.INSUFFICIENT_PERMISSIONS, failures = 1))
        assertEquals(Next.Stop, VoiceLoop.afterError(SpeechErrors.LANGUAGE_UNAVAILABLE, failures = 1))
        assertEquals(Next.Stop, VoiceLoop.afterError(SpeechErrors.LANGUAGE_NOT_SUPPORTED, failures = 1))
        assertEquals(Next.Stop, VoiceLoop.afterError(99, failures = 1))
    }

    @Test
    fun stopWordsAndTheSilenceBudget() {
        assertTrue(VoiceLoop.isStop("Stop."))
        assertTrue(VoiceLoop.isStop(" para "))
        assertFalse(VoiceLoop.isStop("stop the timer"))
        assertFalse(VoiceLoop.silenceExceeded(sinceMs = 0, nowMs = 99_000))
        assertFalse(VoiceLoop.silenceExceeded(sinceMs = 1_000, nowMs = 30_999))
        assertTrue(VoiceLoop.silenceExceeded(sinceMs = 1_000, nowMs = 31_000))
    }
}
