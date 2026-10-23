package com.haykg.nardi.engine

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** Per-player move strategy; [code] matches `NardiStrategy` in nardi_c_api.h. */
enum class NardiStrategy(val code: Int) {
    HUMAN(0), GREEDY(1), LOOKAHEAD(2), MCTS(3), HEURISTIC(4), RANDOM(5)
}

/** Result of [NardiEngine.advance]; [code] matches `NardiStep` in nardi_c_api.h. */
enum class NardiStep(val code: Int) {
    GAME_OVER(0), AWAITING_HUMAN(1), BOT_MOVED(2), TURN_PASSED(3), ERROR(-1);

    companion object {
        fun of(code: Int): NardiStep = entries.firstOrNull { it.code == code } ?: ERROR
    }
}

/** A C API call failed; [message] is `nardi_last_error()`. */
class NardiException(message: String) : RuntimeException(message)

/** One confirmed turn from the engine's turn record (nardi_turn_record_get). */
data class TurnRecord(val dice: IntArray, val moves: IntArray) {
    /** Number of sub-moves; 0 is a pass. [moves] holds {start, dieIdx} pairs. */
    val moveCount: Int get() = moves.size / 2

    override fun equals(other: Any?) =
        other is TurnRecord && dice.contentEquals(other.dice) && moves.contentEquals(other.moves)
    override fun hashCode() = 31 * dice.contentHashCode() + moves.contentHashCode()
}

/**
 * One turn of the engine's game record (nardi_record_turn): boards before and
 * after, the mover (0 white, 1 black), dice (larger first) and {start, dieIdx}
 * move pairs (empty = pass).
 */
data class RecordTurn(val pre: IntArray, val side: Int, val dice: IntArray, val post: IntArray, val moves: IntArray) {
    override fun equals(other: Any?) = other is RecordTurn && side == other.side && pre.contentEquals(other.pre) &&
        dice.contentEquals(other.dice) && post.contentEquals(other.post) && moves.contentEquals(other.moves)
    override fun hashCode() = listOf(pre.contentHashCode(), side, dice.contentHashCode(), post.contentHashCode(),
        moves.contentHashCode()).hashCode()
}

/** How the counterfactual rollout ended, in reviewed-side terms (nardi_cf_result). */
@Serializable
data class CounterfactualOutcome(val reviewedWon: Boolean, val mars: Boolean, val finished: Boolean)

/** One turn played on the analyzer line (nardi_line_turn_get); [moved] false is a pass. */
data class LineTurn(val pre: IntArray, val side: Int, val dice: IntArray, val post: IntArray, val moved: Boolean) {
    override fun equals(other: Any?) = other is LineTurn && side == other.side && moved == other.moved &&
        pre.contentEquals(other.pre) && dice.contentEquals(other.dice) && post.contentEquals(other.post)
    override fun hashCode() =
        listOf(pre.contentHashCode(), side, dice.contentHashCode(), post.contentHashCode(), moved).hashCode()
}

/**
 * One review point's structure (nardi_review_point): board, side to move, the
 * mover of the turn that reached it (-1 for the start), its dice ({0,0} for the
 * start) and whether a checker moved.
 */
data class ReviewPoint(val board: IntArray, val sideToMove: Int, val mover: Int, val dice: IntArray, val moved: Boolean) {
    override fun equals(other: Any?) = other is ReviewPoint && sideToMove == other.sideToMove &&
        mover == other.mover && moved == other.moved && board.contentEquals(other.board) && dice.contentEquals(other.dice)
    override fun hashCode() = listOf(board.contentHashCode(), sideToMove, mover, dice.contentHashCode(), moved).hashCode()
}

/** One review point's computed values (nardi_review_values); null = not present. */
data class ReviewValues(val eval: Float?, val blunder: Float?, val best: Float?, val played: Float?)

/** The review's biggest blunder: its point and delta. */
@Serializable
data class ReviewBlunder(val point: Int, val delta: Float)

/**
 * Owns one engine handle. Every call runs on this engine's own single thread, so
 * the (not thread-safe) handle is only ever touched from there; callers may use
 * any thread or coroutine. Concurrent consumers (game, review, counterfactual,
 * analyzer) each own a separate NardiEngine, as iOS keeps separate handles.
 *
 * The wrapper adds no game logic. Return conventions, all values unchanged from
 * the C API:
 *  - status calls (`NardiStatus`) return true for NARDI_OK; read [lastError] on false;
 *  - counts and codes return the C int (including -1 on error);
 *  - 1/0 flags return a Boolean and throw [NardiException] on -1;
 *  - reads that fill C out-parameters return the values and throw [NardiException] on error.
 * Boards are [BOARD_CELLS] values, row-major (row * 12 + col), +white / -black.
 */
class NardiEngine(
    /**
     * The engine thread's priority. Background work that must not outbid the bot's
     * search (the live counterfactual) uses [Thread.MIN_PRIORITY].
     */
    threadPriority: Int = Thread.NORM_PRIORITY,
) : AutoCloseable {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "nardi-engine").apply { isDaemon = true; priority = threadPriority }
    }
    private val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()
    private val handle: Long = executor.submit<Long> { NardiNative.create() }.get()
    @Volatile private var closed = false
    /**
     * Held (shared) by the calls that bypass the engine thread ([reviewCancel],
     * [reviewProgress]) and (exclusive) by [close] while it marks the engine closed,
     * so such a call never touches a handle that is being destroyed.
     */
    private val crossThread = ReentrantReadWriteLock()

    init {
        check(handle != 0L) { "nardi_create failed" }
    }

    /** The dispatcher all of this engine's calls run on. */
    val engineDispatcher: CoroutineDispatcher get() = dispatcher

    private suspend fun <T> call(block: (Long) -> T): T {
        check(!closed) { "NardiEngine is closed" }
        return withContext(dispatcher) {
            check(!closed) { "NardiEngine is closed" }
            block(handle)
        }
    }

    private fun ok(rc: Int) = rc == NardiNative.OK
    private fun flag(h: Long, rc: Int): Boolean =
        if (rc < 0) throw NardiException(NardiNative.lastError(h)) else rc == 1
    private fun require(h: Long, rc: Int) {
        if (rc != NardiNative.OK) throw NardiException(NardiNative.lastError(h))
    }
    private fun ByteArray.toBoard() = IntArray(size) { this[it].toInt() }

    // Lifecycle + configuration
    suspend fun reset(): Boolean = call { ok(NardiNative.reset(it)) }
    suspend fun loadModel(blobPath: String): Boolean = call { ok(NardiNative.loadModel(it, blobPath)) }
    suspend fun configurePlayers(white: NardiStrategy, black: NardiStrategy): Boolean =
        call { ok(NardiNative.configurePlayers(it, white.code, black.code)) }

    // Orchestrator + queries
    suspend fun advance(): NardiStep = call { NardiStep.of(NardiNative.advance(it)) }
    /** 0 = white, 1 = black; -1 on error. */
    suspend fun currentPlayer(): Int = call { NardiNative.currentPlayer(it) }
    /** +1 white to move, -1 black; 0 on error. */
    suspend fun sign(): Int = call { NardiNative.sign(it) }
    suspend fun isTerminal(): Boolean = call { flag(it, NardiNative.isTerminal(it)) }
    suspend fun shouldContinue(): Boolean = call { flag(it, NardiNative.shouldContinue(it)) }
    /** 1 normal (oin), 2 mars; -1 on error / not over. */
    suspend fun winnerResult(): Int = call { NardiNative.winnerResult(it) }
    suspend fun dice(): IntArray = call { h -> IntArray(2).also { require(h, NardiNative.dice(h, it)) } }
    /** Index 0 = white, 1 = black. */
    suspend fun pipCounts(): IntArray = call { h -> IntArray(2).also { require(h, NardiNative.pipCounts(h, it)) } }
    suspend fun board(): IntArray = call { h ->
        ByteArray(BOARD_CELLS).also { require(h, NardiNative.board(h, it)) }.toBoard()
    }

    // Human moves: whole-end-board style
    suspend fun legalMoveCount(): Int = call { NardiNative.legalMoveCount(it) }
    suspend fun optionBoard(idx: Int): IntArray = call { h ->
        ByteArray(BOARD_CELLS).also { require(h, NardiNative.optionBoard(h, idx, it)) }.toBoard()
    }
    suspend fun applyHumanMove(idx: Int): Boolean = call { ok(NardiNative.applyHumanMove(it, idx)) }

    // Human moves: incremental
    suspend fun humanSelect(row: Int, col: Int): Boolean = call { ok(NardiNative.humanSelect(it, row, col)) }
    suspend fun humanMoveDie(dieIdx: Int): Boolean = call { ok(NardiNative.humanMoveDie(it, dieIdx)) }
    suspend fun humanUndo(): Boolean = call { ok(NardiNative.humanUndo(it)) }
    suspend fun canUseDie(dieIdx: Int): Boolean = call { flag(it, NardiNative.canUseDie(it, dieIdx)) }
    /** Bit (row * 12 + col) set per legal start for die [dieIdx]; -1 on error. */
    suspend fun startsMask(dieIdx: Int): Int = call { NardiNative.startsMask(it, dieIdx) }
    suspend fun startSelected(): Boolean = call { flag(it, NardiNative.startSelected(it)) }
    /** {row, col}, or {-1, -1} when nothing is selected. */
    suspend fun selectedStart(): IntArray = call { h -> IntArray(2).also { require(h, NardiNative.selectedStart(h, it)) } }
    suspend fun turnInProgress(): Boolean = call { flag(it, NardiNative.turnInProgress(it)) }
    suspend fun turnIsComplete(): Boolean = call { flag(it, NardiNative.turnIsComplete(it)) }
    suspend fun confirmTurn(): Boolean = call { ok(NardiNative.confirmTurn(it)) }

    // Move log + turn record
    suspend fun moveCount(): Int = call { NardiNative.moveCount(it) }
    /** {fromRow, fromCol, toRow, toCol}; -1 means off-board. */
    suspend fun getMove(idx: Int): IntArray = call { h -> IntArray(4).also { require(h, NardiNative.getMove(h, idx, it)) } }
    suspend fun turnRecordCount(): Int = call { NardiNative.turnRecordCount(it) }
    suspend fun turnRecord(idx: Int): TurnRecord = call { h ->
        val dice = IntArray(2)
        val moves = IntArray(2 * NardiNative.MAX_TURN_MOVES)
        val n = IntArray(1)
        require(h, NardiNative.turnRecordGet(h, idx, dice, moves, n))
        TurnRecord(dice, moves.copyOf(2 * n[0]))
    }

    // Game record (the engine appends each turn as it is confirmed)
    suspend fun recordCount(): Int = call { NardiNative.recordCount(it) }
    suspend fun recordTurn(idx: Int): RecordTurn = call { h ->
        val pre = ByteArray(BOARD_CELLS)
        val post = ByteArray(BOARD_CELLS)
        val side = IntArray(1)
        val dice = IntArray(2)
        val moves = IntArray(2 * NardiNative.MAX_TURN_MOVES)
        val n = IntArray(1)
        require(h, NardiNative.recordTurn(h, idx, pre, side, dice, post, moves, n))
        RecordTurn(pre.toBoard(), side[0], dice, post.toBoard(), moves.copyOf(2 * n[0]))
    }
    /** The record as canonical ADR-0002 JSON (what gets uploaded). */
    suspend fun recordAdr0002(): String = call { h ->
        NardiNative.recordAdr0002(h) ?: throw NardiException(NardiNative.lastError(h))
    }
    /** Replay ADR-0002 turns from the opening, [firstSide] (0 white, 1 black) moving first. */
    suspend fun recordRebuild(json: String, firstSide: Int): Boolean = call { ok(NardiNative.recordRebuild(it, json, firstSide)) }

    // Analysis mode
    suspend fun setPosition(board: IntArray, side: Int): Boolean = call { h ->
        ok(NardiNative.setPosition(h, ByteArray(board.size) { board[it].toByte() }, side))
    }
    suspend fun evaluatePosition(): Float = call { h ->
        FloatArray(1).also { require(h, NardiNative.evaluatePosition(h, it)) }[0]
    }
    /** Legal option count (0 = forced pass); -1 on error. */
    suspend fun setDice(d1: Int, d2: Int): Int = call { NardiNative.setDice(it, d1, d2) }
    suspend fun analyzeDice(d1: Int, d2: Int): Int = call { NardiNative.analyzeDice(it, d1, d2) }
    suspend fun analyzedCount(): Int = call { NardiNative.analyzedCount(it) }
    suspend fun analyzedMove(idx: Int): Pair<IntArray, Float> = call { h ->
        val b = ByteArray(BOARD_CELLS)
        val v = FloatArray(1)
        require(h, NardiNative.analyzedMove(h, idx, b, v))
        b.toBoard() to v[0]
    }
    suspend fun applyAnalyzedMove(idx: Int): Boolean = call { ok(NardiNative.applyAnalyzedMove(it, idx)) }

    // Analyzer line (nardi_line_*). Codes: LINE_* constants in the companion.
    suspend fun lineStart(board: IntArray, side: Int, anchor: Int): Boolean = call { h ->
        ok(NardiNative.lineStart(h, board.toBytes(), side, anchor))
    }
    /** [dice]: one {d1, d2} per relative turn; [boards]: the game's positions from the start. */
    suspend fun lineSetGameScript(dice: List<IntArray>, boards: List<IntArray>): Boolean = call { h ->
        val d = IntArray(2 * dice.size) { dice[it / 2][it % 2] }
        val b = ByteArray(BOARD_CELLS * boards.size) { boards[it / BOARD_CELLS][it % BOARD_CELLS].toByte() }
        ok(NardiNative.lineSetGameScript(h, d, dice.size, b, boards.size))
    }
    suspend fun lineHasGameDice(): Boolean = call { flag(it, NardiNative.lineHasGameDice(it)) }
    suspend fun lineUseGameDice(): Boolean = call { flag(it, NardiNative.lineUseGameDice(it)) }
    suspend fun lineSetUseGameDice(on: Boolean): Boolean = call { ok(NardiNative.lineSetUseGameDice(it, if (on) 1 else 0)) }
    /** Legal option count (0 = pass); -1 on error; [LINE_SCRIPT_EXHAUSTED] past the game's dice. */
    suspend fun lineSetDice(d1: Int, d2: Int): Int = call { NardiNative.lineSetDice(it, d1, d2) }
    suspend fun lineDice(): IntArray = call { h -> IntArray(2).also { require(h, NardiNative.lineDice(h, it)) } }
    suspend fun lineDiceApplied(): Boolean = call { flag(it, NardiNative.lineDiceApplied(it)) }
    suspend fun lineMovedThisTurn(): Boolean = call { flag(it, NardiNative.lineMovedThisTurn(it)) }
    suspend fun lineCanConfirm(): Boolean = call { flag(it, NardiNative.lineCanConfirm(it)) }
    suspend fun lineConfirm(): Boolean = call { ok(NardiNative.lineConfirm(it)) }
    suspend fun linePass(): Boolean = call { ok(NardiNative.linePass(it)) }
    suspend fun linePlayBoard(end: IntArray): Boolean = call { h -> ok(NardiNative.linePlayBoard(h, end.toBytes())) }
    /** [LINE_SUBMOVE], [LINE_TURN] or [LINE_NOTHING]; -1 on error. */
    suspend fun lineUndo(): Int = call { NardiNative.lineUndo(it) }
    suspend fun lineCanUndo(): Boolean = call { flag(it, NardiNative.lineCanUndo(it)) }
    /** 0 = white, 1 = black; -1 on error. */
    suspend fun lineSide(): Int = call { NardiNative.lineSide(it) }
    suspend fun lineAnchor(): Int = call { NardiNative.lineAnchor(it) }
    suspend fun lineRelTurn(): Int = call { NardiNative.lineRelTurn(it) }
    suspend fun lineOnGameLine(): Boolean = call { flag(it, NardiNative.lineOnGameLine(it)) }
    suspend fun lineCanFollowGame(): Boolean = call { flag(it, NardiNative.lineCanFollowGame(it)) }
    /** [LINE_TURN] or [LINE_PASSED]; -1 when the line can't follow the game. */
    suspend fun lineFollowGame(): Int = call { NardiNative.lineFollowGame(it) }
    /** Board eval in the anchor frame, computed on [evalEngine] (a dedicated eval engine). */
    suspend fun lineEval(evalEngine: NardiEngine): Float = call { h ->
        val v = FloatArray(1)
        require(h, evalEngine.onEngineThread { eh -> NardiNative.lineEval(h, eh, v) })
        v[0]
    }
    /** Eval of legal option [idx] in the anchor frame, computed on [evalEngine]. */
    suspend fun lineChildEval(evalEngine: NardiEngine, idx: Int): Float = call { h ->
        val v = FloatArray(1)
        require(h, evalEngine.onEngineThread { eh -> NardiNative.lineChildEval(h, eh, idx, v) })
        v[0]
    }
    suspend fun lineTurnCount(): Int = call { NardiNative.lineTurnCount(it) }
    suspend fun lineTurn(idx: Int): LineTurn = call { h ->
        val pre = ByteArray(BOARD_CELLS)
        val post = ByteArray(BOARD_CELLS)
        val side = IntArray(1)
        val dice = IntArray(2)
        val moved = IntArray(1)
        require(h, NardiNative.lineTurnGet(h, idx, pre, side, dice, post, moved))
        LineTurn(pre.toBoard(), side[0], dice, post.toBoard(), moved[0] == 1)
    }

    // Counterfactual rollout (nardi_cf_*): load vzg0 on a dedicated engine first.
    /** [reviewSide]: 0 = white, 1 = black. */
    suspend fun cfStart(reviewSide: Int): Boolean = call { ok(NardiNative.cfStart(it, reviewSide)) }
    /** Feed the turn the game just played (post = pre for a pass); false after close / cancel. */
    suspend fun cfFeed(pre: IntArray, side: Int, d1: Int, d2: Int, post: IntArray): Boolean =
        call { ok(NardiNative.cfFeed(it, pre.toBytes(), side, d1, d2, post.toBytes())) }
    /** [cfFeed] with one turn of a game record ([recordTurn]). */
    suspend fun cfFeed(turn: RecordTurn): Boolean = cfFeed(turn.pre, turn.side, turn.dice[0], turn.dice[1], turn.post)
    suspend fun cfClose(): Boolean = call { ok(NardiNative.cfClose(it)) }
    suspend fun cfCancel(): Boolean = call { ok(NardiNative.cfCancel(it)) }
    /** [CF_NEEDS_TURN], [CF_STEPPED] or [CF_DONE]; -1 on error. */
    suspend fun cfStep(): Int = call { NardiNative.cfStep(it) }
    /** Steps until [CF_NEEDS_TURN] or [CF_DONE]; -1 on error. */
    suspend fun cfRun(): Int = call { NardiNative.cfRun(it) }
    suspend fun cfDone(): Boolean = call { flag(it, NardiNative.cfDone(it)) }
    suspend fun cfTurnCount(): Int = call { NardiNative.cfTurnCount(it) }
    suspend fun cfTurnsPlayed(): Int = call { NardiNative.cfTurnsPlayed(it) }
    suspend fun cfProgress(): Float = call { h ->
        val v = FloatArray(1)
        require(h, NardiNative.cfProgress(h, v))
        v[0]
    }
    /** The outcome, or null when there is none (not done, cancelled, no turns). */
    suspend fun cfResult(): CounterfactualOutcome? = call { h ->
        val o = IntArray(3)
        when (NardiNative.cfResult(h, o)) {
            1 -> CounterfactualOutcome(o[0] == 1, o[1] == 1, o[2] == 1)
            0 -> null
            else -> throw NardiException(NardiNative.lastError(h))
        }
    }

    // Game review (nardi_review_*): moves ranked on this engine's model, graph evals
    // on a separate eval engine's.
    suspend fun reviewBegin(reviewSide: Int): Boolean = call { ok(NardiNative.reviewBegin(it, reviewSide)) }
    suspend fun reviewAddTurn(pre: IntArray, side: Int, d1: Int, d2: Int, post: IntArray, moved: Boolean): Boolean =
        call { ok(NardiNative.reviewAddTurn(it, pre.toBytes(), side, d1, d2, post.toBytes(), if (moved) 1 else 0)) }
    /** Begin a review of [reviewSide] over [recordEngine]'s game record (copied). */
    suspend fun reviewFromRecord(recordEngine: NardiEngine, reviewSide: Int): Boolean = call { h ->
        ok(recordEngine.onEngineThread { rh -> NardiNative.reviewFromRecord(h, rh, reviewSide) })
    }
    suspend fun reviewPointCount(): Int = call { NardiNative.reviewPointCount(it) }
    /** Compute the next point; returns the points still to compute (0 = done or cancelled), -1 on error. */
    suspend fun reviewStep(evalEngine: NardiEngine): Int = call { h ->
        evalEngine.onEngineThread { eh -> NardiNative.reviewStep(h, eh) }
    }
    /**
     * Compute every remaining point, holding this engine's and [evalEngine]'s threads
     * until done: 1 done, 0 cancelled ([reviewCancel]), -1 on error.
     */
    suspend fun reviewCompute(evalEngine: NardiEngine): Int = call { h ->
        evalEngine.onEngineThread { eh -> NardiNative.reviewCompute(h, eh) }
    }
    /**
     * Stop a running [reviewCompute]. Callable from any thread: it does not queue on
     * the engine thread (which the compute is holding). Begin again to recompute.
     */
    fun reviewCancel() = crossThread.read {
        if (!closed) NardiNative.reviewCancel(handle)
    }
    /** 0..1, readable from any thread while [reviewCompute] runs. */
    fun reviewProgress(): Float = crossThread.read { if (closed) 0f else NardiNative.reviewProgress(handle) }
    suspend fun reviewReady(): Boolean = call { flag(it, NardiNative.reviewReady(it)) }
    suspend fun reviewPoint(idx: Int): ReviewPoint = call { h ->
        val board = ByteArray(BOARD_CELLS)
        val side = IntArray(1)
        val mover = IntArray(1)
        val dice = IntArray(2)
        val moved = IntArray(1)
        require(h, NardiNative.reviewPoint(h, idx, board, side, mover, dice, moved))
        ReviewPoint(board.toBoard(), side[0], mover[0], dice, moved[0] == 1)
    }
    suspend fun reviewValues(idx: Int): ReviewValues = call { h ->
        val flags = IntArray(1)
        val v = FloatArray(4)
        require(h, NardiNative.reviewValues(h, idx, flags, v))
        val eval = (flags[0] and NardiNative.REVIEW_HAS_EVAL) != 0
        val blunder = (flags[0] and NardiNative.REVIEW_HAS_BLUNDER) != 0
        ReviewValues(v[0].takeIf { eval }, v[1].takeIf { blunder }, v[2].takeIf { blunder }, v[3].takeIf { blunder })
    }
    /** The biggest blunder, or null when no turn lost anything; throws until the review is ready. */
    suspend fun reviewBiggestBlunder(): ReviewBlunder? = call { h ->
        val d = FloatArray(1)
        val p = NardiNative.reviewBiggestBlunder(h, d)
        if (p < 0) throw NardiException(NardiNative.lastError(h))
        if (p == 0) null else ReviewBlunder(p, d[0])
    }
    suspend fun reviewPips(idx: Int): IntArray = call { h ->
        IntArray(2).also { require(h, NardiNative.reviewPips(h, idx, it)) }
    }
    suspend fun reviewCaption(idx: Int): String = call { h ->
        NardiNative.reviewCaption(h, idx) ?: throw NardiException(NardiNative.lastError(h))
    }
    /** The game's rolls from point [idx] on (turn k's roll leads out of point k). */
    suspend fun reviewDiceFrom(idx: Int): List<IntArray> = call { h ->
        val n = NardiNative.reviewDiceFrom(h, idx, null, 0)
        if (n < 0) throw NardiException(NardiNative.lastError(h))
        val d = IntArray(2 * n)
        if (n > 0) NardiNative.reviewDiceFrom(h, idx, d, n)
        List(n) { intArrayOf(d[2 * it], d[2 * it + 1]) }
    }
    /** The game's positions from point [idx] on, aligned with [reviewDiceFrom]. */
    suspend fun reviewBoardsFrom(idx: Int): List<IntArray> = call { h ->
        val n = NardiNative.reviewBoardsFrom(h, idx, null, 0)
        if (n < 0) throw NardiException(NardiNative.lastError(h))
        val b = ByteArray(n * BOARD_CELLS)
        if (n > 0) NardiNative.reviewBoardsFrom(h, idx, b, n)
        List(n) { k -> IntArray(BOARD_CELLS) { b[k * BOARD_CELLS + it].toInt() } }
    }

    /**
     * Runs [block] with this engine's handle on this engine's thread, blocking the
     * caller (another engine's thread) until it finishes, so a two-handle C call
     * touches neither handle concurrently. [block] must not call back into the
     * caller's engine.
     */
    private fun <T> onEngineThread(block: (Long) -> T): T {
        check(!closed) { "NardiEngine is closed" }
        return executor.submit<T> { block(handle) }.get()
    }

    private fun IntArray.toBytes() = ByteArray(size) { this[it].toByte() }

    suspend fun lastError(): String = call { NardiNative.lastError(it) }

    /** Destroys the handle on the engine thread and stops the thread. Idempotent. */
    override fun close() {
        // Wait out any cross-thread call in flight; later ones see `closed` and skip the handle.
        crossThread.write {
            if (closed) return
            closed = true
        }
        executor.submit { NardiNative.destroy(handle) }.get()
        dispatcher.close()
    }

    companion object {
        const val BOARD_CELLS = NardiNative.BOARD_CELLS
        const val LINE_SCRIPT_EXHAUSTED = NardiNative.LINE_SCRIPT_EXHAUSTED
        const val LINE_NOTHING = NardiNative.LINE_NOTHING
        const val LINE_SUBMOVE = NardiNative.LINE_SUBMOVE
        const val LINE_TURN = NardiNative.LINE_TURN
        const val LINE_PASSED = NardiNative.LINE_PASSED
        const val CF_NEEDS_TURN = NardiNative.CF_NEEDS_TURN
        const val CF_STEPPED = NardiNative.CF_STEPPED
        const val CF_DONE = NardiNative.CF_DONE

        /** The engine's compiled-in version (nardi_engine_version): shared/version.xcconfig's NARDI_ENGINE_VERSION. */
        fun engineVersion(): String = NardiNative.engineVersion()

        /** One turn's move caption (nardi_move_caption), mover 0 white / 1 black; null on error. */
        fun moveCaption(pre: IntArray, post: IntArray, mover: Int): String? =
            NardiNative.moveCaption(
                ByteArray(BOARD_CELLS) { pre[it].toByte() }, ByteArray(BOARD_CELLS) { post[it].toByte() }, mover,
            )
    }
}
