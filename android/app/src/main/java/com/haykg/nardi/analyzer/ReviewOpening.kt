package com.haykg.nardi.analyzer

import com.haykg.nardi.review.CachedReview

/**
 * Where "Open in Analyzer" lands from a review (iOS `GameReviewView.openAnalyzer`):
 * the position BEFORE the move shown at the scrubber, so that move can be tried
 * differently, with [side] to move and the eval pinned to the reviewed side
 * ([anchor]). [gameDice] are the game's rolls from there and [gameBoards] its
 * positions from there (dice[k] leads from boards[k] to boards[k+1]), the script
 * the "Dice from game" toggle follows.
 */
class ReviewOpening(
    val board: IntArray,
    val side: Int,
    val anchor: Int,
    val gameDice: List<IntArray>,
    val gameBoards: List<IntArray>,
    /** The review position this was opened from. */
    val reviewIndex: Int,
) {
    companion object {
        fun of(review: CachedReview, index: Int): ReviewOpening {
            val pts = review.points
            val i = (index - 1).coerceIn(0, maxOf(0, pts.size - 1))
            val from = pts.subList(i, pts.size)
            return ReviewOpening(
                board = from.first().board.toIntArray(),
                side = from.first().sideToMove,
                anchor = review.reviewSide,
                // A point's dice are the roll that led INTO it, so point k+1 holds the roll out of point k.
                gameDice = from.drop(1).map { it.dice.toIntArray() },
                gameBoards = from.map { it.board.toIntArray() },
                reviewIndex = index,
            )
        }
    }
}
