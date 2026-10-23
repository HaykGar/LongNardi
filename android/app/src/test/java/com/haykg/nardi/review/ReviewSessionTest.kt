package com.haykg.nardi.review

import com.haykg.nardi.engine.CounterfactualOutcome
import com.haykg.nardi.history.GameStore
import com.haykg.nardi.history.SavedGame
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Opening a review ([ReviewSession]): progress while it computes, the result is
 * cached with the saved game (so reopening, even after a restart, shows it at once
 * without computing), and leaving cancels the computation and caches nothing.
 */
class ReviewSessionTest {
    private val dir: File = Files.createTempDirectory("review").toFile()
    private val file = File(dir, "games.json")
    private val ui = Executors.newSingleThreadExecutor { Thread(it, "test-ui") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + ui)

    @After
    fun tearDown() {
        scope.cancel()
        ui.close()
        dir.deleteRecursively()
    }

    private val game = SavedGame(
        id = "g1", dateMillis = 1, opponent = "EASY", humanIsWhite = false, firstSide = 0,
        winnerWhite = true, mars = false, turnCount = 1, turns = "[]",
    )

    private val review = CachedReview(
        version = GameReviewer.VERSION, reviewSide = 1,
        points = listOf(ReviewPosition(List(24) { 0 }, 0, -1, listOf(0, 0), false, 0.25f, null, null, null,
            listOf(167, 167), "")),
        biggestBlunder = null, counterfactual = CounterfactualOutcome(reviewedWon = false, mars = false, finished = true),
    )

    @Test
    fun aComputedReviewIsCachedAndReopensWithoutComputing() = runBlocking {
        val store = GameStore.open(file).apply { add(game) }
        var computed = 0
        val release = CompletableDeferred<Unit>()
        val session = ReviewSession(store, scope) { g, progress ->
            computed++
            assertEquals("g1", g.id)
            progress(0.4f)
            release.await()
            review
        }
        session.open(game)
        val computing = withTimeout(5_000) { session.state.first { it is ReviewState.Computing && it.progress == 0.4f } }
        assertEquals("g1", (computing as ReviewState.Computing).game.id)
        release.complete(Unit)
        val ready = withTimeout(5_000) { session.state.first { it is ReviewState.Ready } } as ReviewState.Ready
        assertEquals(review, ready.review)
        session.close()
        assertEquals(ReviewState.Idle, session.state.value)

        // After a restart the store holds the review; opening it is instant.
        val reopened = GameStore.open(file)
        assertEquals(review, reopened.games.value.single().review)
        val again = ReviewSession(reopened, scope) { _, _ -> computed++; review }
        again.open(reopened.games.value.single())
        assertEquals(ReviewState.Ready(reopened.games.value.single(), review), again.state.value)
        assertEquals(1, computed)
    }

    @Test
    fun aCacheFromAnOlderVersionIsRecomputed() = runBlocking {
        val stale = game.copy(review = review.copy(version = GameReviewer.VERSION - 1))
        val store = GameStore.open(file).apply { add(stale) }
        var computed = 0
        val session = ReviewSession(store, scope) { _, _ -> computed++; review }
        session.open(stale)
        withTimeout(5_000) { session.state.first { it is ReviewState.Ready } }
        assertEquals(1, computed)
        assertEquals(review, store.games.value.single().review)
    }

    @Test
    fun leavingCancelsTheComputationAndCachesNothing() = runBlocking {
        val store = GameStore.open(file).apply { add(game) }
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val session = ReviewSession(store, scope) { _, _ ->
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        session.open(game)
        withTimeout(5_000) { started.await() }
        session.close()
        withTimeout(5_000) { cancelled.await() }
        assertEquals(ReviewState.Idle, session.state.value)
        assertNull(store.games.value.single().review)
    }

    @Test
    fun aFailedComputationIsReported() = runBlocking {
        val store = GameStore.open(file).apply { add(game) }
        val session = ReviewSession(store, scope) { _, _ -> throw IllegalStateException("no model") }
        session.open(game)
        val s = withTimeout(5_000) { session.state.first { it is ReviewState.Failed } }
        assertTrue(s is ReviewState.Failed)
        assertNull(store.games.value.single().review)
    }
}
