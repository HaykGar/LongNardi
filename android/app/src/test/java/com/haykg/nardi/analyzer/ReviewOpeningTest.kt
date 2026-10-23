package com.haykg.nardi.analyzer

import com.haykg.nardi.review.CachedReview
import com.haykg.nardi.review.ReviewPosition
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Open in Analyzer" from a review position (iOS `GameReviewView.openAnalyzer`). */
class ReviewOpeningTest {
    private fun board(tag: Int) = List(24) { if (it == 0) tag else 0 }
    private fun point(tag: Int, side: Int, mover: Int, dice: List<Int>) =
        ReviewPosition(board(tag), side, mover, dice, true, null, null, null, null, listOf(0, 0), "")

    // Start (White to move), White's 6-5, Black's 4-2, White's 3-1.
    private val review = CachedReview(
        version = 1, reviewSide = 1,
        points = listOf(
            point(10, 0, -1, listOf(0, 0)),
            point(11, 1, 0, listOf(6, 5)),
            point(12, 0, 1, listOf(4, 2)),
            point(13, 1, 0, listOf(3, 1)),
        ),
        biggestBlunder = null, counterfactual = null,
    )

    @Test
    fun opensOnThePositionBeforeTheShownMoveWithTheGamesRollsAndPositionsFromThere() {
        // Showing point 2 (after Black's 4-2): the analyzer opens on point 1, Black to play that 4-2.
        val o = ReviewOpening.of(review, index = 2)
        assertEquals(board(11), o.board.toList())
        assertEquals(1, o.side)
        assertEquals("the eval is the reviewed side's", 1, o.anchor)
        assertEquals(listOf(listOf(4, 2), listOf(3, 1)), o.gameDice.map { it.toList() })
        assertEquals(listOf(board(11), board(12), board(13)), o.gameBoards.map { it.toList() })
    }

    @Test
    fun theStartPositionOpensOnItself() {
        val o = ReviewOpening.of(review, index = 0)
        assertEquals(board(10), o.board.toList())
        assertEquals(0, o.side)
        assertEquals(3, o.gameDice.size)
        assertEquals(listOf(6, 5), o.gameDice[0].toList())
        assertEquals(4, o.gameBoards.size)
    }
}
