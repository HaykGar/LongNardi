package com.haykg.nardi.game

import com.haykg.nardi.dev.DevPositions
import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.history.SavedGame
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A game vs the bot, driven through [GameSession] over the real engine (host
 * libnardi over JNI). Each test checks what the player would see: phase, board,
 * dice, highlights, orientation and the result. Dice are the engine's (random),
 * so the tests assert facts that hold for any roll.
 */
class GameSessionTest {
    private val modelsDir = File(System.getProperty("nardi.models") ?: error("-Dnardi.models not set"))
    private val uiExecutor = Executors.newSingleThreadExecutor { Thread(it, "test-ui") }
    private val ui = uiExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + ui)
    private val engine = NardiEngine()
    private val saved = java.util.concurrent.CopyOnWriteArrayList<SavedGame>()
    private val session = GameSession(
        engine = engine,
        scope = scope,
        modelPath = { name -> File(modelsDir, "$name.nardiw").path },
        pacing = Pacing.NONE,
        onGameFinished = { saved += it },
        clock = { 1_700_000_000_000 },
    )

    @get:org.junit.Rule
    val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(60)

    @After
    fun tearDown() {
        scope.cancel()
        engine.close()
        ui.close()
    }

    private suspend fun awaitState(what: String, pred: (GameState) -> Boolean): GameState =
        withTimeout(30_000) { session.state.first(pred) }
            .also { assertTrue("expected $what", pred(it)) }

    private suspend fun awaitHumanTurn() = awaitState("the human's turn") { it.phase == Phase.AwaitingHuman }

    @Test
    fun humanFirstGetsTheirTurnFromWhitesSide() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.FIRST)
        val s = awaitHumanTurn()
        assertTrue(s.humanIsWhite)
        assertFalse(s.flipped)
        assertTrue(s.dice.all { it in 1..6 })
        assertNotEquals(0, s.startMasks[0] or s.startMasks[1])
        assertEquals(30, s.board.sumOf { kotlin.math.abs(it) })
    }

    @Test
    fun humanSecondSeesTheBoardFromBlacksSideAfterTheBotOpens() = runBlocking {
        session.newGame(Opponent.MEDIUM, FirstMove.SECOND)
        val s = awaitHumanTurn()
        assertFalse(s.humanIsWhite)
        assertTrue(s.flipped)
        assertTrue("white (the bot) has moved", engine.turnRecordCount() >= 1)
        assertEquals(1, engine.currentPlayer())
    }

    @Test
    fun tappingALegalStartPlaysItAndUndoTakesItBack() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.FIRST)
        val before = awaitHumanTurn()
        val start = lowestBit(before.startMasks[before.firstDieIndex])
        session.tap(start / 12, start % 12)
        val moved = awaitState("a sub-move played") { it.phase == Phase.AwaitingHuman && it.canUndo }
        assertFalse(before.board.contentEquals(moved.board))
        assertEquals(before.board[start] - 1, moved.board[start])

        session.undo()
        val undone = awaitState("the sub-move undone") { !it.canUndo }
        assertTrue(before.board.contentEquals(undone.board))
        assertEquals(Phase.AwaitingHuman, undone.phase)
    }

    @Test
    fun tappingAPointWithNoLegalStartDoesNothing() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.FIRST)
        val before = awaitHumanTurn()
        val empty = (0 until 24).first { (before.startMaskCombined shr it) and 1 == 0 }
        session.tap(empty / 12, empty % 12)
        session.toggleDice() // a later action, so the tap has been processed
        val after = awaitState("the dice toggled") { it.tryFirst }
        assertTrue(before.board.contentEquals(after.board))
        assertFalse(after.canUndo)
    }

    @Test
    fun confirmEndsTheTurnAndTheBotReplies() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.FIRST)
        awaitHumanTurn()
        val turnsBefore = engine.turnRecordCount()
        playOutTurn()
        session.confirm()
        val next = awaitState("the game moved on") { it.phase == Phase.AwaitingHuman && !it.canConfirm || it.phase is Phase.GameOver }
        assertTrue("human turn + bot reply recorded", engine.turnRecordCount() >= turnsBefore + 2 || next.phase is Phase.GameOver)
    }

    @Test
    fun aWholeGameEndsWithAWinnerAndOinOrMars() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.RANDOM)
        playToTheEnd()
        val over = session.state.value.phase as Phase.GameOver
        assertEquals("loser is to move", if (over.winnerWhite) 1 else 0, engine.currentPlayer())
        assertEquals(if (over.mars) 2 else 1, engine.winnerResult())
        assertEquals(over.winnerWhite == session.state.value.humanIsWhite, over.humanWon)
        val winnerOff = if (over.winnerWhite) session.state.value.whiteOff else session.state.value.blackOff
        assertEquals(15, winnerOff)
        assertTrue("a real game takes many turns", engine.turnRecordCount() > 20)
    }

    @Test
    fun theUiThreadStaysFreeWhileTheEngineIsBusy() = runBlocking {
        // Hold the engine thread, as a long hard-bot search would.
        val release = java.util.concurrent.CountDownLatch(1)
        val held = java.util.concurrent.CountDownLatch(1)
        engine.engineDispatcher.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
            held.countDown(); release.await()
        })
        held.await()

        val probe = try {
            session.newGame(Opponent.HARD, FirstMove.SECOND)
            // The UI thread still runs other work while the game waits on the engine.
            withTimeout(2_000) {
                kotlinx.coroutines.withContext(ui) { Thread.currentThread().name to session.state.value.phase }
            }
        } finally {
            release.countDown()
        }
        assertTrue(probe.first, probe.first.startsWith("test-ui"))
        assertEquals(Phase.BotThinking, probe.second)
        awaitHumanTurn()
        Unit
    }

    @Test
    fun aGameCanStartFromAGivenMidGamePosition() = runBlocking {
        val board = IntArray(24).also { b ->
            b[3] = 10; b[8] = 5          // white
            b[12 + 4] = -9; b[12 + 9] = -6 // black
        }
        session.startFromPosition(board, Opponent.EASY)
        val s = awaitState("the human's turn or a bot reply") { it.phase == Phase.AwaitingHuman }
        assertTrue(s.humanIsWhite)
        assertFalse(s.flipped)
        // The game is played from that position, not the opening one (15 on each head).
        assertEquals(15, s.board.filter { it > 0 }.sum())
        assertTrue(s.board[0] < 15 && s.board[12] > -15)
        assertTrue(s.board[3] > 0 || s.board[8] > 0)
    }

    /** The quick tour's position (shared/tutorial/tutorial.json): the spread position, Black to move. */
    private val tourBoard = intArrayOf(6, 0, 0, 2, 0, 0, 2, 0, 0, 2, 0, 3, -6, 0, 0, -2, 0, 0, -2, 0, 0, -2, 0, -3)

    @Test
    fun aTutorialGameOpensWithTheOpponentMovingFromTheTourPosition() = runBlocking {
        session.startTutorial(tourBoard, side = 1)
        val s = awaitHumanTurn()
        assertTrue(s.humanIsWhite)
        assertFalse(s.flipped)
        // Black has played one move from the tour position; White's checkers are untouched.
        assertEquals(tourBoard.take(12), s.board.take(12).let { row -> row.map { maxOf(it, 0) } })
        assertFalse(tourBoard.contentEquals(s.board))
        assertEquals(30, s.board.sumOf { kotlin.math.abs(it) })
        assertTrue(s.dice.all { it in 1..6 })
        // The opponent's move can be replayed, labelled with its roll.
        assertTrue(s.canReplay)
        assertTrue(s.lastMoveDice!!.all { it in 1..6 })
    }

    @Test
    fun replayShowsTheOpponentsMoveAgainFromTheBoardBeforeIt() = runBlocking {
        val replayEngine = NardiEngine()
        try {
            val slow = GameSession(replayEngine, scope, modelPath = { null },
                pacing = Pacing(afterBotMoveMs = 0, afterPassMs = 0, replayStepMs = 400))
            slow.startTutorial(tourBoard, side = 1)
            val after = withTimeout(30_000) { slow.state.first { it.phase == Phase.AwaitingHuman } }
            slow.replayLastMove()
            // The replay starts from the position before Black's move...
            val start = withTimeout(10_000) { slow.state.first { it.replaying } }
            assertTrue(tourBoard.contentEquals(start.board))
            assertFalse(start.canReplay)
            // ...and ends back on the current board, still the human's turn.
            val end = withTimeout(10_000) { slow.state.first { !it.replaying } }
            assertTrue(after.board.contentEquals(end.board))
            assertEquals(Phase.AwaitingHuman, end.phase)
            assertTrue(end.canReplay)
            slow.stop()
        } finally {
            replayEngine.close()
        }
    }

    @Test
    fun aMoveAfterTheBotsTurnCanBeReplayedInAnOrdinaryGame() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.SECOND)
        val s = awaitHumanTurn()
        assertTrue("the bot's opening move is replayable", s.canReplay)
    }

    @Test
    fun aFinishedGameIsSavedOnceWithTheEnginesRecord() = runBlocking {
        session.newGame(Opponent.MEDIUM, FirstMove.SECOND)
        playToTheEnd()
        val over = session.state.value.phase as Phase.GameOver
        val game = saved.single()
        assertEquals("MEDIUM", game.opponent)
        assertFalse(game.humanIsWhite)
        assertEquals(0, game.firstSide)
        assertEquals(over.winnerWhite, game.winnerWhite)
        assertEquals(over.mars, game.mars)
        assertEquals(over.humanWon, game.seat1Won)
        assertEquals(1_700_000_000_000, game.dateMillis)
        assertEquals(engine.recordAdr0002(), game.turns)
        assertEquals(engine.recordCount(), game.turnCount)
        // The saved record replays to the same finished game.
        NardiEngine().use { replay ->
            assertTrue(replay.lastError(), replay.recordRebuild(game.turns, game.firstSide))
            assertTrue(replay.isTerminal())
            assertTrue(engine.board().contentEquals(replay.board()))
        }
    }

    @Test
    fun aNewGameGetsItsOwnSavedEntry() = runBlocking {
        repeat(2) {
            session.newGame(Opponent.EASY, FirstMove.FIRST)
            awaitState("the new game under way") { it.phase !is Phase.GameOver }
            playToTheEnd()
        }
        assertEquals(2, saved.size)
        assertNotEquals(saved[0].id, saved[1].id)
    }

    @Test
    fun gamesNotPlayedFromTheOpeningAreNotSaved() = runBlocking {
        session.startFromPosition(DevPositions.oneFromTheEnd(mars = false), Opponent.EASY)
        playToTheEnd()
        session.startTutorial(tourBoard, side = 1)
        awaitHumanTurn()
        assertEquals(emptyList<SavedGame>(), saved.toList())
    }

    /** Play the human's turns (first legal starts) until the game is over. */
    private suspend fun playToTheEnd() {
        var s = awaitState("a turn or the end") { it.phase == Phase.AwaitingHuman || it.phase is Phase.GameOver }
        var turns = 0
        while (s.phase !is Phase.GameOver) {
            check(++turns < 400) { "game did not end" }
            playOutTurn()
            if (session.state.value.phase is Phase.GameOver) break
            onUi { session.confirm() }
            s = awaitState("the next turn") { (it.phase == Phase.AwaitingHuman && !it.canConfirm && !it.canUndo) || it.phase is Phase.GameOver }
        }
    }

    /** Play legal starts with the preferred die until the turn is complete (or the game ends). */
    private suspend fun playOutTurn() {
        var s = session.state.value
        while (s.phase == Phase.AwaitingHuman && !s.canConfirm) {
            val mask = s.startMaskCombined
            check(mask != 0) { "no legal start on an incomplete turn" }
            val start = lowestBit(mask)
            onUi { session.tap(start / 12, start % 12) }
            val prev = s
            s = awaitState("the move applied") { it !== prev && (!it.board.contentEquals(prev.board) || it.phase is Phase.GameOver) }
        }
    }

    /**
     * Act on the UI thread, as the app does. The session's previous action finishes
     * (and accepts input again) on that thread just after publishing its state, so
     * a tap sent straight from the test thread could land in between and be dropped.
     */
    private suspend fun onUi(action: () -> Unit) = kotlinx.coroutines.withContext(ui) { action() }

    private fun lowestBit(mask: Int): Int = Integer.numberOfTrailingZeros(mask)
}
