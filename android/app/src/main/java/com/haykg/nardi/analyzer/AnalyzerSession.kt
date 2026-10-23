package com.haykg.nardi.analyzer

import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.game.Flight
import com.haykg.nardi.game.Pacing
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

/** Everything the analyzer screen draws. Board, dice, masks and eval are the engine's, unchanged. */
data class AnalyzerState(
    /** An analysis is open (false before the first start and after [AnalyzerSession.stop]). */
    val active: Boolean = false,
    /** Opened from a game review ("Open in Analyzer"): no position editing. */
    val review: Boolean = false,
    val board: IntArray = IntArray(NardiEngine.BOARD_CELLS),
    /** Drawn from Black's side: the side on move has its head top-right. */
    val flipped: Boolean = false,
    /** Side to move on the line: 0 white, 1 black. */
    val side: Int = 0,
    /** The side the eval is pinned to (chosen at setup, or the reviewed side). */
    val anchor: Int = 0,
    /** The dice in engine order (the applied roll once [diceApplied]). */
    val dice: IntArray = intArrayOf(3, 3),
    val diceApplied: Boolean = false,
    /** Per die index, bit row*12+col per legal start. */
    val startMasks: IntArray = intArrayOf(0, 0),
    /** UI preference: true = a tapped checker plays dice[1] first. */
    val tryFirst: Boolean = false,
    val movedThisTurn: Boolean = false,
    val canConfirm: Boolean = false,
    val canUndo: Boolean = false,
    /** The applied roll has no legal move: Pass. */
    val noLegalMoves: Boolean = false,
    val isTerminal: Boolean = false,
    /** The position's eval in the [anchor] frame, [-2, +2]; null without a model. */
    val eval: Float? = null,
    /** Index 0 = white, 1 = black. */
    val pips: IntArray = intArrayOf(0, 0),
    /** A review line with the game's rolls: the "Dice from game" toggle shows. */
    val hasGameDice: Boolean = false,
    val useGameDice: Boolean = false,
    /** The confirmed position is still the game's (refreshed at turn boundaries only). */
    val onGameLine: Boolean = false,
    /** The game has a next move from here (refreshed with [onGameLine]). */
    val gameMoveAhead: Boolean = false,
    val status: String = "",
    /** The checker sliding right now (on neither point in [board]). */
    val flight: Flight? = null,
    /** An action or its animation is in flight: input is ignored until it clears. */
    val busy: Boolean = false,
    /** Bumped by every fresh roll (Roll random, a new turn's free roll), for the dice toss. */
    val rollSeq: Int = 0,
) {
    val firstDieIndex: Int get() = if (tryFirst) 1 else 0
    val startMaskCombined: Int get() = startMasks[0] or startMasks[1]
    val whiteOff: Int get() = 15 - board.filter { it > 0 }.sum()
    val blackOff: Int get() = 15 + board.filter { it < 0 }.sum()
    /** The +/- steppers are off: locked to the game's dice, a checker moved, or game over. */
    val diceLocked: Boolean get() = useGameDice || movedThisTurn || isTerminal
    /** Roll random is off: a checker moved, or game over. */
    val rollLocked: Boolean get() = movedThisTurn || isTerminal
    /** "Next" can replay the game's move: on the game line, at a clean turn start. */
    val canFollowGame: Boolean get() = active && !movedThisTurn && !isTerminal && onGameLine && gameMoveAhead
    /** The engine die index shown in display slot [slot] (0 = tried first). */
    fun dieIndex(slot: Int): Int = if (slot == 0) firstDieIndex else 1 - firstDieIndex

    override fun toString() = "AnalyzerState(active=$active side=$side anchor=$anchor dice=${dice.toList()} " +
        "applied=$diceApplied masks=${startMasks.toList()} moved=$movedThisTurn canConfirm=$canConfirm " +
        "canUndo=$canUndo pass=$noLegalMoves terminal=$isTerminal eval=$eval gameDice=$hasGameDice/$useGameDice " +
        "onLine=$onGameLine ahead=$gameMoveAhead busy=$busy status='$status' board=${board.toList()})"
}

/**
 * Hands-on analysis over the engine's analyzer line (port of the iOS `AnalyzeGame`
 * analysis half): set the dice, play moves by hand, confirm, pass, undo a sub-move
 * or back across confirmed turns, and (from a review) follow the game's own dice
 * and moves. The line itself (dice, snapshots, the game-dice script, the anchored
 * eval) is the engine's (`nardi_line_*`); this only sequences calls, animates the
 * engine's move log and publishes state.
 *
 * [line] holds the live position; [evalEngine] (res2, loaded on first use)
 * computes the displayed eval. Each is used only through its own engine thread.
 * All state changes happen in [scope] (the UI), one action at a time.
 */
class AnalyzerSession(
    private val line: NardiEngine,
    private val evalEngine: NardiEngine,
    private val scope: CoroutineScope,
    /** Model name (e.g. "res2") -> path of its .nardiw file. */
    private val modelPath: suspend (String) -> String?,
    var pacing: Pacing = Pacing.DEFAULT,
    private val random: Random = Random.Default,
) {
    private val _state = MutableStateFlow(AnalyzerState())
    val state: StateFlow<AnalyzerState> = _state.asStateFlow()

    private var job: Job? = null
    private var acting = false
    private var evalModelLoaded = false

    /**
     * Free analysis of [board] with [side] to move; the eval is pinned to [side].
     * [dice]: the roll to apply first (default: the dice set last, 3-3 at first).
     */
    fun start(board: IntArray, side: Int, dice: IntArray? = null) = begin(review = false, dice) {
        line.lineStart(board, side, side)
        _state.update { it.copy(status = "Set the dice, then play a move.") }
    }

    /**
     * Open on a review position (iOS `openForReview`): [side] moves here, the eval
     * is pinned to [anchor] (the reviewed player). With [gameDice] (the game's rolls
     * from here, aligned with [gameBoards], its positions from here) the dice follow
     * the game by default and can be unlocked to explore freely.
     */
    fun openForReview(board: IntArray, side: Int, anchor: Int, gameDice: List<IntArray>, gameBoards: List<IntArray>) =
        begin(review = true, dice = null) {
            line.lineStart(board, side, anchor)
            if (gameDice.isNotEmpty()) line.lineSetGameScript(gameDice, gameBoards)
            val has = line.lineHasGameDice()
            _state.update {
                it.copy(hasGameDice = has, useGameDice = has && line.lineUseGameDice(),
                    status = if (has) "Following the game's dice — toggle off to explore freely."
                    else "Explore — change the dice or play a move.")
            }
        }

    /** Leave the analyzer: drop anything in flight. */
    fun stop() {
        job?.cancel()
        acting = false
        _state.update { it.copy(active = false, busy = false, flight = null) }
    }

    private fun begin(review: Boolean, dice: IntArray?, setup: suspend () -> Unit) {
        job?.cancel()
        acting = true
        val dice = dice ?: _state.value.dice
        _state.value = AnalyzerState(dice = dice, review = review, busy = true)
        job = scope.launch {
            try {
                if (!evalModelLoaded) {
                    evalModelLoaded = modelPath("res2")?.let { evalEngine.loadModel(it) } == true
                }
                setup()
                val side = line.lineSide()
                _state.update { it.copy(active = true, side = side, anchor = line.lineAnchor(), flipped = side == 1) }
                refreshBoard()
                refreshGameLine()
                applyDice()
            } finally {
                acting = false
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Run an action, one at a time, only while an analysis is open. */
    private fun act(block: suspend () -> Unit) {
        if (!_state.value.active || acting) return
        acting = true
        _state.update { it.copy(busy = true) }
        job = scope.launch {
            try { block() } finally {
                acting = false
                _state.update { it.copy(busy = false) }
            }
        }
    }

    // Dice

    /** Display slot [slot]'s die up or down by [delta] (1..6), then re-apply (free dice, turn start only). */
    fun stepDie(slot: Int, delta: Int) = act {
        val s = _state.value
        if (s.diceLocked) return@act
        val d = s.dice.copyOf()
        val i = s.dieIndex(slot)
        d[i] = (d[i] + delta).coerceIn(1, 6)
        _state.update { it.copy(dice = d) }
        applyDice()
    }

    /** Roll random: exploring freely, so the game-dice follow is unlocked first. */
    fun randomizeDice() = act {
        if (_state.value.rollLocked) return@act
        if (_state.value.useGameDice && line.lineSetUseGameDice(false)) _state.update { it.copy(useGameDice = false) }
        rollFree()
        applyDice()
    }

    /** Lock the dice to the reviewed game's roll at this turn, or free them. */
    fun setUseGameDice(on: Boolean) = act {
        val s = _state.value
        if (s.movedThisTurn || !s.hasGameDice || !line.lineSetUseGameDice(on)) return@act
        _state.update { it.copy(useGameDice = on) }
        applyDice()
    }

    /** Tapping the dice swaps which die a tapped checker plays first (UI only). */
    fun toggleTryFirst() = act {
        val s = _state.value
        if (s.diceApplied && !s.canConfirm) _state.update { it.copy(tryFirst = !it.tryFirst) }
    }

    private fun rollFree() {
        val d = intArrayOf(random.nextInt(1, 7), random.nextInt(1, 7))
        _state.update { it.copy(dice = d, rollSeq = it.rollSeq + 1) }
    }

    /**
     * Apply the dice on the line: the game's roll at this turn while locked, else
     * the chosen ones. Past the game's recorded moves the lock is dropped and the
     * player carries on with their own dice; returns true then (the status says so).
     */
    private suspend fun applyDice(): Boolean {
        val s = _state.value
        if (s.isTerminal) return false
        val n = line.lineSetDice(s.dice[0], s.dice[1])
        if (n == NardiEngine.LINE_SCRIPT_EXHAUSTED) {
            line.lineSetUseGameDice(false)
            _state.update { it.copy(useGameDice = false) }
            applyDice()
            _state.update { it.copy(status = "Past the game's moves — playing on with your own dice.") }
            return true
        }
        if (n < 0) return false
        val applied = line.lineDice()
        val masks = masks()
        val eval = eval()
        _state.update {
            it.copy(dice = applied, diceApplied = true, noLegalMoves = n == 0, startMasks = masks, eval = eval,
                canConfirm = false, status = if (n == 0) "No legal move for ${applied[0]}-${applied[1]}. Tap Pass."
                else "${name(it.side)} to move — ${applied[0]}-${applied[1]}.")
        }
        return false
    }

    // Moves

    /** Click-to-move, as in play: the preferred die first, else the other; no legal start = ignored. */
    fun tap(row: Int, col: Int) = act {
        val s = _state.value
        if (!s.diceApplied || s.noLegalMoves || s.canConfirm) return@act
        val bit = 1 shl (row * 12 + col)
        val first = s.firstDieIndex
        val idx = when {
            s.startMasks[first] and bit != 0 -> first
            s.startMasks[1 - first] and bit != 0 -> 1 - first
            else -> return@act
        }
        if (!line.humanSelect(row, col) || !line.humanMoveDie(idx)) {
            _state.update { it.copy(status = "Illegal move.") }
            return@act
        }
        _state.update { it.copy(movedThisTurn = true, canUndo = true) }
        animateLastMove(s.board, white = s.side == 0)
        // Bearing off the last checker ends the line at once: nothing to confirm, Back still works.
        val terminal = line.isTerminal()
        val complete = !terminal && line.turnIsComplete()
        val masks = if (terminal) intArrayOf(0, 0) else masks()
        val eval = eval()
        _state.update {
            it.copy(startMasks = masks, canConfirm = complete, eval = eval, isTerminal = terminal,
                status = when {
                    terminal -> "Position is terminal. Back to continue."
                    complete -> "Move complete — Confirm to switch sides (or Back)."
                    else -> it.status
                })
        }
    }

    /** Back: a sub-move of this turn, else across the last confirmed turn (its snapshot). */
    fun undo() = act {
        val s = _state.value
        when (line.lineUndo()) {
            NardiEngine.LINE_SUBMOVE -> {
                animateLastMove(s.board, white = s.side == 0)
                val masks = masks()
                val eval = eval()
                val moved = line.lineMovedThisTurn()
                val canUndo = line.lineCanUndo()
                _state.update {
                    it.copy(startMasks = masks, canConfirm = false, eval = eval, movedThisTurn = moved, isTerminal = false,
                        canUndo = canUndo, status = "${name(it.side)} to move — ${it.dice[0]}-${it.dice[1]}.")
                }
            }
            NardiEngine.LINE_TURN -> {
                val dice = line.lineDice() // that turn's own roll, not yet applied
                newTurn(terminal = false)
                _state.update { it.copy(dice = dice) }
                applyDice()
                _state.update { it.copy(status = "Stepped back — ${name(it.side)} to move.") }
            }
        }
    }

    /** End the complete turn; the other side is on move with a fresh roll (or the game's). */
    fun confirm() = act {
        if (!_state.value.canConfirm || !line.lineConfirm()) return@act
        nextTurn(status = null)
    }

    /** No legal move for the roll: switch sides without moving (undoable). */
    fun pass() = act {
        val s = _state.value
        if (!s.diceApplied || !s.noLegalMoves || !line.linePass()) return@act
        nextTurn(status = "Passed — ")
    }

    /** "Next": replay the move the game actually made here, animated like any move. */
    fun followGame() = act {
        val s = _state.value
        if (!s.canFollowGame) return@act
        when (line.lineFollowGame()) {
            NardiEngine.LINE_PASSED -> {
                newTurn(terminal = false)
                applyDice()
                _state.update { it.copy(status = "Following the game (pass) — ${name(it.side)} to move.") }
            }
            NardiEngine.LINE_TURN -> {
                animateLastMove(s.board, white = s.side == 0)
                nextTurn(status = "Following the game — ")
            }
            else -> _state.update { it.copy(status = "Couldn't replay the game's move.") }
        }
    }

    /** After a turn ended on the line: the next side, a fresh roll (unless following the game). */
    private suspend fun nextTurn(status: String?) {
        val terminal = line.isTerminal()
        newTurn(terminal)
        if (!terminal) {
            if (!_state.value.useGameDice) rollFree()
            if (applyDice()) return
        }
        _state.update {
            it.copy(status = when {
                terminal -> "Position is terminal. Back to continue."
                else -> (status ?: "") + "${name(it.side)} to move."
            })
        }
    }

    /** Settle on a turn boundary: side, orientation, board, flags and eval from the line. */
    private suspend fun newTurn(terminal: Boolean) {
        val side = line.lineSide()
        val canUndo = line.lineCanUndo()
        _state.update {
            it.copy(side = side, flipped = side == 1, movedThisTurn = false, tryFirst = false, diceApplied = false,
                noLegalMoves = false, canConfirm = false, startMasks = intArrayOf(0, 0), isTerminal = terminal,
                canUndo = canUndo, flight = null)
        }
        refreshBoard()
        refreshGameLine()
        val eval = eval()
        _state.update { it.copy(eval = eval) }
    }

    private suspend fun refreshBoard() {
        val board = line.board()
        val pips = line.pipCounts()
        _state.update { it.copy(board = board, pips = pips) }
    }

    private suspend fun refreshGameLine() {
        val on = line.lineOnGameLine()
        val ahead = line.lineCanFollowGame()
        _state.update { it.copy(onGameLine = on, gameMoveAhead = ahead) }
    }

    private suspend fun masks() = intArrayOf(line.startsMask(0), line.startsMask(1)).map { maxOf(0, it) }.toIntArray()

    /** The displayed eval in the anchor frame: exact when terminal, else res2's; null when unavailable. */
    private suspend fun eval(): Float? = runCatching { line.lineEval(evalEngine) }.getOrNull()

    private fun name(side: Int) = if (side == 1) "Black" else "White"

    private var flightSeq = 0

    /** Slide the last move command's sub-moves (the engine's move log) from [before], then settle. */
    private suspend fun animateLastMove(before: IntArray, white: Boolean) {
        val hops = (0 until maxOf(0, line.moveCount())).map { line.getMove(it) }
        val sign = if (white) 1 else -1
        val shown = before.copyOf()
        for (m in hops) {
            val from = if (m[0] >= 0) Cell(m[0], m[1]) else null
            val to = if (m[2] >= 0) Cell(m[2], m[3]) else null
            from?.let { shown[it.index] -= sign }
            _state.update { it.copy(board = shown.copyOf(), flight = Flight(++flightSeq, from, to, white)) }
            delay(pacing.flightMs)
            to?.let { shown[it.index] += sign }
            _state.update { it.copy(board = shown.copyOf(), flight = null) }
            delay(pacing.hopGapMs)
        }
        refreshBoard()
    }
}
