package com.haykg.nardi.game

import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.engine.NardiStep
import com.haykg.nardi.engine.NardiStrategy
import com.haykg.nardi.history.SavedGame
import com.haykg.nardi.review.CounterfactualRunner
import com.haykg.nardi.ui.Cell
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Bot difficulty, as on iOS (`Opponent` in NardiGame.swift). [uploadKind] is the
 * cloud row's `opponent_kind` (iOS `OpponentKind.bot`); [botModel] its `bot_model`:
 * the net the bot plays with, or "heuristic" for the hand-crafted one.
 */
enum class Opponent(val label: String, val strategy: NardiStrategy, val model: String?, val uploadKind: String) {
    EASY("Easy", NardiStrategy.HEURISTIC, null, "bot_easy"),     // hand-crafted heuristic, no network
    MEDIUM("Medium", NardiStrategy.GREEDY, "mlp", "bot_medium"), // greedy over the small MLP value net
    HARD("Hard", NardiStrategy.LOOKAHEAD, "vzg0", "bot_hard");   // 1-ply lookahead over the ResNet

    val botModel: String get() = model ?: "heuristic"

    companion object {
        /** The opponent stored under [name] ([Opponent.name]); null if none matches. */
        fun named(name: String?): Opponent? = entries.firstOrNull { it.name == name }
    }
}

/** vs a bot, or pass & play between two people on one device (iOS `GameMode`). */
enum class GameMode(val label: String) { VS_COMPUTER("vs Computer"), PASS_AND_PLAY("Pass & Play") }

/** Who takes the **first seat** (White moves first). */
enum class FirstMove(val label: String) { FIRST("First"), SECOND("Second"), RANDOM("Random") }

sealed interface Phase {
    data object Setup : Phase
    /** The engine is working: a bot move, a forced move or a pass (off the UI thread). */
    data object BotThinking : Phase
    data object AwaitingHuman : Phase
    /** [mars] = double win; otherwise oin (single). [resigned]: the loser resigned. */
    data class GameOver(
        val winnerWhite: Boolean,
        val mars: Boolean,
        val humanWon: Boolean,
        val resigned: Boolean = false,
    ) : Phase
}

/** What a player offers to lose by when resigning (iOS `ResignLevel`). */
enum class ResignLevel(val label: String, val isMars: Boolean) {
    OIN("single (oin)", false),
    MARS("mars (double)", true),
}

/** Everything the play screen draws. Board and masks are the engine's, unchanged. */
data class GameState(
    val board: IntArray = IntArray(NardiEngine.BOARD_CELLS),
    val dice: IntArray = intArrayOf(0, 0),
    /** Per die index (engine order), bit row*12+col per legal start. */
    val startMasks: IntArray = intArrayOf(0, 0),
    /** UI preference: true = a tapped checker plays dice[1] first (iOS `tryFirst`). */
    val tryFirst: Boolean = false,
    val humanIsWhite: Boolean = true,
    /** Board drawn from Black's side, so the human's head is top-right. */
    val flipped: Boolean = false,
    val phase: Phase = Phase.Setup,
    val status: String = "",
    /** Index 0 = white, 1 = black. */
    val pips: IntArray = intArrayOf(0, 0),
    val canConfirm: Boolean = false,
    val canUndo: Boolean = false,
    val opponent: Opponent = Opponent.MEDIUM,
    val mode: GameMode = GameMode.VS_COMPUTER,
    /** The checker sliding right now (it is on neither point in [board]); null between hops. */
    val flight: Flight? = null,
    /**
     * A player action or its animation is still in flight: input is ignored until
     * it clears (so taps never queue up double moves).
     */
    val busy: Boolean = false,
    /** Pass & play: the side to move offered this; the opponent accepts or declines. */
    val pendingResign: ResignLevel? = null,
    /** vs the bot: an offer is being judged. */
    val judgingResign: Boolean = false,
    /** The opponent's last move can be shown again (iOS `canReplay`). */
    val canReplay: Boolean = false,
    /** The roll of that move, for the Replay label. */
    val lastMoveDice: IntArray? = null,
    /** Replay is stepping through the move; the board is not the live one. */
    val replaying: Boolean = false,
) {
    /**
     * When Resign is live (iOS `canOffer`). vs the bot the human may resign any time
     * the game is on, even while the bot thinks; in pass & play only on the mover's
     * own settled turn, since the side to move is the one offering.
     */
    val canResign: Boolean get() = pendingResign == null && !judgingResign && when (phase) {
        Phase.BotThinking -> mode == GameMode.VS_COMPUTER
        Phase.AwaitingHuman -> !busy && !replaying
        else -> false
    }

    val whiteOff: Int get() = MoveDisplay.whiteOff(board)
    val blackOff: Int get() = MoveDisplay.blackOff(board)
    /** The die index a tapped checker tries first. */
    val firstDieIndex: Int get() = if (tryFirst) 1 else 0
    val startMaskCombined: Int get() = startMasks[0] or startMasks[1]
}

/**
 * A checker sliding during a move animation (iOS `Flight`), in engine cells.
 * [from] null = entering from off the board (an undone bear-off); [to] null =
 * borne off. [id] grows with every hop, so the UI restarts its slide per hop.
 */
data class Flight(val id: Int, val from: Cell?, val to: Cell?, val white: Boolean)

/**
 * Timing that lets the player follow the engine's moves (iOS NardiGame): the
 * dice settle, then each sub-move slides for [flightMs] with a [hopGapMs] gap,
 * then a short [afterMoveMs] pause. Replay holds the board before the move and
 * after it for [replayHoldMs]. All 0 in tests ([NONE]).
 */
data class Pacing(
    val settleMs: Long,
    val flightMs: Long,
    val hopGapMs: Long,
    val afterMoveMs: Long,
    val afterPassMs: Long,
    val replayHoldMs: Long = 0,
) {
    companion object {
        val DEFAULT = Pacing(settleMs = 250, flightMs = 300, hopGapMs = 55, afterMoveMs = 200, afterPassMs = 400,
            replayHoldMs = 500)
        val NONE = Pacing(0, 0, 0, 0, 0)
    }
}

/**
 * The opponent's last move, kept so Replay can show it again: the board before it,
 * its sub-moves in engine order ({fromRow, fromCol, toRow, toCol}, -1 = off the
 * board), the mover and the roll.
 */
private class LastMove(val before: IntArray, val hops: List<IntArray>, val white: Boolean, val dice: IntArray)

/**
 * One game vs a bot, over one [NardiEngine]. Port of the iOS `NardiGame` play
 * flow (no game logic: the engine owns rules, dice, bots, forced moves and passes;
 * this only sequences calls and publishes state). Every engine call suspends onto
 * the engine's own thread, so the bot's search never runs on [scope]'s (UI) thread.
 * All state changes happen in [scope], so callers on the UI thread see them in order.
 */
class GameSession(
    private val engine: NardiEngine,
    private val scope: CoroutineScope,
    /** Model name (e.g. "vzg0") -> path of its .nardiw file. */
    private val modelPath: suspend (String) -> String?,
    /** Settable, so the animation speed setting applies to the next slide. */
    var pacing: Pacing = Pacing.DEFAULT,
    private val random: Random = Random.Default,
    /** Decides the bot's answer to a resignation offer. */
    private val resignJudge: ResignJudge = BotResignJudge(modelPath),
    /**
     * Called once (on [scope]) when a game played from the opening ends (also by
     * resignation), with the engine's record of it, just before the game-over state
     * is published. Games from a set-up position (tutorial, dev hooks) are not
     * saved: their record can't be replayed from the opening.
     */
    private val onGameFinished: (SavedGame) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Makes the review's counterfactual rollout for a game from the opening, given
     * the reviewed side (0 white, 1 black); null runs none. It is fed every turn as
     * the engine records it and closed when the game ends (iOS `NardiGame.counterfactual`).
     */
    private val counterfactual: (reviewSide: Int) -> CounterfactualRunner? = { null },
) : AutoCloseable {
    private val _state = MutableStateFlow(GameState())
    val state: StateFlow<GameState> = _state.asStateFlow()

    private var loop: Job? = null

    /**
     * The current (or just finished) game's live counterfactual, if it runs one: only
     * games from the opening, which are the ones saved and reviewed.
     */
    var liveCounterfactual: CounterfactualRunner? = null
        private set
    /** Turns of the engine's record handed to [liveCounterfactual] so far. */
    private var counterfactualFed = 0

    /**
     * Pass & play: the board turns to whoever is on move (iOS `BoardFlip.auto`).
     * Changing it re-orients the board at once.
     */
    var autoFlip: Boolean = true
        set(value) {
            field = value
            if (isPassAndPlay && _state.value.phase == Phase.AwaitingHuman) {
                _state.update { it.copy(flipped = desiredFlip(it)) }
            }
        }

    /** The mover's head sits top-right: vs the bot always the human's; in pass & play the mover's, if [autoFlip]. */
    private fun desiredFlip(s: GameState) =
        if (s.mode == GameMode.PASS_AND_PLAY) autoFlip && !whiteToMove else !s.humanIsWhite

    private val _snapshot = MutableStateFlow<GameSnapshot?>(null)
    /**
     * The game in progress as of its last settled moment (the turn start plus the
     * sub-moves played since), for surviving process death; null when no game is
     * in progress. See [restore].
     */
    val snapshot: StateFlow<GameSnapshot?> = _snapshot.asStateFlow()

    /**
     * A new game. Pass & play ignores [opponent] and [first]: both seats are people,
     * White opens, and the board turns to whoever is on move.
     */
    fun newGame(opponent: Opponent, first: FirstMove, mode: GameMode = GameMode.VS_COMPUTER) {
        val humanIsWhite = mode == GameMode.PASS_AND_PLAY ||
            first == FirstMove.FIRST || (first == FirstMove.RANDOM && random.nextBoolean())
        fromOpening = true
        start(mode, opponent, humanIsWhite, position = { engine.reset() })
    }

    /** The game began at the opening position, so its record replays from there (see [GameSnapshot.record]). */
    private var fromOpening = false

    /**
     * A game vs [opponent] from [board] (engine cell order, +white / -black) with
     * White, the human, to roll. Used by the `--game-mid` dev hook.
     */
    fun startFromPosition(board: IntArray, opponent: Opponent, mode: GameMode = GameMode.VS_COMPUTER) {
        fromOpening = false
        start(mode, opponent, humanIsWhite = true, position = { engine.setPosition(board, 0) })
    }

    /**
     * The quick tour's game (iOS `setupTutorial`): the human plays White from
     * [board] (engine cell order) with [side] to move (0 white, 1 black); Black is
     * the engine's random player, so with Black to move it opens with a real move
     * the human can replay. Nothing about a tutorial game is kept.
     */
    fun startTutorial(board: IntArray, side: Int) {
        fromOpening = false
        start(GameMode.VS_COMPUTER, Opponent.MEDIUM, humanIsWhite = true, botOverride = NardiStrategy.RANDOM,
            position = { engine.setPosition(board, side) })
    }

    /**
     * Carry on a game from a [snapshot] (on a fresh engine, e.g. after process
     * death): the same position, side and mode, and the engine's game record
     * rebuilt from [GameSnapshot.record] when there is one. A human turn resumes
     * with the same dice and the sub-moves already played (still undoable);
     * otherwise the engine plays on from there.
     */
    fun restore(snapshot: GameSnapshot) {
        val board = snapshot.board.toIntArray()
        fromOpening = snapshot.record != null
        start(snapshot.mode, snapshot.opponent, snapshot.humanIsWhite,
            position = {
                // White always opens, so the record replays with White first.
                val rebuilt = snapshot.record?.let { engine.recordRebuild(it, 0) } == true &&
                    engine.board().contentEquals(board) && engine.currentPlayer() == snapshot.side
                if (!rebuilt) {
                    fromOpening = false // the record could not be replayed: carry on from the position alone
                    engine.setPosition(board, snapshot.side)
                }
            },
            resume = resume@{
                val dice = snapshot.dice ?: return@resume runEngine()
                if (engine.setDice(dice[0], dice[1]) <= 0) return@resume runEngine()
                turnStart = board.copyOf()
                for (m in snapshot.moves.chunked(3)) {
                    if (!engine.humanSelect(m[0], m[1]) || !engine.humanMoveDie(m[2])) break
                    playedMoves += m
                }
                refresh()
                beginHumanTurn(keepMoves = true)
            })
    }

    private fun start(
        mode: GameMode,
        opponent: Opponent,
        humanIsWhite: Boolean,
        botOverride: NardiStrategy? = null,
        position: suspend () -> Unit,
        resume: suspend () -> Unit = { runEngine() },
    ) {
        loop?.cancel()
        unsaved = true
        acting = false
        replaying = false
        lastMove = null
        liveCounterfactual?.cancel() // no-op once the last game ended: its answer may still be wanted
        liveCounterfactual = null
        counterfactualFed = 0
        loop = scope.launch {
            // The human's head sits top-right: flip iff the human is Black.
            _state.value = GameState(humanIsWhite = humanIsWhite, flipped = !humanIsWhite,
                phase = Phase.BotThinking, opponent = opponent, mode = mode)
            if (mode == GameMode.PASS_AND_PLAY) {
                engine.configurePlayers(NardiStrategy.HUMAN, NardiStrategy.HUMAN)
            } else {
                if (botOverride == null) opponent.model?.let { name ->
                    val path = modelPath(name)
                    if (path == null || !engine.loadModel(path)) {
                        _state.update { it.copy(status = "Model $name missing") }
                    }
                }
                val bot = botOverride ?: opponent.strategy
                engine.configurePlayers(
                    if (humanIsWhite) NardiStrategy.HUMAN else bot,
                    if (humanIsWhite) bot else NardiStrategy.HUMAN,
                )
            }
            position()
            // White always opens, and the reviewed side is the player (White in pass & play).
            if (fromOpening) liveCounterfactual = counterfactual(if (mode == GameMode.PASS_AND_PLAY || humanIsWhite) 0 else 1)
            syncRecord() // a restored game's rebuilt record
            refresh()
            resume()
        }
    }

    /** Hand [liveCounterfactual] the turns the engine has recorded since the last sync. */
    private suspend fun syncRecord() {
        val cf = liveCounterfactual ?: return
        val n = engine.recordCount()
        while (counterfactualFed < n) cf.feed(engine.recordTurn(counterfactualFed++))
    }

    /** Sub-moves played this turn and not undone, as (row, col, die) (drives Undo and the snapshot). */
    private val playedMoves = mutableListOf<Int>()
    private val subMoves get() = playedMoves.size / 3
    /** An input action is in flight; further taps wait for it (no queued double moves). */
    private var acting = false
    /** Replay is showing the last move; input waits until it is done. */
    private var replaying = false
    private var lastMove: LastMove? = null
    /** This game has not been handed to [onGameFinished] yet (only games [fromOpening] are). */
    private var unsaved = false

    /** Run a human action, one at a time, only on the human's turn. */
    private fun act(block: suspend () -> Unit) {
        val s = _state.value
        if (s.phase != Phase.AwaitingHuman || acting || replaying || s.pendingResign != null || s.judgingResign) return
        acting = true
        _state.update { it.copy(busy = true) }
        loop = scope.launch {
            try { block() } finally {
                acting = false
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Leave the game (quit to the menu): stop the engine loop so nothing changes behind the menu. */
    fun stop() {
        loop?.cancel()
        liveCounterfactual?.cancel() // an abandoned game; no-op once it ended
        acting = false
        replaying = false
        _snapshot.value = null
        _state.update { it.copy(phase = Phase.Setup, canConfirm = false, canUndo = false, canReplay = false,
            replaying = false, flight = null) }
    }

    /**
     * Show the opponent's last move again (iOS `replayLastMove`): back to the board
     * before it, a pause, the same hop-by-hop slides, then the live board. Only
     * before the human has moved this turn.
     */
    fun replayLastMove() {
        val lm = lastMove
        if (lm == null || !_state.value.canReplay || acting || replaying) return
        replaying = true
        val live = _state.value.board
        loop = scope.launch {
            try {
                _state.update { it.copy(board = lm.before, replaying = true, canReplay = false, canUndo = false) }
                delay(pacing.replayHoldMs)
                animateHops(lm.before, lm.hops, lm.white, settle = null)
                delay(pacing.replayHoldMs)
            } finally {
                // Restore the live board unless a new game (or Quit) replaced this one meanwhile.
                if (lastMove === lm && _state.value.replaying) {
                    replaying = false
                    _state.update {
                        it.copy(board = live, flight = null, replaying = false, busy = false,
                            canReplay = it.phase == Phase.AwaitingHuman)
                    }
                }
            }
        }
    }

    /**
     * Offer to resign at [level]. vs the bot it answers at once ([resignJudge]); in
     * pass & play the opponent accepts or declines with [respondResign].
     */
    fun resign(level: ResignLevel) {
        val s = _state.value
        if (!s.canResign) return
        if (isPassAndPlay) {
            _state.update {
                it.copy(pendingResign = level,
                    status = "${mover()} offers to resign — ${level.label}. Opponent: accept or decline?")
            }
            return
        }
        _state.update { it.copy(judgingResign = true) }
        scope.launch {
            val humanWhite = s.humanIsWhite
            val accepted = level.isMars || runCatching {
                resignJudge.botAccepts(engine.board(), botWhite = !humanWhite, turnComplete = engine.turnIsComplete())
            }.getOrDefault(true)
            if (_state.value.phase is Phase.GameOver || _state.value.phase == Phase.Setup) return@launch
            if (accepted) {
                acceptResign(level, offererWhite = humanWhite)
            } else {
                _state.update { it.copy(judgingResign = false, status = "Computer declined your ${level.label} offer — play on.") }
            }
        }
    }

    /** Pass & play: the opponent accepts or declines the pending offer. */
    fun respondResign(accept: Boolean) {
        val level = _state.value.pendingResign ?: return
        if (accept) {
            acceptResign(level, offererWhite = whiteToMove)
        } else {
            _state.update { it.copy(pendingResign = null, status = "Offer declined — ${mover()} to move.") }
        }
    }

    /** The offerer loses at [level]; any engine work in flight is dropped. */
    private fun acceptResign(level: ResignLevel, offererWhite: Boolean) {
        loop?.cancel()
        acting = false
        _snapshot.value = null
        // The record holds every turn synced so far; a turn the bot was still playing may be
        // missing from the rollout, and then the review runs it again (covers() is false).
        liveCounterfactual?.close()
        val winnerWhite = !offererWhite
        // The record holds the confirmed turns; the resigned turn's sub-moves are not part of it.
        // Not on `loop`: starting the next game must not cancel the save.
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            save(winnerWhite, level.isMars, resigned = true)
        }
        val tag = if (level.isMars) " (mars!)" else ""
        val humanWon = !isPassAndPlay && winnerWhite == _state.value.humanIsWhite
        val message = when {
            isPassAndPlay -> (if (winnerWhite) "White" else "Black") + " wins$tag by resignation."
            humanWon -> "You win!$tag"
            else -> "Computer wins$tag — you resigned."
        }
        _state.update {
            it.copy(phase = Phase.GameOver(winnerWhite, level.isMars, humanWon, resigned = true),
                pendingResign = null, judgingResign = false, busy = false, flight = null,
                canConfirm = false, canUndo = false, status = message)
        }
    }

    override fun close() {
        liveCounterfactual?.cancel()
        resignJudge.close()
    }

    /**
     * Click-to-move (iOS `tap`): the tapped checker plays the preferred die
     * ([GameState.tryFirst]), or the other die when the preferred one can't start
     * there. A point with no legal start for either die is ignored.
     */
    fun tap(row: Int, col: Int) = act {
        val s = _state.value
        val idx = MoveDisplay.pickDie(s.startMasks, s.firstDieIndex, row, col) ?: return@act
        val white = engine.sign() > 0
        if (!engine.humanSelect(row, col) || !engine.humanMoveDie(idx)) {
            _state.update { it.copy(status = "Illegal move.") }
            return@act
        }
        animateLastMove(s.board, white)
        playedMoves += listOf(row, col, idx)
        if (engine.isTerminal()) { refresh(); finish(); return@act } // a game-ending move needs no confirm
        updateTurnControls()
    }

    /** Tapping the dice swaps which die a tapped checker plays first (UI only). */
    fun toggleDice() = act { _state.update { it.copy(tryFirst = !it.tryFirst) } }

    /** Take back the last sub-move of this turn. */
    fun undo() = act {
        val white = engine.sign() > 0
        if (subMoves == 0 || !engine.humanUndo()) return@act
        animateLastMove(_state.value.board, white) // slide the checker back
        repeat(3) { playedMoves.removeAt(playedMoves.lastIndex) }
        updateTurnControls()
    }

    /** End the turn; only once it is complete. Then the bot moves. */
    fun confirm() = act {
        if (!_state.value.canConfirm || !engine.confirmTurn()) return@act
        runEngine()
    }

    /** Board, highlights and Undo/Confirm after a sub-move or undo, in one state update. */
    private suspend fun updateTurnControls() {
        saveSnapshot()
        val complete = engine.turnIsComplete()
        refresh { s ->
            s.copy(canConfirm = complete, canUndo = subMoves > 0, canReplay = lastMove != null && subMoves == 0,
                status = if (complete) "Turn complete — tap Confirm (or Undo to revise)."
                else "${mover()} to move — dice ${s.dice[0]}-${s.dice[1]}.")
        }
    }

    /** Advance the engine until the human must move or the game ends. */
    private suspend fun runEngine() {
        while (true) {
            _state.update { it.copy(phase = Phase.BotThinking, canConfirm = false, canUndo = false, canReplay = false) }
            saveSnapshot(humanTurn = false)
            val moverWhite = engine.currentPlayer() == 0
            val before = _state.value.board
            val step = engine.advance()
            syncRecord() // a confirmed, bot, forced or passed turn is now in the record
            // A bot move is shown hop by hop below, so the drawn board stays as it was for now.
            refresh(board = if (step == NardiStep.BOT_MOVED) before else null)
            when (step) {
                NardiStep.GAME_OVER -> { finish(); return }
                NardiStep.AWAITING_HUMAN -> { beginHumanTurn(); return }
                NardiStep.ERROR -> { _state.update { it.copy(status = "Engine error: ${engine.lastError()}") }; return }
                NardiStep.TURN_PASSED -> {
                    _state.update { it.copy(status = "No legal moves — passing.") }
                    delay(pacing.afterPassMs)
                }
                NardiStep.BOT_MOVED -> {
                    val d = _state.value.dice
                    val human = isPassAndPlay || moverWhite == _state.value.humanIsWhite
                    _state.update {
                        it.copy(status = if (human) "Auto-played ${d[0]}-${d[1]}…" else "Opponent played ${d[0]}-${d[1]}…")
                    }
                    delay(pacing.settleMs)
                    val move = animateLastMove(before, moverWhite)
                    // Replay offers the opponent's moves (in pass & play, the forced ones).
                    if (!human || isPassAndPlay) lastMove = move
                    delay(pacing.afterMoveMs)
                }
            }
        }
    }

    private val isPassAndPlay get() = _state.value.mode == GameMode.PASS_AND_PLAY

    /** Who is on move, as the status line names them: "You", or the colour in pass & play. */
    private fun mover() = if (!isPassAndPlay) "You" else if (whiteToMove) "White" else "Black"
    private var whiteToMove = true

    private suspend fun beginHumanTurn(keepMoves: Boolean = false) {
        if (!keepMoves) playedMoves.clear()
        whiteToMove = engine.currentPlayer() == 0
        saveSnapshot()
        // A restored turn may already have sub-moves on the board, even a complete turn.
        val complete = playedMoves.isNotEmpty() && engine.turnIsComplete()
        val d = _state.value.dice
        _state.update {
            it.copy(phase = Phase.AwaitingHuman, tryFirst = false, canConfirm = complete, canUndo = subMoves > 0,
                busy = false, canReplay = lastMove != null && subMoves == 0, lastMoveDice = lastMove?.dice,
                // The mover's head sits top-right (iOS desiredFlip).
                flipped = desiredFlip(it),
                status = if (complete) "Turn complete — tap Confirm (or Undo to revise)."
                else "${mover()} to move — dice ${d[0]}-${d[1]}.")
        }
    }

    /**
     * Record the game as it stands. [humanTurn]: the human is on move with the dice
     * shown, so a restore resumes that roll; otherwise the engine is to roll next.
     */
    private suspend fun saveSnapshot(humanTurn: Boolean = true) {
        val s = _state.value
        val board = if (humanTurn) turnStartBoard() else engine.board()
        _snapshot.value = GameSnapshot(
            mode = s.mode, opponent = s.opponent, humanIsWhite = s.humanIsWhite,
            board = board.toList(),
            side = if (humanTurn) (if (whiteToMove) 0 else 1) else engine.currentPlayer(),
            dice = if (humanTurn) s.dice.toList() else null,
            moves = if (humanTurn) playedMoves.toList() else emptyList(),
            record = if (fromOpening) runCatching { engine.recordAdr0002() }.getOrNull() else null,
        )
    }

    /** The board at the start of this human turn: undo the sub-moves played since, on paper. */
    private var turnStart: IntArray = IntArray(NardiEngine.BOARD_CELLS)
    private suspend fun turnStartBoard(): IntArray {
        if (playedMoves.isEmpty()) turnStart = engine.board()
        return turnStart
    }

    /**
     * Hand a finished game from the opening to [onGameFinished], once. Everything
     * but the record is captured before the first suspension, and the record is one
     * engine call, so a new game started right after can't change what is saved.
     */
    private suspend fun save(winnerWhite: Boolean, mars: Boolean, resigned: Boolean) {
        if (!unsaved || !fromOpening) return
        unsaved = false
        val s = _state.value
        val opponent = if (isPassAndPlay) null else s.opponent.name
        val date = clock()
        onGameFinished(SavedGame.fromEngine(engine, opponent, s.humanIsWhite, date, winnerWhite = winnerWhite,
            mars = mars, resigned = resigned))
    }

    private suspend fun finish() {
        _snapshot.value = null
        syncRecord() // a game-ending sub-move is recorded at once
        liveCounterfactual?.close() // the record is final: the rollout plays out its own tail
        // After the game ends the loser is to move.
        val whiteWon = engine.currentPlayer() == 1
        val mars = engine.winnerResult() == 2
        val humanWon = whiteWon == _state.value.humanIsWhite
        save(whiteWon, mars, resigned = false)
        val tag = if (mars) " (mars!)" else ""
        val message = when {
            isPassAndPlay -> (if (whiteWon) "White" else "Black") + " wins$tag!"
            humanWon -> "You win!$tag"
            else -> "Computer wins$tag."
        }
        _state.update {
            it.copy(phase = Phase.GameOver(whiteWon, mars, humanWon), canConfirm = false, canUndo = false,
                busy = false, status = message)
        }
    }

    private var flightSeq = 0

    /**
     * Slide the last move command's sub-moves (the engine's move log) one at a time
     * from the drawn [before] board, then settle on the engine's board. Pure
     * display: it changes no engine state (iOS `runFlights`).
     */
    private suspend fun animateLastMove(before: IntArray, moverWhite: Boolean): LastMove {
        val hops = (0 until maxOf(0, engine.moveCount())).map { engine.getMove(it) }
        // One mover per turn (no hitting in nardi): its colour is on the first source point.
        val firstFrom = hops.firstOrNull { it[0] >= 0 && before[it[0] * 12 + it[1]] != 0 }
        val white = firstFrom?.let { before[it[0] * 12 + it[1]] > 0 } ?: moverWhite
        animateHops(before, hops, white, settle = engine.board())
        return LastMove(before, hops, white, _state.value.dice)
    }

    /** Slide [hops] one at a time from [before], then show [settle] (or leave the last frame). */
    private suspend fun animateHops(before: IntArray, hops: List<IntArray>, white: Boolean, settle: IntArray?) {
        _state.update { it.copy(busy = true) }
        val shown = MoveDisplay.slideHops(before, hops, white, pacing, nextId = { ++flightSeq }) { board, flight ->
            _state.update { it.copy(board = board, flight = flight) }
        }
        _state.update { it.copy(board = settle ?: shown, flight = null) }
    }

    /** Re-read what is drawn from the engine; [board] overrides the drawn board (mid-animation). */
    private suspend fun refresh(board: IntArray? = null, also: (GameState) -> GameState = { it }) {
        val board = board ?: engine.board()
        val dice = runCatching { engine.dice() }.getOrElse { intArrayOf(0, 0) } // none before the first roll
        val masks = MoveDisplay.startMasks(engine.startsMask(0), engine.startsMask(1))
        val pips = engine.pipCounts()
        _state.update { also(it.copy(board = board, dice = dice, startMasks = masks, pips = pips)) }
    }
}
