package com.haykg.nardi.review

import com.haykg.nardi.engine.CounterfactualOutcome
import com.haykg.nardi.engine.RecordTurn
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live "computer in your seat" rollout (iOS `CounterfactualRunner`): fed one
 * turn at a time while a game is played and closed at its end, it reaches the same
 * outcome as feeding the finished game at once (the golden fixtures' outcome), so
 * Review can take its answer instead of running the rollout again.
 */
class CounterfactualRunnerTest {
    @get:org.junit.Rule
    val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(120)

    @Serializable
    private data class Golden(val name: String, val review_side: String, val turns: List<Turn>, val counterfactual: Cf) {
        @Serializable
        data class Turn(val side: String, val d: List<Int>, val pre: List<Int>, val post: List<Int>)

        @Serializable
        data class Cf(val reviewed_won: Boolean, val mars: Boolean, val finished: Boolean)
    }

    private val goldenDir = File(System.getProperty("nardi.fixtures") ?: error("-Dnardi.fixtures not set"), "golden")
    private val vzg0 = File(System.getProperty("nardi.models") ?: error("-Dnardi.models not set"), "vzg0.nardiw").path
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private fun fixtures() = goldenDir.listFiles { f -> f.extension == "json" }.orEmpty().sorted()
        .map { json.decodeFromString(Golden.serializer(), it.readText()) }

    private fun Golden.Turn.record() = RecordTurn(pre.toIntArray(), if (side == "black") 1 else 0,
        d.toIntArray(), post.toIntArray(), IntArray(0))

    private fun Golden.side() = if (review_side == "black") 1 else 0

    @Test
    fun turnsFedAsTheGameIsPlayedReachTheFinishedGamesOutcome() = runBlocking {
        val all = fixtures()
        assertTrue("golden fixtures in $goldenDir", all.isNotEmpty())
        for (g in all) {
            val runner = CounterfactualRunner(g.side(), { vzg0 }, scope)
            for (t in g.turns) runner.feed(t.record())
            assertFalse("${g.name}: not final before close", runner.covers(g.turns.size, g.side()))
            runner.close()
            assertTrue(g.name, runner.covers(g.turns.size, g.side()))
            assertFalse("${g.name}: another game's turn count", runner.covers(g.turns.size + 1, g.side()))
            assertFalse("${g.name}: the other side", runner.covers(g.turns.size, 1 - g.side()))
            val want = g.counterfactual
            assertEquals(g.name, CounterfactualOutcome(want.reviewed_won, want.mars, want.finished),
                withTimeout(60_000) { runner.result() })
            assertEquals(g.name, 1f, runner.progress)
        }
    }

    @Test
    fun anAbandonedGameHasNoOutcomeAndCoversNothing() = runBlocking {
        val g = fixtures().first()
        val runner = CounterfactualRunner(g.side(), { vzg0 }, scope)
        g.turns.take(6).forEach { runner.feed(it.record()) }
        runner.cancel()
        runner.close() // ignored after cancel
        assertNull(withTimeout(30_000) { runner.result() })
        assertFalse(runner.covers(6, g.side()))
    }

    @Test
    fun withoutAModelThereIsNoOutcome() = runBlocking {
        val runner = CounterfactualRunner(0, { null }, scope)
        runner.close()
        assertNull(withTimeout(30_000) { runner.result() })
    }
}
