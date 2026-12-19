package dev.skyfall

import dev.skyfall.core.CancelWindow
import dev.skyfall.core.CancelWindow.Phase
import org.junit.Assert.assertEquals
import org.junit.Test

class CancelWindowTest {
    private val window = CancelWindow(voiceCommand = true)

    @Test fun typedCommandRunsAfterExactlyFiveSeconds() {
        val window = CancelWindow(voiceCommand = false)
        assertEquals(Phase.COUNTING, window.tick(50, true, false))
        assertEquals(5, window.secondsLeft)
        assertEquals(Phase.COUNTING, window.tick(5_049, true, false))
        assertEquals(1, window.secondsLeft)
        assertEquals(Phase.RUN, window.tick(5_050, true, false))
    }

    @Test fun openingAndRestartingTheMicDoNotSpendTheWindow() {
        assertEquals(Phase.PREPARING, window.tick(0, false, false))
        assertEquals(Phase.COUNTING, window.tick(500, true, false))
        window.tick(2_500, true, false)
        assertEquals(Phase.PREPARING, window.tick(2_600, false, false))
        assertEquals(3, window.secondsLeft)
        window.tick(2_900, true, false)
        assertEquals(Phase.COUNTING, window.tick(5_899, true, false))
        assertEquals(Phase.RESOLVING, window.tick(5_900, true, false))
        assertEquals(Phase.RUN, window.tick(6_200, true, false))
    }

    @Test fun noWorkingMicCancelsInsteadOfRunning() {
        window.tick(0, false, false)
        assertEquals(Phase.PREPARING, window.tick(2_999, false, false))
        assertEquals(Phase.ABORT, window.tick(3_000, false, false))
    }

    @Test fun undecodedSpeechAtExpiryHoldsThenAborts() {
        window.tick(0, true, false)
        assertEquals(Phase.COUNTING, window.tick(4_999, true, true))
        assertEquals(Phase.RESOLVING, window.tick(5_000, true, true))
        assertEquals(Phase.RESOLVING, window.tick(6_999, true, true))
        assertEquals(Phase.ABORT, window.tick(7_000, true, true))
    }

    @Test fun unrelatedSpeechCannotShortenTheWindow() {
        window.tick(0, true, false)
        assertEquals(Phase.COUNTING, window.tick(2_000, true, true))
        assertEquals(Phase.COUNTING, window.tick(2_100, true, false))
        assertEquals(Phase.RESOLVING, window.tick(5_000, true, true))
        assertEquals(Phase.RUN, window.tick(5_310, true, false))
    }

    @Test fun delayedSpeechOnsetKeepsTheActionOnHold() {
        window.tick(0, true, false)
        assertEquals(Phase.RESOLVING, window.tick(5_000, true, false))
        assertEquals(Phase.RESOLVING, window.tick(5_150, true, true))
        assertEquals(Phase.RESOLVING, window.tick(5_301, true, true))
        assertEquals(Phase.ABORT, window.tick(7_000, true, true))
    }

    @Test fun quietRestartAtExpiryWaitsForReadyAndDoesNotResetGrace() {
        window.tick(0, true, false)
        assertEquals(Phase.RESOLVING, window.tick(5_000, true, false))
        assertEquals(Phase.PREPARING, window.tick(5_050, false, false))
        assertEquals(Phase.PREPARING, window.tick(5_350, false, false))
        assertEquals(Phase.RUN, window.tick(5_450, true, false))
    }

    @Test fun quietVoiceCommandUsesOneShortGracePeriod() {
        window.tick(0, true, false)
        assertEquals(Phase.RESOLVING, window.tick(5_000, true, false))
        assertEquals(Phase.RESOLVING, window.tick(5_299, true, false))
        assertEquals(Phase.RUN, window.tick(5_300, true, false))
    }
}
