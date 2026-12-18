package dev.skyfall

import dev.skyfall.core.AndySelect
import dev.skyfall.core.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndyScoreValidationTest {
    private val targets = listOf(AndySelect.Candidate("tap", id = 2), AndySelect.Candidate("handoff"))

    @Test
    fun projectionKeepsLiveControlsWithoutRenumberingOrHidingCompetitors() {
        val feed = (1..150).map {
            UiNode(it, "TextView", "Item $it", "", clickable = false, editable = false, scrollable = false)
        }
        val controls = listOf(
            feed.last().copy(id = 151, clickable = true),
            feed.last().copy(id = 152, editable = true),
            feed.last().copy(id = 153, scrollable = true),
        )
        val disabled = controls.first().copy(id = 154, enabled = false)
        val selected = AndySelect.modelNodes(feed + controls + disabled)
        assertEquals(40, selected.size)
        assertEquals(controls, selected.takeLast(controls.size))
        assertTrue(AndySelect.modelNodes(feed.map { it.copy(clickable = true) }).isEmpty())
    }

    @Test
    fun neverActsOnAnIncompleteOrNonFiniteScoreSet() {
        val invalid = listOf(
            doubleArrayOf(),
            doubleArrayOf(-0.2),
            doubleArrayOf(-0.2, Double.NaN),
            doubleArrayOf(Double.POSITIVE_INFINITY, -0.5),
            doubleArrayOf(-0.2, Double.NEGATIVE_INFINITY),
            doubleArrayOf(-0.2, -1e30), // Sentinel returned by the old native scorer.
        )
        for (scores in invalid) {
            val pick = AndySelect.decide(scores, targets)
            assertFalse(pick.acted)
            assertEquals(null, pick.candidate)
            assertEquals(0.0, pick.confidence, 0.0)
        }
    }

    @Test
    fun invalidCalibrationCannotEnableATap() {
        val scores = doubleArrayOf(-0.1, -3.0)
        assertFalse(AndySelect.decide(scores, targets, temperature = 0.0).acted)
        assertFalse(AndySelect.decide(scores, targets, tau = -0.5).acted)
    }
}
