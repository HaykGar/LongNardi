package com.haykg.nardi.engine

import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Game-review JNI smoke test against the shared golden fixtures: the wrapper hands
 * back the C API's review unchanged (evals, blunders, pips, captions, biggest
 * blunder, game line) and its cancel works from another thread. The review logic
 * itself is tested natively (test_golden_native.cpp).
 */
class GameReviewJvmTest {
    @Serializable
    private data class Golden(
        val name: String,
        val adr0002: String,
        val review_side: String,
        val eval_tolerance: Double,
        val turns: List<Turn>,
        val points: List<Point>,
        val biggest_blunder: Biggest? = null,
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
    }

    private val goldenDir = File(System.getProperty("nardi.fixtures") ?: error("-Dnardi.fixtures not set"), "golden")
    private val modelsDir = File(System.getProperty("nardi.models") ?: error("-Dnardi.models not set"))
    private val json = Json { ignoreUnknownKeys = true }

    private fun fixtures(): List<Golden> =
        goldenDir.listFiles { f -> f.extension == "json" }.orEmpty().sorted()
            .map { json.decodeFromString(Golden.serializer(), it.readText()) }

    private fun same(a: Float?, b: Double?, tol: Double) =
        if (a == null || b == null) a == null && b == null else abs(a - b) <= tol

    private suspend fun engines(): Pair<NardiEngine, NardiEngine> {
        val sel = NardiEngine()
        val disp = NardiEngine()
        assertTrue(sel.loadModel(File(modelsDir, "vzg0.nardiw").path))
        assertTrue(disp.loadModel(File(modelsDir, "res2.nardiw").path))
        return sel to disp
    }

    @Test
    fun goldenReviewsReadBackUnchanged() = runBlocking {
        val (sel, disp) = engines()
        sel.use { disp.use {
            val all = fixtures()
            assertTrue("golden fixtures in $goldenDir", all.isNotEmpty())
            for (g in all) {
                val side = if (g.review_side == "black") 1 else 0
                assertTrue(g.name, sel.reviewBegin(side))
                for (t in g.turns) {
                    assertTrue(sel.reviewAddTurn(t.pre.toIntArray(), if (t.side == "black") 1 else 0,
                                                 t.d[0], t.d[1], t.post.toIntArray(), t.m.isNotEmpty()))
                }
                assertFalse(sel.reviewReady())
                assertEquals(g.name, 1, sel.reviewCompute(disp))
                assertTrue(sel.reviewReady())
                assertEquals(1f, sel.reviewProgress())
                assertEquals(g.name, g.points.size, sel.reviewPointCount())
                g.points.forEachIndexed { i, e ->
                    val v = sel.reviewValues(i)
                    val tol = g.eval_tolerance
                    assertTrue("${g.name} $i values",
                        same(v.eval, e.eval, tol) && same(v.blunder, e.blunder, tol) &&
                            same(v.best, e.best, tol) && same(v.played, e.played, tol))
                    assertEquals("${g.name} $i caption", e.caption, sel.reviewCaption(i))
                    assertArrayEquals("${g.name} $i pips", e.pips.toIntArray(), sel.reviewPips(i))
                    val p = sel.reviewPoint(i)
                    val t = g.turns[if (i == 0) 0 else i - 1]
                    assertArrayEquals("${g.name} $i board", (if (i == 0) t.pre else t.post).toIntArray(), p.board)
                    assertEquals("${g.name} $i mover", if (i == 0) -1 else if (t.side == "black") 1 else 0, p.mover)
                }
                val bb = sel.reviewBiggestBlunder()
                assertEquals(g.name, g.biggest_blunder?.point, bb?.point)
                assertTrue(g.name, same(bb?.delta, g.biggest_blunder?.delta, g.eval_tolerance))
                val k = g.turns.size / 2
                val dice = sel.reviewDiceFrom(k)
                assertEquals(g.turns.size - k, dice.size)
                assertArrayEquals(g.turns[k].d.toIntArray(), dice[0])
                val boards = sel.reviewBoardsFrom(k)
                assertEquals(g.points.size - k, boards.size)
                assertArrayEquals(g.turns[k].pre.toIntArray(), boards[0])
                assertArrayEquals(g.turns.last().post.toIntArray(), boards.last())
                val t1 = g.turns.first { it.m.isNotEmpty() }
                assertEquals(g.points[g.turns.indexOf(t1) + 1].caption,
                    NardiEngine.moveCaption(t1.pre.toIntArray(), t1.post.toIntArray(), if (t1.side == "black") 1 else 0))
            }
        } }
    }

    @Test
    fun reviewFromRecordStepsAndCancels() = runBlocking {
        val (sel, disp) = engines()
        val g = fixtures().first()
        val side = if (g.review_side == "black") 1 else 0
        NardiEngine().use { game -> sel.use { disp.use {
            assertTrue(game.recordRebuild(g.adr0002, firstSide = 0))
            assertTrue(sel.reviewFromRecord(game, side))
            assertEquals(g.points.size, sel.reviewPointCount())
            assertEquals(g.points.size - 1, sel.reviewStep(disp))
            assertTrue(sel.reviewProgress() > 0f)

            // Cancel from this thread while the compute runs on the engine's.
            val run = async(Dispatchers.Default) { sel.reviewCompute(disp) }
            while (sel.reviewProgress() < 0.2f) Thread.yield()
            sel.reviewCancel()
            assertEquals(0, run.await())
            assertFalse(sel.reviewReady())
            assertNull(sel.reviewBiggestBlunderOrNullIfUnready())
        } } }
    }

    private suspend fun NardiEngine.reviewBiggestBlunderOrNullIfUnready(): ReviewBlunder? =
        try { reviewBiggestBlunder() } catch (e: NardiException) { null }
}
