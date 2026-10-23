package com.haykg.nardi.ui

import com.haykg.nardi.engine.CounterfactualOutcome
import com.haykg.nardi.review.ReviewPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The words on the Review screen read as on iOS (`GameReviewView`). */
class ReviewLabelsTest {
    private fun point(mover: Int, dice: List<Int>, caption: String, blunder: Float? = null,
                      best: Float? = null, played: Float? = null, eval: Float? = 0.5f) =
        ReviewPosition(List(24) { 0 }, 1 - mover.coerceAtLeast(0), mover, dice, true, eval, blunder, best, played,
            listOf(100, 100), caption)

    @Test
    fun theStartAndEachMoveAreCaptioned() {
        assertEquals("Start position", ReviewLabels.move(0, point(-1, listOf(0, 0), "")))
        assertEquals("Move 3: Black 6-5 · 24/18 18/13", ReviewLabels.move(3, point(1, listOf(6, 5), "24/18 18/13")))
    }

    @Test
    fun aBlunderShowsBestVersusPlayed() {
        assertEquals("best +0.42 vs played -0.13",
            ReviewLabels.blunder(point(0, listOf(3, 1), "x", blunder = 0.55f, best = 0.42f, played = -0.13f)))
        assertNull(ReviewLabels.blunder(point(0, listOf(3, 1), "x", blunder = 0.004f, best = 0.1f, played = 0.096f)))
        assertNull(ReviewLabels.blunder(point(0, listOf(3, 1), "x")))
    }

    @Test
    fun evalsAndTheCounterfactualRead() {
        assertEquals("+0.250", ReviewLabels.eval(0.25f))
        assertEquals("-1.000", ReviewLabels.eval(-1f))
        assertEquals("—", ReviewLabels.eval(null))
        assertEquals("Win (mars)", ReviewLabels.counterfactual(CounterfactualOutcome(true, true, true)))
        assertEquals("Loss", ReviewLabels.counterfactual(CounterfactualOutcome(false, false, true)))
        assertEquals("Unresolved", ReviewLabels.counterfactual(CounterfactualOutcome(false, false, false)))
        assertEquals("—", ReviewLabels.counterfactual(null))
        assertEquals("Biggest blunder: move 12 (-0.48)", ReviewLabels.biggestBlunder(12, 0.48f))
    }
}
