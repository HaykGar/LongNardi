package com.haykg.nardi.dev

import com.haykg.nardi.game.FirstMove
import com.haykg.nardi.game.Opponent
import org.junit.Assert.assertEquals
import org.junit.Test

class DevHooksTest {
    @Test
    fun noArgsIsANormalLaunch() {
        assertEquals(DevLaunch(), DevHooks.parse(null))
        assertEquals(DevLaunch(), DevHooks.parse(""))
    }

    @Test
    fun resetConsentNoticeBringsBackTheSharingNotice() {
        assertEquals(DevLaunch(resetConsent = true), DevHooks.parse("--reset-consent-notice"))
        assertEquals(DevLaunch(screen = DevScreen.SETTINGS, resetConsent = true),
            DevHooks.parse("--reset-consent-notice --settings"))
    }

    @Test
    fun gameMidJumpsToAMidGamePosition() {
        assertEquals(DevLaunch(screen = DevScreen.GAME_MID, plies = 28), DevHooks.parse("--game-mid 28"))
    }

    @Test
    fun gameStartsAGameWithTheGivenOpponentAndSeat() {
        assertEquals(
            DevLaunch(screen = DevScreen.GAME, opponent = Opponent.HARD, first = FirstMove.SECOND),
            DevHooks.parse("--game --opponent hard --first second"),
        )
    }

    @Test
    fun passAndPlayStartsAPassAndPlayGame() {
        assertEquals(
            DevLaunch(screen = DevScreen.GAME, mode = com.haykg.nardi.game.GameMode.PASS_AND_PLAY),
            DevHooks.parse("--game --pass-and-play"),
        )
        assertEquals(
            DevLaunch(screen = DevScreen.GAME_MID, plies = 12, mode = com.haykg.nardi.game.GameMode.PASS_AND_PLAY),
            DevHooks.parse("--game-mid 12 --pass-and-play"),
        )
    }

    @Test
    fun gameEndAndPlaySetupOpenTheirScreens() {
        assertEquals(DevLaunch(screen = DevScreen.GAME_END_MARS), DevHooks.parse("--game-end mars"))
        assertEquals(DevLaunch(screen = DevScreen.GAME_END_OIN), DevHooks.parse("--game-end oin"))
        assertEquals(DevLaunch(screen = DevScreen.PLAY_SETUP), DevHooks.parse("--play-setup"))
    }

    @Test
    fun settingsTutorialAndTourOpenTheirScreens() {
        assertEquals(DevLaunch(screen = DevScreen.SETTINGS), DevHooks.parse("--settings"))
        assertEquals(DevLaunch(screen = DevScreen.TUTORIAL), DevHooks.parse("--tutorial"))
        assertEquals(DevLaunch(screen = DevScreen.TOUR), DevHooks.parse("--tour"))
        assertEquals(DevLaunch(screen = DevScreen.TOUR, plies = 4), DevHooks.parse("--tour 4"))
    }

    @Test
    fun historyOpensAndCanBeSeeded() {
        assertEquals(DevLaunch(screen = DevScreen.HISTORY), DevHooks.parse("--history"))
        assertEquals(DevLaunch(screen = DevScreen.HISTORY, seedHistory = true), DevHooks.parse("--history --seed-history"))
        assertEquals(DevLaunch(seedHistory = true), DevHooks.parse("--seed-history"))
    }

    @Test
    fun malformedOrUnknownArgsAreIgnored() {
        assertEquals(DevLaunch(), DevHooks.parse("--game-mid x --opponent nobody --bogus"))
    }

    @Test
    fun analyzerHooksOpenTheAnalyzerDirectly() {
        assertEquals(DevLaunch(screen = DevScreen.ANALYZER), DevHooks.parse("--analyzer"))
        assertEquals(DevLaunch(screen = DevScreen.ANALYZER_RUN), DevHooks.parse("--analyzer-run"))
        assertEquals(DevLaunch(screen = DevScreen.ANALYZER_MID, plies = 30), DevHooks.parse("--analyzer-mid 30"))
        assertEquals(DevLaunch(screen = DevScreen.REVIEW_ANALYZER, plies = 12, seedHistory = true),
            DevHooks.parse("--seed-history --review-analyzer --review-at 12"))
    }

    @Test
    fun analyzerPosAnalyzesAnyPositionWithTheGivenSideAndDice() {
        val cells = List(24) { if (it == 0) 15 else if (it == 12) -15 else 0 }
        assertEquals(
            DevLaunch(screen = DevScreen.ANALYZER_POS, board = cells, side = 1, dice = listOf(6, 2)),
            DevHooks.parse("--analyzer-pos ${cells.joinToString(",")} 1 6 2"),
        )
        assertEquals(DevLaunch(), DevHooks.parse("--analyzer-pos 1,2,3 0 6 2"))
    }
}
