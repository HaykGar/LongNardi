package com.haykg.nardi.game

import com.haykg.nardi.ui.Cell
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The play helpers the game and the analyzer share ([MoveDisplay]). */
class MoveDisplayTest {
    private fun bit(row: Int, col: Int) = 1 shl (row * 12 + col)

    @Test
    fun aTappedCheckerPlaysThePreferredDieElseTheOtherElseNothing() {
        val masks = intArrayOf(bit(0, 0) or bit(0, 3), bit(0, 0) or bit(1, 5))
        assertEquals(0, MoveDisplay.pickDie(masks, first = 0, row = 0, col = 0))
        assertEquals(1, MoveDisplay.pickDie(masks, first = 1, row = 0, col = 0))
        assertEquals("only die 1 starts there", 1, MoveDisplay.pickDie(masks, first = 0, row = 1, col = 5))
        assertEquals("only die 0 starts there", 0, MoveDisplay.pickDie(masks, first = 1, row = 0, col = 3))
        assertNull(MoveDisplay.pickDie(masks, first = 0, row = 1, col = 1))
    }

    @Test
    fun engineErrorsReadAsNoStartsAndBorneOffCountsAreFifteenMinusTheBoard() {
        assertEquals(listOf(0, 6), MoveDisplay.startMasks(-1, 6).toList())
        val board = IntArray(24).also { it[0] = 14; it[12] = -12 }
        assertEquals(1, MoveDisplay.whiteOff(board))
        assertEquals(3, MoveDisplay.blackOff(board))
    }

    @Test
    fun aMoveSlidesHopByHopLiftingEachCheckerThenLandingIt() = runBlocking {
        val before = IntArray(24).also { it[0] = 2 }
        val frames = mutableListOf<Pair<List<Int>, Flight?>>()
        var id = 0
        // White: (0,0) -> (0,5), then (0,0) borne off (to = -1).
        val last = MoveDisplay.slideHops(before, listOf(intArrayOf(0, 0, 0, 5), intArrayOf(0, 0, -1, -1)), white = true,
            Pacing.NONE, nextId = { ++id }) { board, flight -> frames += board.toList() to flight }
        assertEquals(4, frames.size)
        assertEquals(Flight(1, Cell(0, 0), Cell(0, 5), true), frames[0].second)
        assertEquals(1, frames[0].first[0]) // lifted off its point
        assertEquals(0, frames[0].first[5])
        assertNull(frames[1].second)
        assertEquals(1, frames[1].first[5]) // landed
        assertEquals(Flight(2, Cell(0, 0), null, true), frames[2].second)
        assertEquals(List(24) { if (it == 5) 1 else 0 }, last.toList())
    }
}
