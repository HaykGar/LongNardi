package com.haykg.nardi.engine

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext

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
}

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
class NardiEngine : AutoCloseable {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "nardi-engine").apply { isDaemon = true }
    }
    private val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()
    private val handle: Long = executor.submit<Long> { NardiNative.create() }.get()
    @Volatile private var closed = false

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

    suspend fun lastError(): String = call { NardiNative.lastError(it) }

    /** Destroys the handle on the engine thread and stops the thread. Idempotent. */
    override fun close() {
        if (closed) return
        closed = true
        executor.submit { NardiNative.destroy(handle) }.get()
        dispatcher.close()
    }

    companion object {
        const val BOARD_CELLS = NardiNative.BOARD_CELLS
    }
}
