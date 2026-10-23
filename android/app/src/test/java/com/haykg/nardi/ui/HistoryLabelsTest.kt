package com.haykg.nardi.ui

import com.haykg.nardi.history.SavedGame
import org.junit.Assert.assertEquals
import org.junit.Test

/** The words on a History row, as on iOS (`MatchRow`). */
class HistoryLabelsTest {
    private fun game(opponent: String?, humanIsWhite: Boolean, winnerWhite: Boolean, mars: Boolean = false, turns: Int = 61) =
        SavedGame("id", 0, opponent, humanIsWhite, 0, winnerWhite, mars, turns, "[]")

    @Test
    fun theOpponentKindIsNamed() {
        assertEquals("vs Easy", HistoryLabels.opponent(game("EASY", true, true)))
        assertEquals("vs Medium", HistoryLabels.opponent(game("MEDIUM", true, true)))
        assertEquals("vs Hard", HistoryLabels.opponent(game("HARD", true, true)))
        assertEquals("Pass & Play", HistoryLabels.opponent(game(null, true, true)))
    }

    @Test
    fun theResultIsSeatOnesWithTheirColourAndMars() {
        assertEquals("Won as White", HistoryLabels.outcome(game("EASY", humanIsWhite = true, winnerWhite = true)))
        assertEquals("Lost as Black (mars)",
            HistoryLabels.outcome(game("HARD", humanIsWhite = false, winnerWhite = true, mars = true)))
        assertEquals("Won as Black", HistoryLabels.outcome(game("MEDIUM", humanIsWhite = false, winnerWhite = false)))
    }

    @Test
    fun theCountReadsGameOrGames() {
        assertEquals("1 game", HistoryLabels.count(1))
        assertEquals("3 games", HistoryLabels.count(3))
        assertEquals("1 move", HistoryLabels.moves(game("EASY", true, true, turns = 1)))
        assertEquals("61 moves", HistoryLabels.moves(game("EASY", true, true)))
    }
}
