package com.haykg.nardi.review

import com.haykg.nardi.history.GameStore
import com.haykg.nardi.history.SavedGame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the Review screen shows. */
sealed interface ReviewState {
    data object Idle : ReviewState
    /** [progress] 0..1 while the engine works. */
    data class Computing(val game: SavedGame, val progress: Float) : ReviewState
    data class Ready(val game: SavedGame, val review: CachedReview) : ReviewState
    data class Failed(val game: SavedGame, val message: String) : ReviewState
}

/**
 * The open review (iOS `GameReview`'s caching and lifecycle): a game's cached
 * review shows at once; otherwise [compute] runs on [scope], its progress is
 * published, and the result is cached on the game in [store] (on [io]) before it
 * shows. [close] (leaving the screen) cancels a computation in flight.
 */
class ReviewSession(
    private val store: GameStore,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val compute: suspend (SavedGame, onProgress: (Float) -> Unit) -> CachedReview,
) {
    private val _state = MutableStateFlow<ReviewState>(ReviewState.Idle)
    val state: StateFlow<ReviewState> = _state.asStateFlow()
    private var job: Job? = null

    fun open(game: SavedGame) {
        close()
        val cached = game.review?.takeIf { it.version == GameReviewer.VERSION }
        if (cached != null) {
            _state.value = ReviewState.Ready(game, cached)
            return
        }
        _state.value = ReviewState.Computing(game, 0f)
        job = scope.launch {
            try {
                val review = compute(game) { p -> progress(game, p) }
                withContext(io) { store.setReview(game.id, review) }
                _state.value = ReviewState.Ready(game.copy(review = review), review)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = ReviewState.Failed(game, e.message ?: e.toString())
            }
        }
    }

    /** Progress arrives on engine threads: it only ever replaces this game's Computing state. */
    private fun progress(game: SavedGame, p: Float) {
        while (true) {
            val cur = _state.value
            if (cur !is ReviewState.Computing || cur.game !== game) return
            if (_state.compareAndSet(cur, ReviewState.Computing(game, p))) return
        }
    }

    /** Leave the review: cancels a computation in flight (nothing is cached then). */
    fun close() {
        job?.cancel()
        job = null
        _state.value = ReviewState.Idle
    }
}
