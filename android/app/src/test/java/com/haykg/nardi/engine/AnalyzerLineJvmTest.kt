package com.haykg.nardi.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JNI smoke test of the analyzer line (nardi_line_*): the wrapper hands back the C
 * API's values unchanged. The line's behaviour itself is tested in the native
 * C-API test (DecisionEngine/tests/native).
 */
class AnalyzerLineJvmTest {
    private fun start() = IntArray(NardiEngine.BOARD_CELLS).also { it[0] = 15; it[12] = -15 }

    @Test
    fun playUndoAndTurnLogRoundTrip() = runBlocking {
        NardiEngine().use { e ->
            val start = start()
            assertTrue(e.lineStart(start, 0, 0))
            assertTrue(e.lineSetDice(4, 2) > 0)
            assertArrayEquals(intArrayOf(4, 2), e.lineDice())
            val target = e.optionBoard(0)
            assertTrue(e.linePlayBoard(target))
            assertEquals(1, e.lineSide())
            assertEquals(1, e.lineRelTurn())
            assertEquals(1, e.lineTurnCount())
            val t = e.lineTurn(0)
            assertArrayEquals(start, t.pre)
            assertArrayEquals(target, t.post)
            assertEquals(0, t.side)
            assertArrayEquals(intArrayOf(4, 2), t.dice)
            assertTrue(t.moved)
            assertTrue(e.lineCanUndo())
            assertEquals(NardiEngine.LINE_TURN, e.lineUndo())
            assertArrayEquals(start, e.board())
            assertFalse(e.lineCanUndo())
            assertEquals(NardiEngine.LINE_NOTHING, e.lineUndo())
        }
    }

    @Test
    fun gameDiceScriptLocksAndReportsExhausted() = runBlocking {
        NardiEngine().use { e ->
            assertTrue(e.lineStart(start(), 0, 1))
            assertTrue(e.lineSetGameScript(listOf(intArrayOf(6, 5)), listOf(start())))
            assertTrue(e.lineHasGameDice())
            assertTrue(e.lineUseGameDice())
            assertEquals(1, e.lineAnchor())
            assertTrue(e.lineOnGameLine())
            assertFalse(e.lineCanFollowGame())
            assertTrue(e.lineSetDice(1, 1) > 0)
            assertArrayEquals(intArrayOf(6, 5), e.lineDice())
            assertTrue(e.linePlayBoard(e.optionBoard(0)))
            assertEquals(NardiEngine.LINE_SCRIPT_EXHAUSTED, e.lineSetDice(2, 2))
            assertTrue(e.lineSetUseGameDice(false))
            assertTrue(e.lineSetDice(2, 2) > 0)
            assertTrue(e.lineDiceApplied())
            assertFalse(e.lineMovedThisTurn())
            assertFalse(e.lineCanConfirm())
            assertFalse(e.linePass())          // 2-2 has moves: pass refused
            assertTrue(e.lastError().isNotEmpty())
        }
    }

    @Test
    fun childEvalOfAWinningBearOffIsTheExactResultOnTheEvalEngine() = runBlocking {
        NardiEngine().use { line ->
            NardiEngine().use { evalEngine ->
                val end = IntArray(NardiEngine.BOARD_CELLS).also { it[23] = 1; it[5] = -15 }
                assertTrue(line.lineStart(end, 0, 0))
                assertTrue(line.lineSetDice(6, 5) > 0)
                assertEquals(2.0f, line.lineChildEval(evalEngine, 0))
                assertTrue(line.humanSelect(1, 11))
                assertTrue(line.humanMoveDie(0))
                assertEquals(2.0f, line.lineEval(evalEngine))
            }
        }
    }
}
