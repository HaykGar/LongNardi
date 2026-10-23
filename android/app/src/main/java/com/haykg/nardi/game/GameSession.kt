package com.haykg.nardi.game

import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.engine.NardiStep
import com.haykg.nardi.engine.NardiStrategy
import com.haykg.nardi.history.SavedGame
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Bot difficulty, as on iOS (`Opponent` in NardiGame.swift). */
enum class Opponent(val label: String, val strategy: NardiStrategy, val model: String?) {
    EASY("Easy", NardiStrategy.HEURISTIC, null),     // hand-crafted heuristic, no network
    MEDIUM("Medium", NardiStrategy.GREEDY, "mlp"),   // greedy over the small MLP value net
    HARD("Hard", NardiStrategy.LOOKAHEAD, "vzg0"),   // 1-ply lookahead over the ResNet
}

/** Who takes the **first seat** (White moves first). */
enum class FirstMove(val label: String) { FIRST("First"), SECOND("Second"), RANDOM("Random") }

sealed interface Phase {
    data object Setup : Phase
    /** The engine is working: a bot move, a forced move or a pass (off the UI thread). */
    data object BotThinking : Phase
    data object AwaitingHuman : Phase
    /** [mars] = double win; otherwise oin (single). */
    data class GameOver(val winnerWhite: Boolean, val mars: Boolean, val humanWon: Boolean) : Phase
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
    /** The opponent's last move can be shown again (iOS `canReplay`). */
    val canReplay: Boolean = false,
    /** The roll of that move, for the Replay label. */
    val lastMoveDice: IntArray? = null,
    /** Replay is stepping through the move; the board is not the live one. */
    val replaying: Boolean = false,
) {
    val whiteOff: Int get() = 15 - board.filter { it > 0 }.sum()
    val blackOff: Int get() = 15 + board.filter { it < 0 }.sum()
    /** The die index a tapped checker tries first. */
    val firstDieIndex: Int get() = if (tryFirst) 1 else 0
    val startMaskCombined: Int get() = startMasks[0] or startMasks[1]
}

/** Pauses that let the player follow the engine's moves (0 in tests). */
data class Pacing(val afterBotMoveMs: Long, val afterPassMs: Long, val replayStepMs: Long = 0) {
    companion object {
        val DEFAULT = Pacing(afterBotMoveMs = 650, afterPassMs = 900, replayStepMs = 380)
        val NONE = Pacing(0, 0)
    }
}

/**
 * The opponent's last move, kept so Replay can show it again: the board before it,
 * its sub-moves in engine order ({fromRow, fromCol, toRow, toCol}, -1 = off the
 * board) and the mover's sign (+1 white, -1 black).
 */
private class LastMove(val before: IntArray, val subs: List<IntArray>, val sign: Int, val dice: IntArray)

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
    private val pacing: Pacing = Pacing.DEFAULT,
    private val random: Random = Random.Default,
    /**
     * Called once (on [scope]) when a game played from the opening ends, with the
     * engine's record of it, just before the game-over state is published. Games
     * from a set-up position (tutorial, dev hooks) are not saved: their record
     * can't be replayed from the opening.
     */
    private val onGameFinished: (SavedGame) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(GameState())
    val state: StateFlow<GameState> = _state.asStateFlow()

    private var loop: Job? = null

    fun newGame(opponent: Opponent, first: FirstMove) {
        val humanIsWhite = first == FirstMove.FIRST || (first == FirstMove.RANDOM && random.nextBoolean())
        start(opponent, humanIsWhite, saveWhenOver = true) { engine.reset() }
    }

    /**
     * A game vs [opponent] from [board] (engine cell order, +white / -black) with
     * White, the human, to roll. Used by the `--game-mid` dev hook.
     */
    fun startFromPosition(board: IntArray, opponent: Opponent) =
        start(opponent, humanIsWhite = true) { engine.setPosition(board, 0) }

    /**
     * The quick tour's game (iOS `setupTutorial`): the human plays White from
     * [board] (engine cell order) with [side] to move (0 white, 1 black); Black is
     * the engine's random player, so with Black to move it opens with a real move
     * the human can replay. Nothing about a tutorial game is kept.
     */
    fun startTutorial(board: IntArray, side: Int) =
        start(Opponent.MEDIUM, humanIsWhite = true, botOverride = NardiStrategy.RANDOM) { engine.setPosition(board, side) }

    private fun start(opponent: Opponent, humanIsWhite: Boolean, botOverride: NardiStrategy? = null,
                      saveWhenOver: Boolean = false, position: suspend () -> Unit) {
        loop?.cancel()
        unsaved = saveWhenOver
        acting = false
        replaying = false
        lastMove = null
        loop = scope.launch {
            // The human's head sits top-right: flip iff the human is Black.
            _state.value = GameState(humanIsWhite = humanIsWhite, flipped = !humanIsWhite,
                phase = Phase.BotThinking, opponent = opponent)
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
            position()
            refresh()
            runEngine()
        }
    }

    /** Sub-moves played this turn and not undone (drives Undo). */
    private var subMoves = 0
    /** An input action is in flight; further taps wait for it (no queued double moves). */
    private var acting = false
    /** Replay is showing the last move; input waits until it is done. */
    private var replaying = false
    private var lastMove: LastMove? = null
    /** This game goes to history when it ends and hasn't yet. */
    private var unsaved = false

    /** Run a human action, one at a time, only on the human's turn. */
    private fun act(block: suspend () -> Unit) {
        if (_state.value.phase != Phase.AwaitingHuman || acting || replaying) return
        acting = true
        loop = scope.launch {
            try { block() } finally { acting = false }
        }
    }

    /** Leave the game (quit to the menu): stop the engine loop so nothing changes behind the menu. */
    fun stop() {
        loop?.cancel()
        acting = false
        replaying = false
        _state.update { it.copy(phase = Phase.Setup, canConfirm = false, canUndo = false, canReplay = false,
            replaying = false) }
    }

    /**
     * Show the opponent's last move again (iOS `replayLastMove`): the board steps
     * from the position before it through each sub-move, then returns to the live
     * board. Only before the human has moved this turn.
     */
    fun replayLastMove() {
        val lm = lastMove
        if (lm == null || !_state.value.canReplay || acting || replaying) return
        replaying = true
        val live = _state.value.board
        loop = scope.launch {
            try {
                _state.update { it.copy(board = lm.before, replaying = true, canReplay = false, canUndo = false) }
                val b = lm.before.copyOf()
                for (m in lm.subs) {
                    delay(pacing.replayStepMs)
                    if (m[0] >= 0) b[m[0] * 12 + m[1]] -= lm.sign
                    if (m[2] >= 0) b[m[2] * 12 + m[3]] += lm.sign
                    _state.update { it.copy(board = b.copyOf()) }
                }
                delay(pacing.replayStepMs)
            } finally {
                // Restore the live board unless a new game (or Quit) replaced this one meanwhile.
                if (lastMove === lm && _state.value.replaying) {
                    replaying = false
                    _state.update { it.copy(board = live, replaying = false, canReplay = it.phase == Phase.AwaitingHuman) }
                }
            }
        }
    }

    /**
     * Click-to-move (iOS `tap`): the tapped checker plays the preferred die
     * ([GameState.tryFirst]), or the other die when the preferred one can't start
     * there. A point with no legal start for either die is ignored.
     */
    fun tap(row: Int, col: Int) = act {
        val s = _state.value
        val bit = 1 shl (row * 12 + col)
        val first = s.firstDieIndex
        val second = 1 - first
        val idx = when {
            s.startMasks[first] and bit != 0 -> first
            s.startMasks[second] and bit != 0 -> second
            else -> return@act
        }
        if (!engine.humanSelect(row, col) || !engine.humanMoveDie(idx)) {
            _state.update { it.copy(status = "Illegal move.") }
            return@act
        }
        subMoves++
        if (engine.isTerminal()) { refresh(); finish(); return@act } // a game-ending move needs no confirm
        updateTurnControls()
    }

    /** Tapping the dice swaps which die a tapped checker plays first (UI only). */
    fun toggleDice() = act { _state.update { it.copy(tryFirst = !it.tryFirst) } }

    /** Take back the last sub-move of this turn. */
    fun undo() = act {
        if (subMoves == 0 || !engine.humanUndo()) return@act
        subMoves--
        updateTurnControls()
    }

    /** End the turn; only once it is complete. Then the bot moves. */
    fun confirm() = act {
        if (!_state.value.canConfirm || !engine.confirmTurn()) return@act
        runEngine()
    }

    /** Board, highlights and Undo/Confirm after a sub-move or undo, in one state update. */
    private suspend fun updateTurnControls() {
        val complete = engine.turnIsComplete()
        refresh { s ->
            s.copy(canConfirm = complete, canUndo = subMoves > 0, canReplay = lastMove != null && subMoves == 0,
                status = if (complete) "Turn complete — tap Confirm (or Undo to revise)."
                else "You to move — dice ${s.dice[0]}-${s.dice[1]}.")
        }
    }

    /** Advance the engine until the human must move or the game ends. */
    private suspend fun runEngine() {
        while (true) {
            _state.update { it.copy(phase = Phase.BotThinking, canConfirm = false, canUndo = false, canReplay = false) }
            val moverWhite = engine.currentPlayer() == 0
            val before = engine.board()
            val step = engine.advance()
            if (step == NardiStep.BOT_MOVED && moverWhite != _state.value.humanIsWhite) {
                val subs = (0 until engine.moveCount()).map { engine.getMove(it) }
                if (subs.isNotEmpty()) {
                    lastMove = LastMove(before, subs, if (moverWhite) 1 else -1, engine.dice())
                }
            }
            refresh()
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
                    val human = moverWhite == _state.value.humanIsWhite
                    _state.update {
                        it.copy(status = if (human) "Auto-played ${d[0]}-${d[1]}…" else "Opponent played ${d[0]}-${d[1]}…")
                    }
                    delay(pacing.afterBotMoveMs)
                }
            }
        }
    }

    private fun beginHumanTurn() {
        subMoves = 0
        val d = _state.value.dice
        _state.update {
            it.copy(phase = Phase.AwaitingHuman, tryFirst = false, canConfirm = false, canUndo = false,
                canReplay = lastMove != null, lastMoveDice = lastMove?.dice,
                status = "You to move — dice ${d[0]}-${d[1]}.")
        }
    }

    private suspend fun finish() {
        // After the game ends the loser is to move.
        val whiteWon = engine.currentPlayer() == 1
        val mars = engine.winnerResult() == 2
        val humanWon = whiteWon == _state.value.humanIsWhite
        if (unsaved) {
            unsaved = false
            onGameFinished(SavedGame(
                id = UUID.randomUUID().toString(), dateMillis = clock(), opponent = _state.value.opponent.name,
                humanIsWhite = _state.value.humanIsWhite, firstSide = 0, winnerWhite = whiteWon, mars = mars,
                turnCount = engine.recordCount(), turns = engine.recordAdr0002(),
            ))
        }
        val tag = if (mars) " (mars!)" else ""
        _state.update {
            it.copy(phase = Phase.GameOver(whiteWon, mars, humanWon), canConfirm = false, canUndo = false,
                status = if (humanWon) "You win!$tag" else "Computer wins$tag.")
        }
    }

    /** Re-read what is drawn from the engine. */
    private suspend fun refresh(also: (GameState) -> GameState = { it }) {
        val board = engine.board()
        val dice = runCatching { engine.dice() }.getOrElse { intArrayOf(0, 0) } // none before the first roll
        val masks = intArrayOf(engine.startsMask(0), engine.startsMask(1)).map { maxOf(0, it) }.toIntArray()
        val pips = engine.pipCounts()
        _state.update { also(it.copy(board = board, dice = dice, startMasks = masks, pips = pips)) }
    }
}
