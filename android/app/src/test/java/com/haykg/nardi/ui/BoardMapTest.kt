package com.haykg.nardi.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mirrors iOS BoardMap: each side's head lands top-right from its own perspective. */
class BoardMapTest {
    private val whiteHead = Cell(0, 0)
    private val blackHead = Cell(1, 0)
    private val topRight = Cell(0, 11)

    @Test
    fun whiteHeadIsTopRightFromWhitesSide() {
        assertEquals(topRight, BoardMap.visual(whiteHead, flipped = false))
    }

    @Test
    fun blackHeadIsTopRightWhenFlippedToBlacksSide() {
        assertEquals(topRight, BoardMap.visual(blackHead, flipped = true))
    }

    @Test
    fun opponentHeadIsBottomLeft() {
        assertEquals(Cell(1, 0), BoardMap.visual(blackHead, flipped = false))
    }

    @Test
    fun engineIsTheInverseOfVisualForEveryPoint() {
        for (flipped in listOf(false, true)) for (row in 0..1) for (col in 0..11) {
            val cell = Cell(row, col)
            assertEquals(cell, BoardMap.engine(BoardMap.visual(cell, flipped), flipped))
        }
    }
}
