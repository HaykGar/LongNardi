package com.haykg.nardi.analyzer

import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.game.Pacing
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hands-on analysis through [AnalyzerSession] over the real engine (host libnardi
 * over JNI): set dice, play by hand, confirm / pass / undo across turns, the eval
 * pinned to the original side, and the review's game-dice toggle. Each test checks
 * what the player sees on the analyzer screen.
 */
class AnalyzerSessionTest {
    private val modelsDir = File(System.getProperty("nardi.models") ?: error("-Dnardi.models not set"))
    private val uiExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-ui") }
    private val ui = uiExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + ui)
    private val line = NardiEngine()
    private val eval = NardiEngine()
    private val session = AnalyzerSession(
        line = line,
        evalEngine = eval,
        scope = scope,
        modelPath = { name -> File(modelsDir, "$name.nardiw").path },
        pacing = Pacing.NONE,
        random = kotlin.random.Random(7),
    )

    @get:org.junit.Rule
    val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(60)

    @After
    fun tearDown() {
        scope.cancel()
        line.close()
        eval.close()
        ui.close()
    }

    private suspend fun awaitState(what: String, pred: (AnalyzerState) -> Boolean): AnalyzerState =
        kotlinx.coroutines.withTimeoutOrNull(30_000) { session.state.first { !it.busy && pred(it) } }
            ?: throw AssertionError("timed out waiting for $what; last state: ${session.state.value}")

    /** Drive the session from the UI thread, as the screen does. */
    private suspend fun onUi(block: () -> Unit) = withContext(ui) { block() }

    private fun std() = IntArray(24).also { it[0] = 15; it[12] = -15 }

    private fun lowestBit(mask: Int) = Integer.numberOfTrailingZeros(mask)

    /** Tap legal starts until the turn is complete. */
    private suspend fun playOutTurn(): AnalyzerState {
        var s = awaitState("dice applied") { it.diceApplied }
        while (!s.canConfirm) {
            val bit = lowestBit(s.startMasks[s.firstDieIndex].takeIf { it != 0 } ?: s.startMaskCombined)
            onUi { session.tap(bit / 12, bit % 12) }
            val before = s
            s = awaitState("a sub-move") { it !== before && (it.canConfirm || it.movedThisTurn) && it.board !== before.board }
        }
        return s
    }

    @Test
    fun startingAnalysisAppliesTheDefaultDiceAndShowsAnEvalFromTheSideToMove() = runBlocking<Unit> {
        onUi { session.start(std(), side = 0) }
        val s = awaitState("analysis ready") { it.active && it.diceApplied }
        assertArrayEquals(intArrayOf(3, 3), s.dice)
        assertEquals(0, s.side)
        assertEquals(0, s.anchor)
        assertFalse(s.flipped)
        assertTrue(s.startMaskCombined != 0)
        assertNotNull(s.eval)
        assertTrue(s.eval!! in -2f..2f)
        assertFalse(s.canUndo)
        assertArrayEquals(std(), s.board)
    }

    @Test
    fun theDiceSteppersChangeTheRollBeforeAnyMove() = runBlocking<Unit> {
        onUi { session.start(std(), side = 0) }
        awaitState("analysis ready") { it.diceApplied }
        onUi { session.stepDie(slot = 0, delta = 1) }
        awaitState("die 1 stepped") { it.dice.contentEquals(intArrayOf(4, 3)) }
        onUi { session.stepDie(slot = 1, delta = -5) }
        val s = awaitState("die 2 clamped at 1") { it.dice.contentEquals(intArrayOf(4, 1)) }
        assertTrue(s.diceApplied)
        assertTrue(s.startMaskCombined != 0)
    }

    @Test
    fun aHandPlayedSubMoveIsUndoneByBack() = runBlocking<Unit> {
        onUi { session.start(std(), side = 0) }
        val before = awaitState("analysis ready") { it.diceApplied }
        onUi { session.tap(0, 0) }
        val moved = awaitState("a sub-move") { it.movedThisTurn }
        assertEquals(14, moved.board[0])
        assertTrue(moved.canUndo)
        assertTrue(moved.diceLocked)
        onUi { session.undo() }
        val back = awaitState("the sub-move undone") { !it.movedThisTurn }
        assertArrayEquals(before.board, back.board)
        assertFalse(back.canUndo)
        assertTrue(back.diceApplied)
    }

    @Test
    fun confirmSwitchesSidesAndBackStepsAcrossTheConfirmedTurn() = runBlocking<Unit> {
        onUi { session.start(std(), side = 0) }
        playOutTurn()
        onUi { session.confirm() }
        val black = awaitState("black to move") { it.side == 1 && it.diceApplied }
        assertTrue(black.flipped)
        assertEquals("the eval stays pinned to White", 0, black.anchor)
        assertTrue(black.canUndo)
        assertFalse(black.board.contentEquals(std()))

        onUi { session.undo() }
        val white = awaitState("back at white's turn") { it.side == 0 && it.diceApplied }
        assertArrayEquals(std(), white.board)
        assertArrayEquals("that turn's own roll", intArrayOf(3, 3), white.dice)
        assertFalse(white.flipped)
        assertFalse(white.canUndo)
    }

    @Test
    fun theEvalStaysInTheOriginalSidesFrameAfterTheTurnPasses() = runBlocking<Unit> {
        // Black (the original side) moves first; White then bears its last checker off
        // with any roll, a mars against Black.
        val pos = IntArray(24).also { it[23] = 1; it[5] = -15 }
        onUi { session.start(pos, side = 1) }
        playOutTurn()
        onUi { session.confirm() }
        val white = awaitState("white to move") { it.side == 0 && it.diceApplied }
        assertEquals(1, white.anchor)
        assertTrue("Black's (lost) view, not White's: ${white.eval}", white.eval!! < -1.5f)
    }

    @Test
    fun bearingOffTheLastCheckerEndsTheLineAndBackTakesItBack() = runBlocking<Unit> {
        val end = IntArray(24).also { it[23] = 1; it[5] = -15 }
        onUi { session.start(end, side = 0) }
        awaitState("analysis ready") { it.diceApplied }
        onUi { session.tap(1, 11) }
        val over = awaitState("terminal") { it.isTerminal }
        assertEquals("White's exact mars", 2.0f, over.eval)
        assertEquals(15, over.whiteOff)
        assertEquals("Position is terminal. Back to continue.", over.status)
        assertTrue(over.canUndo)
        onUi { session.undo() }
        val back = awaitState("back before the bear-off") { !it.isTerminal && !it.movedThisTurn }
        assertArrayEquals(end, back.board)
        assertTrue(back.startMaskCombined != 0)
    }

    @Test
    fun aRollWithNoLegalMoveIsPassedAndThePassCanBeUndone() = runBlocking<Unit> {
        // Black holds White's six points ahead of its head: no White roll can move.
        val blocked = IntArray(24).also { b ->
            b[0] = 15
            for (c in 1..6) b[c] = -1
            b[7] = -9
        }
        onUi { session.start(blocked, side = 0) }
        val s = awaitState("analysis ready") { it.diceApplied }
        assertTrue(s.noLegalMoves)
        assertEquals("No legal move for 3-3. Tap Pass.", s.status)
        onUi { session.pass() }
        val passed = awaitState("black to move") { it.side == 1 && it.diceApplied }
        assertArrayEquals(blocked, passed.board)
        assertTrue(passed.canUndo)
        onUi { session.undo() }
        awaitState("white again") { it.side == 0 && it.noLegalMoves }
    }

    @Test
    fun fromAReviewTheDiceFollowTheGameUntilToggledOff() = runBlocking<Unit> {
        // A game line: white rolls 6-5 from the start, then black rolls 4-2.
        val start = std()
        val afterWhite = NardiEngine().use { e ->
            e.setPosition(start, 0)
            e.setDice(6, 5)
            e.optionBoard(0)
        }
        onUi {
            session.openForReview(start, side = 0, anchor = 1, gameDice = listOf(intArrayOf(6, 5), intArrayOf(4, 2)),
                gameBoards = listOf(start, afterWhite))
        }
        val s = awaitState("review analysis ready") { it.diceApplied }
        assertTrue(s.review)
        assertTrue(s.hasGameDice)
        assertTrue(s.useGameDice)
        assertEquals(1, s.anchor)
        assertArrayEquals(intArrayOf(6, 5), s.dice)
        assertTrue(s.diceLocked)
        assertTrue(s.onGameLine)
        assertTrue(s.canFollowGame)

        onUi { session.followGame() }
        val next = awaitState("the game's move replayed") { it.side == 1 && it.diceApplied }
        assertArrayEquals(afterWhite, next.board)
        assertArrayEquals("the game's next roll", intArrayOf(4, 2), next.dice)

        onUi { session.setUseGameDice(false) }
        awaitState("free dice") { !it.useGameDice && it.diceApplied }
        onUi { session.stepDie(slot = 0, delta = 1) }
        val free = awaitState("stepped") { it.dice.contentEquals(intArrayOf(5, 2)) }
        assertFalse(free.diceLocked)
    }

    @Test
    fun pastTheGamesLastRollTheDiceUnlockAndPlayCarriesOn() = runBlocking<Unit> {
        onUi {
            session.openForReview(std(), side = 0, anchor = 0, gameDice = listOf(intArrayOf(6, 5)), gameBoards = listOf(std()))
        }
        awaitState("review analysis ready") { it.diceApplied && it.useGameDice }
        playOutTurn()
        onUi { session.confirm() }
        val s = awaitState("black on free dice") { it.side == 1 && it.diceApplied }
        assertFalse(s.useGameDice)
        assertTrue(s.hasGameDice)
        assertEquals("Past the game's moves — playing on with your own dice.", s.status)
    }
}
