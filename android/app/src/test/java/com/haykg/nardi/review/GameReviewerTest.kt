package com.haykg.nardi.review

import com.haykg.nardi.engine.CounterfactualOutcome
import com.haykg.nardi.history.SavedGame
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The Android review of a saved game ([GameReviewer]) shows the engine's numbers:
 * for each golden fixture, built from the saved ADR-0002 turns alone, every point's
 * board, mover, dice, eval, blunder / best / played, pips and caption, the biggest
 * blunder and the counterfactual are the fixture's (which iOS computes too).
 */
class GameReviewerTest {
    @get:Rule
    val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(300)

    @Serializable
    private data class Golden(
        val name: String,
        val adr0002: String,
        val review_side: String,
        val winner: String,
        val mars: Boolean,
        val eval_tolerance: Double,
        val turns: List<Turn>,
        val points: List<Point>,
        val biggest_blunder: Biggest? = null,
        val counterfactual: Cf,
    ) {
        @Serializable
        data class Turn(val side: String, val d: List<Int>, val m: List<List<Int>>, val pre: List<Int>, val post: List<Int>)

        @Serializable
        data class Point(
            val eval: Double?, val blunder: Double?, val best: Double?, val played: Double?,
            val pips: List<Int>, val caption: String,
        )

        @Serializable
        data class Biggest(val point: Int, val delta: Double)

        @Serializable
        data class Cf(val reviewed_won: Boolean, val mars: Boolean, val finished: Boolean)
    }

    private val goldenDir = File(System.getProperty("nardi.fixtures") ?: error("-Dnardi.fixtures not set"), "golden")
    private val modelsDir = File(System.getProperty("nardi.models") ?: error("-Dnardi.models not set"))
    private val models = ReviewModels(File(modelsDir, "vzg0.nardiw").path, File(modelsDir, "res2.nardiw").path)
    private val json = Json { ignoreUnknownKeys = true }

    private fun fixtures(): List<Golden> =
        goldenDir.listFiles { f -> f.extension == "json" }.orEmpty().sorted()
            .map { json.decodeFromString(Golden.serializer(), it.readText()) }

    private fun Golden.saved() = SavedGame(
        id = name, dateMillis = 0, opponent = null, humanIsWhite = review_side == "white", firstSide = 0,
        winnerWhite = winner == "white", mars = mars, turnCount = turns.size, turns = adr0002,
    )

    private fun same(a: Float?, b: Double?, tol: Double) =
        if (a == null || b == null) a == null && b == null else abs(a - b) <= tol

    @Test
    fun aSavedGamesReviewShowsTheGoldenNumbers() = runBlocking {
        val all = fixtures()
        assertTrue("golden fixtures in $goldenDir", all.isNotEmpty())
        for (g in all) {
            val progress = mutableListOf<Float>()
            val r = GameReviewer.compute(g.saved(), models) { synchronized(progress) { progress += it } }
            val tol = g.eval_tolerance
            assertEquals(g.name, GameReviewer.VERSION, r.version)
            assertEquals(g.name, if (g.review_side == "black") 1 else 0, r.reviewSide)
            assertEquals(g.name, g.points.size, r.points.size)
            g.points.forEachIndexed { i, e ->
                val p = r.points[i]
                assertTrue("${g.name} $i values $p",
                    same(p.eval, e.eval, tol) && same(p.blunder, e.blunder, tol) &&
                        same(p.best, e.best, tol) && same(p.played, e.played, tol))
                assertEquals("${g.name} $i caption", e.caption, p.caption)
                assertEquals("${g.name} $i pips", e.pips, p.pips)
                val t = g.turns[if (i == 0) 0 else i - 1]
                assertEquals("${g.name} $i board", if (i == 0) t.pre else t.post, p.board)
                assertEquals("${g.name} $i mover", if (i == 0) -1 else if (t.side == "black") 1 else 0, p.mover)
                assertEquals("${g.name} $i dice", if (i == 0) listOf(0, 0) else t.d, p.dice)
            }
            assertEquals(g.name, g.biggest_blunder?.point, r.biggestBlunder?.point)
            assertTrue(g.name, same(r.biggestBlunder?.delta, g.biggest_blunder?.delta, tol))
            assertEquals(g.name, CounterfactualOutcome(g.counterfactual.reviewed_won, g.counterfactual.mars,
                g.counterfactual.finished), r.counterfactual)
            assertTrue("${g.name} progress reported", progress.isNotEmpty() && progress.last() == 1f)
        }
    }

    @Test
    fun aReviewTakesTheRolloutRunDuringTheGameAndIgnoresAnotherGames() = runBlocking {
        val g = fixtures().first()
        val side = if (g.review_side == "black") 1 else 0
        val want = CounterfactualOutcome(g.counterfactual.reviewed_won, g.counterfactual.mars, g.counterfactual.finished)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)
        try {
            fun runner(turns: List<Golden.Turn>) = CounterfactualRunner(side, { models.vzg0 }, scope).apply {
                for (t in turns) feed(com.haykg.nardi.engine.RecordTurn(t.pre.toIntArray(),
                    if (t.side == "black") 1 else 0, t.d.toIntArray(), t.post.toIntArray(), IntArray(0)))
                close()
            }
            val live = runner(g.turns)
            val progress = mutableListOf<Float>()
            val r = GameReviewer.compute(g.saved(), models, live) { synchronized(progress) { progress += it } }
            assertEquals(want, r.counterfactual)
            assertEquals(want, live.result())
            assertTrue("progress reported", progress.last() == 1f)
            assertEquals(g.points.size, r.points.size)
            // A rollout of a different game (here: fewer turns) doesn't cover this one: the review runs its own.
            val stale = runner(g.turns.dropLast(1))
            assertEquals(want, GameReviewer.compute(g.saved(), models, pending = stale).counterfactual)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellingAReviewStopsItPromptly() = runBlocking {
        val g = fixtures().first()
        var seen = 0f
        val run = async(Dispatchers.Default, start = CoroutineStart.DEFAULT) {
            GameReviewer.compute(g.saved(), models) { seen = it }
        }
        withTimeout(60_000) { while (seen < 0.05f) kotlinx.coroutines.delay(5) }
        val t0 = System.nanoTime()
        run.cancel()
        withTimeout(5_000) { run.join() }
        assertTrue("cancelled", run.isCancelled)
        assertTrue("stopped promptly", (System.nanoTime() - t0) / 1_000_000 < 5_000)
    }
}
