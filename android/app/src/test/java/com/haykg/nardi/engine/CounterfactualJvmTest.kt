package com.haykg.nardi.engine

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Counterfactual JNI smoke test against the shared golden fixtures: fed a game's
 * turns on a vzg0 engine and closed, the wrapper hands back the C API's outcome
 * (= the fixture's) unchanged. The rollout itself is tested natively
 * (test_golden_native.cpp).
 */
class CounterfactualJvmTest {
    @Serializable
    private data class Golden(
        val name: String,
        val review_side: String,
        val turns: List<Turn>,
        val counterfactual: Outcome,
    ) {
        @Serializable
        data class Turn(val side: String, val d: List<Int>, val pre: List<Int>, val post: List<Int>)

        @Serializable
        data class Outcome(val reviewed_won: Boolean, val mars: Boolean, val finished: Boolean)
    }

    private val goldenDir = File(System.getProperty("nardi.fixtures") ?: error("-Dnardi.fixtures not set"), "golden")
    private val vzg0 = File(System.getProperty("nardi.models") ?: error("-Dnardi.models not set"), "vzg0.nardiw")
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun goldenGamesReachTheFixtureOutcome() = runBlocking {
        val files = goldenDir.listFiles { f -> f.extension == "json" }.orEmpty()
        assertTrue("golden fixtures in $goldenDir", files.isNotEmpty())
        NardiEngine().use { engine ->
            assertTrue(engine.loadModel(vzg0.path))
            for (file in files) {
                val g = json.decodeFromString(Golden.serializer(), file.readText())
                assertTrue(engine.cfStart(reviewSide = if (g.review_side == "black") 1 else 0))
                assertEquals(g.name, NardiEngine.CF_NEEDS_TURN, engine.cfRun())
                for (t in g.turns) {
                    assertTrue(engine.cfFeed(t.pre.toIntArray(), if (t.side == "black") 1 else 0, t.d[0], t.d[1], t.post.toIntArray()))
                }
                assertEquals(g.name, g.turns.size, engine.cfTurnCount())
                assertFalse(g.name, engine.cfDone())
                assertTrue(engine.cfClose())
                assertEquals(g.name, NardiEngine.CF_DONE, engine.cfRun())
                assertTrue(g.name, engine.cfDone())
                assertTrue(g.name, engine.cfTurnsPlayed() > 0)
                assertEquals(g.name, 1f, engine.cfProgress())
                val want = g.counterfactual
                assertEquals(g.name, CounterfactualOutcome(want.reviewed_won, want.mars, want.finished), engine.cfResult())
            }
        }
    }

    @Test
    fun abandonedGameHasNoOutcome() = runBlocking {
        NardiEngine().use { engine ->
            assertTrue(engine.cfStart(reviewSide = 0))
            assertTrue(engine.cfCancel())
            assertEquals(NardiEngine.CF_DONE, engine.cfStep())
            assertNull(engine.cfResult())
            assertFalse(engine.cfFeed(IntArray(24), 0, 6, 5, IntArray(24)))
            assertTrue(engine.lastError().isNotEmpty())
        }
    }
}
