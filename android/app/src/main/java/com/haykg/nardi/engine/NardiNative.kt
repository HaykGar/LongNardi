package com.haykg.nardi.engine

/**
 * 1:1 JNI mirror of `DecisionEngine/nardi_c_api.h` (see `src/main/cpp/nardi_jni.cpp`).
 *
 * Each function is one C call: the same name in camelCase, the handle as a [Long],
 * C out-parameters as caller-allocated arrays, and the C return value unchanged
 * (status codes: 0 = NARDI_OK, -1 = NARDI_ERR). No logic lives here or in the C++
 * side; use [NardiEngine], which owns a handle and its engine thread, rather than
 * calling this directly.
 */
internal object NardiNative {
    init {
        NativeLibrary.load()
    }

    const val BOARD_CELLS = 24
    const val MAX_TURN_MOVES = 4
    const val OK = 0
    const val ERR = -1

    // Lifecycle
    external fun create(): Long
    external fun destroy(h: Long)
    external fun reset(h: Long): Int

    // Configuration
    external fun loadModel(h: Long, blobPath: String): Int
    external fun configurePlayers(h: Long, white: Int, black: Int): Int
    external fun setMctsParams(
        h: Long, nSims: Int, temperature: Float, exploratory: Int, cUct: Float,
        dirichletEps: Float, dirichletAlpha: Float, rolloutsPerLeaf: Int,
    ): Int

    // Orchestrator + queries
    external fun advance(h: Long): Int
    external fun currentPlayer(h: Long): Int
    external fun sign(h: Long): Int
    external fun isTerminal(h: Long): Int
    external fun shouldContinue(h: Long): Int
    external fun winnerResult(h: Long): Int
    external fun dice(h: Long, outDice: IntArray): Int
    external fun pipCounts(h: Long, outPips: IntArray): Int
    external fun board(h: Long, out: ByteArray): Int

    // Human moves: whole-end-board style
    external fun legalMoveCount(h: Long): Int
    external fun optionBoard(h: Long, idx: Int, out: ByteArray): Int
    external fun applyHumanMove(h: Long, idx: Int): Int

    // Human moves: incremental
    external fun humanSelect(h: Long, row: Int, col: Int): Int
    external fun humanMoveDie(h: Long, dieIdx: Int): Int
    external fun humanUndo(h: Long): Int
    external fun canUseDie(h: Long, dieIdx: Int): Int
    external fun startsMask(h: Long, dieIdx: Int): Int
    external fun startSelected(h: Long): Int
    external fun selectedStart(h: Long, outRc: IntArray): Int
    external fun turnInProgress(h: Long): Int
    external fun turnIsComplete(h: Long): Int
    external fun confirmTurn(h: Long): Int

    // Move log + turn record
    external fun moveCount(h: Long): Int
    external fun getMove(h: Long, idx: Int, outMove: IntArray): Int
    external fun turnRecordCount(h: Long): Int
    external fun turnRecordGet(h: Long, idx: Int, outDice: IntArray, outMoves: IntArray, outNMoves: IntArray): Int

    // Game record
    external fun recordCount(h: Long): Int
    external fun recordTurn(
        h: Long, idx: Int, outPre: ByteArray, outSide: IntArray, outDice: IntArray, outPost: ByteArray,
        outMoves: IntArray, outNMoves: IntArray,
    ): Int
    external fun recordAdr0002(h: Long): String?
    external fun recordRebuild(h: Long, json: String, firstSide: Int): Int

    // Analysis mode
    external fun setPosition(h: Long, board: ByteArray, side: Int): Int
    external fun evaluatePosition(h: Long, outValue: FloatArray): Int
    external fun setDice(h: Long, d1: Int, d2: Int): Int
    external fun analyzeDice(h: Long, d1: Int, d2: Int): Int
    external fun analyzedCount(h: Long): Int
    external fun analyzedMove(h: Long, idx: Int, outBoard: ByteArray, outValue: FloatArray): Int
    external fun applyAnalyzedMove(h: Long, idx: Int): Int

    // Analyzer line
    const val LINE_SCRIPT_EXHAUSTED = -2
    const val LINE_NOTHING = 0
    const val LINE_SUBMOVE = 1
    const val LINE_TURN = 2
    const val LINE_PASSED = 3
    const val CF_NEEDS_TURN = 0
    const val CF_STEPPED = 1
    const val CF_DONE = 2
    external fun lineStart(h: Long, board: ByteArray, side: Int, anchor: Int): Int
    external fun lineSetGameScript(h: Long, dice: IntArray, nDice: Int, boards: ByteArray, nBoards: Int): Int
    external fun lineHasGameDice(h: Long): Int
    external fun lineUseGameDice(h: Long): Int
    external fun lineSetUseGameDice(h: Long, on: Int): Int
    external fun lineSetDice(h: Long, d1: Int, d2: Int): Int
    external fun lineDice(h: Long, outDice: IntArray): Int
    external fun lineDiceApplied(h: Long): Int
    external fun lineMovedThisTurn(h: Long): Int
    external fun lineCanConfirm(h: Long): Int
    external fun lineConfirm(h: Long): Int
    external fun linePass(h: Long): Int
    external fun linePlayBoard(h: Long, end: ByteArray): Int
    external fun lineUndo(h: Long): Int
    external fun lineCanUndo(h: Long): Int
    external fun lineSide(h: Long): Int
    external fun lineAnchor(h: Long): Int
    external fun lineRelTurn(h: Long): Int
    external fun lineOnGameLine(h: Long): Int
    external fun lineCanFollowGame(h: Long): Int
    external fun lineFollowGame(h: Long): Int
    external fun lineEval(h: Long, evalH: Long, outValue: FloatArray): Int
    external fun lineChildEval(h: Long, evalH: Long, idx: Int, outValue: FloatArray): Int
    external fun lineTurnCount(h: Long): Int
    external fun lineTurnGet(
        h: Long, idx: Int, outPre: ByteArray, outSide: IntArray, outDice: IntArray,
        outPost: ByteArray, outMoved: IntArray,
    ): Int

    // Counterfactual rollout
    external fun cfStart(h: Long, reviewSide: Int): Int
    external fun cfFeed(h: Long, pre: ByteArray, side: Int, d1: Int, d2: Int, post: ByteArray): Int
    external fun cfClose(h: Long): Int
    external fun cfCancel(h: Long): Int
    external fun cfStep(h: Long): Int
    external fun cfRun(h: Long): Int
    external fun cfDone(h: Long): Int
    external fun cfTurnCount(h: Long): Int
    external fun cfTurnsPlayed(h: Long): Int
    external fun cfProgress(h: Long, out: FloatArray): Int
    external fun cfResult(h: Long, out: IntArray): Int

    // Game review
    const val REVIEW_HAS_EVAL = 1
    const val REVIEW_HAS_BLUNDER = 2
    external fun reviewBegin(h: Long, side: Int): Int
    external fun reviewAddTurn(h: Long, pre: ByteArray, side: Int, d1: Int, d2: Int, post: ByteArray, moved: Int): Int
    external fun reviewFromRecord(h: Long, recordH: Long, side: Int): Int
    external fun reviewPointCount(h: Long): Int
    external fun reviewStep(h: Long, evalH: Long): Int
    external fun reviewCompute(h: Long, evalH: Long): Int
    external fun reviewCancel(h: Long)
    external fun reviewProgress(h: Long): Float
    external fun reviewReady(h: Long): Int
    external fun reviewPoint(
        h: Long, idx: Int, outBoard: ByteArray, outSide: IntArray, outMover: IntArray, outDice: IntArray,
        outMoved: IntArray,
    ): Int
    /** outValues = {eval, blunder, best, played}. */
    external fun reviewValues(h: Long, idx: Int, outFlags: IntArray, outValues: FloatArray): Int
    external fun reviewBiggestBlunder(h: Long, outDelta: FloatArray): Int
    external fun reviewPips(h: Long, idx: Int, outPips: IntArray): Int
    external fun reviewCaption(h: Long, idx: Int): String?
    external fun reviewDiceFrom(h: Long, idx: Int, outDice: IntArray?, cap: Int): Int
    external fun reviewBoardsFrom(h: Long, idx: Int, outBoards: ByteArray?, cap: Int): Int
    external fun moveCaption(pre: ByteArray, post: ByteArray, mover: Int): String?

    // Errors
    external fun lastError(h: Long): String
    external fun engineVersion(): String
}

/**
 * Loads libnardi: from the APK on a device, or from the host build named by the
 * `nardi.hostLib` system property in JVM unit tests.
 */
internal object NativeLibrary {
    @Volatile private var loaded = false

    @Synchronized
    fun load() {
        if (loaded) return
        val hostLib = System.getProperty("nardi.hostLib")
        if (hostLib != null) System.load(hostLib) else System.loadLibrary("nardi")
        loaded = true
    }
}
