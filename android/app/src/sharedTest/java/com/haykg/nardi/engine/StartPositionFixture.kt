package com.haykg.nardi.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals

/**
 * shared/fixtures/start_position.json: what the plain-C API reports for the
 * starting position (the native C-API test checks the same file). Used by the
 * JVM smoke test (host-built libnardi) and the instrumented one (on device).
 */
@Serializable
data class StartPositionFixture(
    val board: List<Int>,
    val side_to_move: Int,
    val pip_counts: List<Int>,
    val rolls: List<Roll>,
) {
    @Serializable
    data class Roll(
        val side: Int,
        val dice: List<Int>,
        val starts_mask: List<Int>,
        val option_boards: List<List<Int>>,
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun parse(text: String): StartPositionFixture = json.decodeFromString(serializer(), text)
    }
}

/** Asserts the engine, through JNI and [NardiEngine], reports the fixture's values. */
suspend fun assertEngineMatches(engine: NardiEngine, fx: StartPositionFixture) {
    engine.reset()
    assertArrayEquals("start board", fx.board.toIntArray(), engine.board())
    assertEquals("side to move", fx.side_to_move, engine.currentPlayer())
    assertArrayEquals("pip counts", fx.pip_counts.toIntArray(), engine.pipCounts())

    for (roll in fx.rolls) {
        val label = "roll ${roll.dice} side ${roll.side}"
        assertEquals("$label set_position", true, engine.setPosition(fx.board.toIntArray(), roll.side))
        assertEquals("$label option count", roll.option_boards.size, engine.setDice(roll.dice[0], roll.dice[1]))
        assertArrayEquals("$label dice", roll.dice.toIntArray(), engine.dice())
        assertEquals("$label starts mask die 0", roll.starts_mask[0], engine.startsMask(0))
        assertEquals("$label starts mask die 1", roll.starts_mask[1], engine.startsMask(1))
        roll.option_boards.forEachIndexed { i, expected ->
            assertArrayEquals("$label option $i", expected.toIntArray(), engine.optionBoard(i))
        }
    }
}
