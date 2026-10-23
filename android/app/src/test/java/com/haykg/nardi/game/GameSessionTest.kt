package com.haykg.nardi.game

import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.history.SavedGame
import com.haykg.nardi.review.CounterfactualRunner
import com.haykg.nardi.review.reviewSide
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
    private val saved = java.util.concurrent.CopyOnWriteArrayList<SavedGame>()
    /** Tests that check the live counterfactual turn it on (it loads vzg0 on an engine of its own per game). */
    @Volatile private var liveCounterfactual = false
    private val vzg0 = File(modelsDir, "vzg0.nardiw").path
    private val session = GameSession(
        engine = engine,
        scope = scope,
        modelPath = { name -> File(modelsDir, "$name.nardiw").path },
        pacing = Pacing.NONE,
        onGameFinished = { saved += it },
        clock = { 1_700_000_000_000 },
        counterfactual = { side -> if (liveCounterfactual) CounterfactualRunner(side, { vzg0 }, scope) else null },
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
        // A forced opening turn is auto-played, so the first turn shown can be Black's; the record says who opened.
        assertEquals("White opens pass & play", 0, engine.recordTurn(0).side)
        assertTrue("both players got turns: $sides", 0 in sides && 1 in sides)
    }

    @Test
    fun passAndPlayKeepsWhitesSideWithFlipEachTurnOffAndTurnsAtOnceWhenItIsOn() = runBlocking {
        session.autoFlip = false
        session.newGame(Opponent.MEDIUM, FirstMove.SECOND, GameMode.PASS_AND_PLAY)
        var s = awaitHumanTurn()
        var turns = 0
        while (engine.currentPlayer() != 1) {
            check(++turns < 10) { "Black never got a turn" }
            assertFalse("White's side, whoever moves", s.flipped)
            playOutTurn()
            session.confirm()
            s = awaitState("the next turn") { it.phase == Phase.AwaitingHuman && !it.canConfirm && !it.canUndo && !it.busy }
        }
        assertFalse("Black on move, but the board stays on White's side", s.flipped)
        onUi { session.autoFlip = true }
        awaitState("the board turned to Black") { it.flipped }
        onUi { session.autoFlip = false }
        assertFalse(awaitState("back to White's side") { !it.flipped }.flipped)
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
        // White (you) nearly home; Black still nearly all on its head. (Not all 15: that would
        // count as Black's first move, and the head rule rejects some doubles.) White is not yet
        // bearing off, so its turns offer choices and are not auto-played to the end of the game.
        val board = IntArray(24).also { b ->
            intArrayOf(3, 3, 3, 2, 2, 2).forEachIndexed { i, n -> b[16 + i] = n }; b[12] = -14; b[13] = -1
        }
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
        // A forced opening turn is played automatically, so Black may be the one on move.
        val whiteOffers = engine.currentPlayer() == 0
        val mover = if (whiteOffers) "White" else "Black"
        val other = if (whiteOffers) "Black" else "White"
        session.resign(ResignLevel.OIN)
        val offered = awaitState("the offer pending") { it.pendingResign == ResignLevel.OIN }
        assertTrue(offered.status, offered.status.startsWith("$mover offers to resign"))
        assertFalse(offered.canResign)

        session.respondResign(accept = false)
        val declined = awaitState("the offer declined") { it.pendingResign == null }
        assertEquals(Phase.AwaitingHuman, declined.phase)
        assertEquals("Offer declined — $mover to move.", declined.status)

        session.resign(ResignLevel.MARS)
        awaitState("the offer pending") { it.pendingResign == ResignLevel.MARS }
        session.respondResign(accept = true)
        val over = awaitState("game over") { it.phase is Phase.GameOver }
        assertEquals("$mover offered, so $other wins", !whiteOffers, (over.phase as Phase.GameOver).winnerWhite)
        assertTrue((over.phase as Phase.GameOver).mars)
        assertEquals("$other wins (mars!) by resignation.", over.status)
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
    fun aResignedGameIsSavedWithTheResultAgreedAndTheTurnsPlayed() = runBlocking {
        session.newGame(Opponent.EASY, FirstMove.FIRST)
        awaitHumanTurn()
        playOutTurn()
        session.confirm()
        awaitState("the next turn") { it.phase == Phase.AwaitingHuman && !it.canConfirm && !it.canUndo && !it.busy }
        val record = engine.recordAdr0002()
        session.resign(ResignLevel.MARS)
        awaitState("game over") { it.phase is Phase.GameOver }
        val game = withTimeout(5_000) { while (saved.isEmpty()) kotlinx.coroutines.delay(5); saved.single() }
        assertTrue(game.resigned)
        assertEquals(false, game.winnerWhite)
        assertTrue(game.mars)
        assertFalse(game.seat1Won)
        assertEquals(record, game.turns)
        assertTrue("you and the bot each moved", game.turnCount >= 2)
    }

    @Test
    fun aPassAndPlayGameIsSavedWithNoOpponentAndWhiteAsSeatOne() = runBlocking {
        session.newGame(Opponent.HARD, FirstMove.SECOND, GameMode.PASS_AND_PLAY)
        awaitHumanTurn()
        // Forced opening turns are played automatically, so either side may be on move.
        val whiteResigns = engine.currentPlayer() == 0
        val record = engine.recordAdr0002()
        session.resign(ResignLevel.OIN)
        awaitState("the offer pending") { it.pendingResign == ResignLevel.OIN }
        session.respondResign(accept = true)
        awaitState("game over") { it.phase is Phase.GameOver }
        val game = withTimeout(5_000) { while (saved.isEmpty()) kotlinx.coroutines.delay(5); saved.single() }
        assertEquals(null, game.opponent)
        assertTrue(game.humanIsWhite)
        assertEquals("seat 1 (White) wins iff Black resigned", !whiteResigns, game.seat1Won)
        assertEquals(record, game.turns)
    }

    @Test
    fun gamesNotPlayedFromTheOpeningAreNotSaved() = runBlocking {
        session.startFromPosition(oneFromTheEnd(), Opponent.EASY)
        playToTheEnd()
        session.startTutorial(tourBoard, side = 1)
        awaitHumanTurn()
        assertEquals(emptyList<SavedGame>(), saved.toList())
    }

    @Test
    fun aGameFromTheOpeningFeedsTheCounterfactualAsItIsPlayed() = runBlocking {
        liveCounterfactual = true
        session.newGame(Opponent.EASY, FirstMove.RANDOM)
        playToTheEnd()
        val game = saved.single()
        val live = session.liveCounterfactual!!
        assertTrue("the live rollout covers the saved game", live.covers(game.turnCount, game.reviewSide))
        // The same answer as a rollout of the finished game, fed all at once.
        val fresh = CounterfactualRunner(game.reviewSide, { vzg0 }, scope)
        for (i in 0 until engine.recordCount()) fresh.feed(engine.recordTurn(i))
        fresh.close()
        val want = withTimeout(60_000) { fresh.result() }
        org.junit.Assert.assertNotNull(want)
        assertEquals(want, withTimeout(60_000) { live.result() })
    }

    @Test
    fun leavingAGameInProgressDropsItsCounterfactual() = runBlocking {
        liveCounterfactual = true
        session.newGame(Opponent.EASY, FirstMove.FIRST)
        awaitHumanTurn()
        val live = session.liveCounterfactual!!
        onUi { session.stop() }
        org.junit.Assert.assertNull(withTimeout(30_000) { live.result() })
        assertFalse(live.covers(engine.recordCount(), 0))
    }

    @Test
    fun gamesNotPlayedFromTheOpeningRunNoCounterfactual() = runBlocking {
        liveCounterfactual = true
        session.startFromPosition(oneFromTheEnd(), Opponent.EASY)
        // The last checker's bear-off is usually forced, so the game may already be over.
        awaitState("the game under way") { it.phase == Phase.AwaitingHuman || it.phase is Phase.GameOver }
        org.junit.Assert.assertNull(session.liveCounterfactual)
        session.startTutorial(tourBoard, side = 1)
        awaitHumanTurn()
        org.junit.Assert.assertNull(session.liveCounterfactual)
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
            s = awaitState("the next turn") { (it.phase == Phase.AwaitingHuman && !it.canConfirm && !it.canUndo && !it.busy) || it.phase is Phase.GameOver }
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
            s = awaitState("the move applied") { it !== prev && !it.busy && (!it.board.contentEquals(prev.board) || it.phase is Phase.GameOver) }
        }
    }

    /**
     * Act on the UI thread, as the app does. The session's input guards are plain
     * fields owned by that thread; a tap sent straight from the test thread was
     * occasionally dropped as if an action were still in flight.
     */
    private suspend fun onUi(action: () -> Unit) = kotlinx.coroutines.withContext(ui) { action() }

    private fun lowestBit(mask: Int): Int = Integer.numberOfTrailingZeros(mask)

    /** White (you) one checker from home, any roll bears it off; Black home with one off (an oin). */
    private fun oneFromTheEnd(): IntArray = IntArray(NardiEngine.BOARD_CELLS).also { b ->
        b[23] = 1
        intArrayOf(3, 3, 2, 2, 2, 2).forEachIndexed { i, n -> b[6 + i] = -n }
    }
}
