package com.haykg.nardi.dev

import com.haykg.nardi.analyzer.PositionEditor
import com.haykg.nardi.game.GameSession
import com.haykg.nardi.history.GameStore
import com.haykg.nardi.history.SavedGame
import com.haykg.nardi.review.ReviewSession
import com.haykg.nardi.ui.PlayConfig
import com.haykg.nardi.ui.Route
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

/**
 * What a dev launch hook may do to the app: the few app actions the debug-only
 * dispatcher (`src/debug/.../DevHooks.apply`) drives. The app implements it; the
 * release build's `DevHooks.apply` ignores it, so no hook code ships in release.
 */
interface DevHost {
    val scope: CoroutineScope
    /** History writes (one at a time, off the main thread). */
    val storeDispatcher: CoroutineDispatcher
    val history: GameStore
    val review: ReviewSession
    val session: GameSession
    val config: PlayConfig

    fun go(route: Route)
    fun openReview(game: SavedGame)
    fun openReviewInAnalyzer(index: Int)
    /** The review's scrubber position on open. */
    fun setReviewStart(index: Int)
    fun edit(change: PositionEditor.() -> PositionEditor)
    fun openAnalyzer()
    fun startAnalysis(dice: IntArray? = null)
    /** The quick tour, opened at [step] (0-based). */
    fun openTour(step: Int)
}
