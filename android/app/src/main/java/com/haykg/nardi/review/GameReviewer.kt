package com.haykg.nardi.review

import com.haykg.nardi.engine.CounterfactualOutcome
import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.engine.NardiException
import com.haykg.nardi.engine.ReviewBlunder
import com.haykg.nardi.history.SavedGame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * One position of a review, as the screen shows it: point 0 is the start, point i
 * the position after turn i-1. Every value is the engine's (`nardi_review_*`),
 * copied so a cached review needs no engine at all.
 */
@Serializable
data class ReviewPosition(
    /** 24 cells, row-major, +white / -black. */
    val board: List<Int>,
    /** 0 white, 1 black. */
    val sideToMove: Int,
    /** The side that played the turn into this point; -1 at the start. */
    val mover: Int,
    /** That turn's roll, larger first; [0, 0] at the start. */
    val dice: List<Int>,
    val moved: Boolean,
    /** Expected score in [-2, +2], from the reviewed side's view (res2). */
    val eval: Float?,
    /** Best minus played (vzg0), only on the reviewed side's non-forced turns. */
    val blunder: Float?,
    val best: Float?,
    val played: Float?,
    /** [white, black]. */
    val pips: List<Int>,
    /** The move text, in the mover's point numbers. */
    val caption: String,
)

/**
 * A computed review (iOS `CachedReview`), kept with its [SavedGame] so reopening
 * the game is instant. [version] changes invalidate old caches (e.g. retrained nets).
 */
@Serializable
data class CachedReview(
    val version: Int,
    /** 0 white, 1 black. */
    val reviewSide: Int,
    val points: List<ReviewPosition>,
    /** The reviewed side's largest blunder, or null when no turn lost anything. */
    val biggestBlunder: ReviewBlunder?,
    /** "Computer in your seat"; null when the rollout produced no outcome. */
    val counterfactual: CounterfactualOutcome?,
) {
    /** Pips each colour rolled over the game (a double counts four times), as on iOS. */
    fun diceTotal(black: Boolean): Int = points.sumOf { p ->
        if (p.mover != (if (black) 1 else 0)) 0
        else if (p.dice[0] == p.dice[1]) p.dice[0] * 4 else p.dice[0] + p.dice[1]
    }
}

/** Paths of the two nets a review needs: vzg0 ranks moves, res2 draws the eval graph. */
data class ReviewModels(val vzg0: String, val res2: String)

/** The colour whose play is reviewed: the player vs a bot; White (seat 1) in pass & play. */
val SavedGame.reviewSide: Int get() = if (humanIsWhite) 0 else 1

/**
 * Computes a saved game's review on the shared engine (ADR-0004): the per-position
 * pass (`nardi_review_*`) and the counterfactual rollout (`nardi_cf_*`) run side by
 * side, each on its own engines, and the result is copied out. Cancelling the
 * calling coroutine stops both between steps; the engines are always closed.
 */
object GameReviewer {
    /** Bump to invalidate every cached review. */
    const val VERSION = 1

    /**
     * [onProgress] gets 0..1 (the mean of both halves), from engine threads, and 1
     * once done. Throws [NardiException] if the record or a model can't be loaded.
     *
     * [pending]: the rollout the game ran while it was played. When it
     * [covers][CounterfactualRunner.covers] this game, its answer is taken instead of
     * running the rollout again (usually it is ready by the time Review opens).
     */
    suspend fun compute(
        game: SavedGame,
        models: ReviewModels,
        pending: CounterfactualRunner? = null,
        onProgress: (Float) -> Unit = {},
    ): CachedReview {
        val side = game.reviewSide
        val live = pending?.takeIf { it.covers(game.turnCount, side) }
        val sel = NardiEngine()
        val disp = NardiEngine()
        // Rebuilds the record for the review; also runs the rollout unless the live one covers it.
        val cf = NardiEngine()
        try {
            if (!sel.loadModel(models.vzg0) || !disp.loadModel(models.res2) ||
                (live == null && !cf.loadModel(models.vzg0))) {
                throw NardiException("review: model failed to load")
            }
            if (!cf.recordRebuild(game.turns, game.firstSide)) throw NardiException("review: " + cf.lastError())
            val turns = List(cf.recordCount()) { cf.recordTurn(it) }
            if (!sel.reviewFromRecord(cf, side)) throw NardiException("review: " + sel.lastError())

            // Each half's 0..1, written from its own engine's coroutine.
            val halves = FloatArray(2)
            val report = { i: Int, v: Float -> onProgress(synchronized(halves) { halves[i] = v; (halves[0] + halves[1]) / 2 }) }
            return coroutineScope {
                val rollout = if (live != null) async {
                    val poll = launch { while (true) { report(1, live.progress); delay(100) } }
                    live.result().also { poll.cancel(); report(1, 1f) }
                } else async {
                    cf.cfStart(side)
                    for (t in turns) cf.cfFeed(t)
                    cf.cfClose()
                    var step = NardiEngine.CF_STEPPED
                    while (step == NardiEngine.CF_STEPPED) {
                        step = cf.cfStep()
                        report(1, cf.cfProgress())
                    }
                    if (step < 0) throw NardiException("counterfactual: " + cf.lastError())
                    report(1, 1f)
                    cf.cfResult()
                }
                val n = sel.reviewPointCount()
                while (sel.reviewStep(disp).also { if (it < 0) throw NardiException("review: " + sel.lastError()) } > 0) {
                    report(0, sel.reviewProgress())
                }
                report(0, 1f)
                val points = List(n) { i ->
                    val p = sel.reviewPoint(i)
                    val v = sel.reviewValues(i)
                    ReviewPosition(
                        board = p.board.toList(), sideToMove = p.sideToMove, mover = p.mover, dice = p.dice.toList(),
                        moved = p.moved, eval = v.eval, blunder = v.blunder, best = v.best, played = v.played,
                        pips = sel.reviewPips(i).toList(), caption = sel.reviewCaption(i),
                    )
                }
                val biggest = sel.reviewBiggestBlunder()
                val outcome = rollout.await()
                onProgress(1f)
                CachedReview(VERSION, side, points, biggest, outcome)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                sel.reviewCancel()
                sel.close()
                disp.close()
                cf.close()
            }
        }
    }
}
