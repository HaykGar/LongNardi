package com.haykg.nardi.analyzer

import org.junit.Assert.assertEquals
import org.junit.Test

/** The analyzer's position editor (iOS `AnalyzeGame` editor): what a player sees while setting up. */
class PositionEditorTest {
    @Test
    fun tappingAPointAddsACheckerOfTheChosenColourFromItsBank() {
        val e = PositionEditor().tap(0, 3).tap(0, 3)
        assertEquals(2, e.board[3])
        assertEquals(13, e.bank(black = false))
        assertEquals(15, e.bank(black = true))

        val b = e.withTool(EditTool.BLACK).tap(1, 5)
        assertEquals(-1, b.board[17])
        assertEquals(14, b.bank(black = true))
    }

    @Test
    fun aLongPressOrTheEraserPutsOneCheckerBackInItsBank() {
        val e = PositionEditor().tap(0, 3).tap(0, 3).longPress(0, 3)
        assertEquals(1, e.board[3])
        assertEquals(14, e.bank(black = false))
        val erased = e.withTool(EditTool.ERASE).tap(0, 3)
        assertEquals(0, erased.board[3])
        assertEquals(15, erased.bank(black = false))
    }

    @Test
    fun aPointHoldsOneColourAndAnEmptyBankPlacesNothing() {
        val e = PositionEditor().tap(0, 3).withTool(EditTool.BLACK).tap(0, 3)
        assertEquals(1, e.board[3])
        assertEquals("A point holds one colour only.", e.status)

        val full = PositionEditor().standardStart().tap(0, 5)
        assertEquals(0, full.board[5])
        assertEquals("White bank is empty.", full.status)
    }

    @Test
    fun theStandardStartIsValidAndAnEmptyBoardIsNot() {
        val std = PositionEditor().standardStart()
        assertEquals(15, std.board[0])
        assertEquals(-15, std.board[12])
        assertEquals(null, std.validationError)
        assertEquals("White needs at least one checker.", PositionEditor().validationError)
        assertEquals("White needs at least one checker.", std.cleared().validationError)
    }

    @Test
    fun aColourShortOfFifteenIsInItsEndgameOnlyWhenAllItsCheckersAreHome() {
        // White home = row 1, cols 6-11; Black home = row 0, cols 6-11.
        var e = PositionEditor().tap(1, 8).tap(1, 9).withTool(EditTool.BLACK)
        repeat(15) { e = e.tap(1, 0) }
        assertEquals(true, e.isEndgame(black = false))
        assertEquals(13, e.borneOff(black = false))
        assertEquals(false, e.isEndgame(black = true))
        assertEquals(0, e.borneOff(black = true))
        assertEquals(null, e.validationError)

        val notHome = e.withTool(EditTool.WHITE).tap(0, 2)
        assertEquals(false, notHome.isEndgame(black = false))
        assertEquals(
            "White: place all 15 (3 placed), or move the rest into the home board to bear off.",
            notHome.validationError,
        )
    }
}
