package com.haykg.nardi.game

import com.haykg.nardi.engine.NardiEngine
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    private val session = GameSession(
        engine = engine,
        scope = scope,
        modelPath = { name -> File(modelsDir, "$name.nardiw").path },
        pacing = Pacing.NONE,
    )

    @get:org.junit.Rule
    val timeout: org.junit.rules.Timeout = org.junit.rules.Timeout.seconds(60)

    @After
    fun tearDown() {
        scope.cancel()
        session.close()
        engine.close()
        ui.close()
    }

    private suspend fun awaitState(what: String, pred: (GameState) -> Boolean): GameState =
        kotlinx.coroutines.withTimeoutOrNull(30_000) { session.state.first(pred) }
            ?: throw AssertionError("timed out waiting for $what; last state: ${session.state.value.let {
                "phase=${it.phase} busy=${it.busy} status='${it.status}' dice=${it.dice.toList()} " +
                    "masks=${it.startMasks.toList()} canConfirm=${it.canConfirm} board=${it.board.toList()}"
            }}")

    private suspend fun awaitHumanTurn() = awaitState("the human's turn") { it.phase == Phase.AwaitingHuman && !it.busy }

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
        val moved = awaitState("a sub-move played") { it.phase == Phase.AwaitingHuman && it.canUndo && !it.busy }
        assertFalse(before.board.contentEquals(moved.board))
        assertEquals(before.board[start] - 1, moved.board[start])

        session.undo()
        val undone = awaitState("the sub-move undone") { !it.canUndo && !it.busy }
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
        val after = awaitState("the dice toggled") { it.tryFirst && !it.busy }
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
        val next = awaitState("the game moved on") { it.phase == Phase.AwaitingHuman && !it.canConfirm && !it.busy || it.phase is Phase.GameOver }
        assertTrue("human turn + bot reply recorded", engine.turnRecordCount() >= turnsBefore + 2 || next.phase is Phase.GameOver)
    }

    @Test
    fun aWholeGameEndsWithAWinnerAndOinOrMars() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.RANDOM)
        var s = awaitState("a turn or the end") { it.phase == Phase.AwaitingHuman || it.phase is Phase.GameOver }
        var turns = 0
        while (s.phase !is Phase.GameOver) {
            check(++turns < 400) { "game did not end" }
            playOutTurn()
            if (session.state.value.phase is Phase.GameOver) break
            session.confirm()
            s = awaitState("the next turn") { (it.phase == Phase.AwaitingHuman && !it.canConfirm && !it.canUndo && !it.busy) || it.phase is Phase.GameOver }
        }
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

    @Test
    fun botMovesAreShownOneSubMoveAtATime() = runBlocking {
        val animated = GameSession(engine, scope, modelPath = { File(modelsDir, "$it.nardiw").path },
            pacing = Pacing.NONE.copy(flightMs = 5, hopGapMs = 1))
        val seen = java.util.Collections.synchronizedList(mutableListOf<GameState>())
        val watch = scope.launch { animated.state.collect { seen.add(it) } }
        animated.newGame(Opponent.EASY, FirstMove.SECOND)
        val human = withTimeout(30_000) { animated.state.first { it.phase == Phase.AwaitingHuman } }
        watch.cancel()

        val shown = seen.toList()
        val start = shown.first { it.phase == Phase.BotThinking && it.board.sumOf { v -> kotlin.math.abs(v) } == 30 }
        val flying = shown.filter { it.flight != null }
        assertTrue("the bot's opening move flew checker by checker", flying.isNotEmpty())
        // While a checker is in flight it is on neither point: 29 checkers on the board.
        for (f in flying) assertEquals(29, f.board.sumOf { kotlin.math.abs(it) })
        // One flight per sub-move, in order: replaying them on the opening board gives the board the human sees.
        val flights = flying.map { it.flight!! }.distinctBy { it.id }
        assertTrue("flights are numbered in order", flights.zipWithNext().all { (a, b) -> b.id > a.id })
        val replay = start.board.copyOf()
        for (f in flights) {
            val sign = if (f.white) 1 else -1
            f.from?.let { replay[it.index] -= sign }
            f.to?.let { replay[it.index] += sign }
        }
        assertTrue(replay.contentEquals(human.board))
        assertTrue(human.board.contentEquals(engine.board()))
        assertEquals(null, human.flight)
    }

    @Test
    fun passAndPlayFlipsTheBoardToWhoeverIsOnMove() = runBlocking {
        session.newGame(Opponent.MEDIUM, FirstMove.SECOND, GameMode.PASS_AND_PLAY)
        var s = awaitHumanTurn()
        val sides = mutableListOf<Int>()
        while (sides.size < 6 && s.phase == Phase.AwaitingHuman) {
            val side = engine.currentPlayer()
            sides += side
            assertEquals(GameMode.PASS_AND_PLAY, s.mode)
            assertEquals("the mover's head is top-right", side == 1, s.flipped)
            assertTrue(s.status, s.status.startsWith(if (side == 0) "White to move" else "Black to move"))
            playOutTurn()
            if (session.state.value.phase is Phase.GameOver) break
            session.confirm()
            s = awaitState("the next turn") { (it.phase == Phase.AwaitingHuman && !it.canConfirm && !it.canUndo && !it.busy) || it.phase is Phase.GameOver }
        }
        assertEquals("White opens pass & play", 0, sides.first())
        assertTrue("both players got turns: $sides", 0 in sides && 1 in sides)
    }

    @Test
    fun theBotAlwaysAcceptsAMarsResignation() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.FIRST)
        assertTrue(awaitHumanTurn().canResign)
        session.resign(ResignLevel.MARS)
        val over = awaitState("game over") { it.phase is Phase.GameOver }
        assertEquals(Phase.GameOver(winnerWhite = false, mars = true, humanWon = false, resigned = true), over.phase)
        assertEquals("Computer wins (mars!) — you resigned.", over.status)
        assertFalse(over.canResign)
    }

    @Test
    fun theBotDeclinesASingleResignationWhenItIsWinning() = runBlocking {
        // White (you) still nearly all on the head; Black has six left, all home (at least two turns).
        val board = IntArray(24).also { it[0] = 13; it[1] = 2; it[6] = -3; it[11] = -3 }
        session.startFromPosition(board, Opponent.HARD)
        awaitHumanTurn()
        session.resign(ResignLevel.OIN)
        val s = awaitState("the offer declined") { it.status.startsWith("Computer declined") }
        assertEquals(Phase.AwaitingHuman, s.phase)
        assertTrue("you can still offer mars", s.canResign)
    }

    @Test
    fun theBotAcceptsASingleResignationWhenItIsLosing() = runBlocking {
        // White (you) all home, bearing off; Black still all on its head.
        val board = IntArray(24).also { b -> intArrayOf(3, 3, 3, 2, 2, 2).forEachIndexed { i, n -> b[18 + i] = n }; b[12] = -15 }
        session.startFromPosition(board, Opponent.HARD)
        awaitHumanTurn()
        session.resign(ResignLevel.OIN)
        val over = awaitState("game over") { it.phase is Phase.GameOver }
        assertEquals(Phase.GameOver(winnerWhite = false, mars = false, humanWon = false, resigned = true), over.phase)
    }

    @Test
    fun passAndPlayResignationIsOfferedToTheOpponent() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.FIRST, GameMode.PASS_AND_PLAY)
        awaitHumanTurn()
        session.resign(ResignLevel.OIN)
        val offered = awaitState("the offer pending") { it.pendingResign == ResignLevel.OIN }
        assertTrue(offered.status, offered.status.startsWith("White offers to resign"))
        assertFalse(offered.canResign)

        session.respondResign(accept = false)
        val declined = awaitState("the offer declined") { it.pendingResign == null }
        assertEquals(Phase.AwaitingHuman, declined.phase)
        assertEquals("Offer declined — White to move.", declined.status)

        session.resign(ResignLevel.MARS)
        awaitState("the offer pending") { it.pendingResign == ResignLevel.MARS }
        session.respondResign(accept = true)
        val over = awaitState("game over") { it.phase is Phase.GameOver }
        assertEquals("White offered, so Black wins", false, (over.phase as Phase.GameOver).winnerWhite)
        assertTrue((over.phase as Phase.GameOver).mars)
        assertEquals("Black wins (mars!) by resignation.", over.status)
    }

    /** A second session on a fresh engine, as after process death. */
    private fun <T> afterRestart(block: suspend (GameSession, NardiEngine) -> T): T {
        val e = NardiEngine()
        val sc = CoroutineScope(SupervisorJob() + ui)
        val s = GameSession(e, sc, modelPath = { File(modelsDir, "$it.nardiw").path }, pacing = Pacing.NONE)
        return try {
            runBlocking { block(s, e) }
        } finally {
            sc.cancel()
            s.close()
            e.close()
        }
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
                pacing = Pacing.NONE.copy(replayHoldMs = 400))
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
    fun aGameInProgressSurvivesARestartMidTurn() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.SECOND)
        val turnStart = awaitHumanTurn()
        val start = lowestBit(turnStart.startMasks[turnStart.firstDieIndex])
        session.tap(start / 12, start % 12)
        val moved = awaitState("a sub-move played") { it.canUndo && !it.busy }
        val saved = GameSnapshot.decode(session.snapshot.value!!.encode())!!
        val record = engine.recordAdr0002()

        afterRestart { restored, restoredEngine ->
            restored.restore(saved)
            val r = withTimeout(30_000) { restored.state.first { it.phase == Phase.AwaitingHuman && !it.busy } }
            assertEquals("the game record so far survives", record, restoredEngine.recordAdr0002())
            assertTrue("the bot opened, so there is a record", record.length > 2)
            assertTrue(r.board.contentEquals(moved.board))
            assertTrue(r.dice.contentEquals(moved.dice))
            assertEquals(Opponent.EASY, r.opponent)
            assertFalse(r.humanIsWhite)
            assertTrue("still seen from Black's side", r.flipped)
            assertTrue("the sub-move can still be undone", r.canUndo)
            restored.undo()
            val undone = withTimeout(30_000) { restored.state.first { !it.canUndo && !it.busy } }
            assertTrue(undone.board.contentEquals(turnStart.board))
        }
    }

    @Test
    fun aRestoredGameBetweenTurnsPlaysOn() = runBlocking {
        val board = IntArray(24).also { it[0] = 15; it[12] = -15 } // the opening position
        val saved = GameSnapshot(GameMode.VS_COMPUTER, Opponent.EASY, humanIsWhite = false,
            board = board.toList(), side = 0, dice = null, moves = emptyList())
        afterRestart { restored, _ ->
            restored.restore(saved)
            val r = withTimeout(30_000) { restored.state.first { it.phase == Phase.AwaitingHuman && !it.busy } }
            assertFalse("the bot (White) has opened", r.board.contentEquals(board))
            assertTrue(r.flipped)
            assertEquals(GameMode.VS_COMPUTER, restored.snapshot.value!!.mode)
            assertEquals(1, restored.snapshot.value!!.side)
        }
    }

    @Test
    fun aFinishedGameLeavesNothingToRestore() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.FIRST)
        awaitHumanTurn()
        assertTrue(session.snapshot.value != null)
        session.resign(ResignLevel.MARS)
        awaitState("game over") { it.phase is Phase.GameOver }
        assertEquals(null, session.snapshot.value)
    }

    @Test
    fun aMoveAfterTheBotsTurnCanBeReplayedInAnOrdinaryGame() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.SECOND)
        val s = awaitHumanTurn()
        assertTrue("the bot's opening move is replayable", s.canReplay)
    }

    /** Play legal starts with the preferred die until the turn is complete (or the game ends). */
    private suspend fun playOutTurn() {
        var s = session.state.value
        while (s.phase == Phase.AwaitingHuman && !s.canConfirm) {
            val mask = s.startMaskCombined
            check(mask != 0) { "no legal start on an incomplete turn" }
            val start = lowestBit(mask)
            session.tap(start / 12, start % 12)
            val prev = s
            s = awaitState("the move applied") { it !== prev && !it.busy && (!it.board.contentEquals(prev.board) || it.phase is Phase.GameOver) }
        }
    }

    private fun lowestBit(mask: Int): Int = Integer.numberOfTrailingZeros(mask)
}
