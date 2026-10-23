package com.haykg.nardi.analyzer

import com.haykg.nardi.engine.NardiEngine

/** Editor tool (iOS `EditTool`): place a White or Black checker, or erase one. */
enum class EditTool(val label: String) { WHITE("White"), BLACK("Black"), ERASE("Erase") }

/**
 * The analyzer's position editor (iOS `AnalyzeGame` editor half): a board being
 * set up checker by checker, the tool in hand and who moves first. Each colour has
 * a bank of 15; a tap takes one from the bank onto the point, a long press (or a
 * tap with [EditTool.ERASE]) puts one back. A colour with fewer than 15 on the
 * board is in its endgame (the rest are borne off) only when every one left is in
 * its home quarter, as on iOS: there is no manual flag.
 *
 * Immutable: every edit returns the next editor. [status] is the message for the
 * last refused edit ("" when it went through).
 */
data class PositionEditor(
    /** Engine cell order (row * 12 + col), +white / -black. */
    val board: IntArray = IntArray(NardiEngine.BOARD_CELLS),
    val tool: EditTool = EditTool.WHITE,
    /** Who moves first in the analysis: 0 white, 1 black. */
    val sideToMove: Int = 0,
    val status: String = "",
) {
    fun withTool(t: EditTool) = copy(tool = t, status = "")
    fun withSideToMove(side: Int) = copy(sideToMove = side, status = "")

    /** Checkers of a colour on the board. */
    fun placed(black: Boolean): Int = board.sumOf { if (black) maxOf(0, -it) else maxOf(0, it) }
    /** Checkers of a colour still to place (15 minus [placed]). */
    fun bank(black: Boolean): Int = PIECES - placed(black)

    fun tap(row: Int, col: Int): PositionEditor {
        if (tool == EditTool.ERASE) return longPress(row, col)
        val black = tool == EditTool.BLACK
        val name = if (black) "Black" else "White"
        if (bank(black) <= 0) return copy(status = "$name bank is empty.")
        val i = row * COLS + col
        val cur = board[i]
        if (cur != 0 && (cur > 0) == black) return copy(status = "A point holds one colour only.")
        return copy(board = board.copyOf().also { it[i] = cur + if (black) -1 else 1 }, status = "")
    }

    fun longPress(row: Int, col: Int): PositionEditor {
        val i = row * COLS + col
        val cur = board[i]
        if (cur == 0) return copy(status = "")
        return copy(board = board.copyOf().also { it[i] = cur - if (cur > 0) 1 else -1 }, status = "")
    }

    /** An empty board. */
    fun cleared() = copy(board = IntArray(NardiEngine.BOARD_CELLS), status = "")

    /** The opening: 15 on each head (White (0,0), Black (1,0)). */
    fun standardStart() = copy(board = STANDARD.copyOf(), status = "")

    val isStandardStart: Boolean get() = board.contentEquals(STANDARD)

    /** Every on-board checker of the colour sits in its home quarter (White row 1, Black row 0, cols 6-11). */
    fun allHome(black: Boolean): Boolean = board.indices.all { i ->
        val v = board[i]
        val mine = if (black) v < 0 else v > 0
        !mine || (i % COLS >= 6 && i / COLS == (if (black) 0 else 1))
    }

    /** Fewer than 15 on the board and all of them home: the rest are borne off. */
    fun isEndgame(black: Boolean): Boolean = placed(black).let { it in 1 until PIECES } && allHome(black)

    /** Borne-off checkers shown in the tray: the bank, but only in the endgame. */
    fun borneOff(black: Boolean): Int = if (isEndgame(black)) bank(black) else 0

    /** Null when the position can be analyzed, else why not (iOS wording). */
    val validationError: String?
        get() {
            for (black in listOf(false, true)) {
                val p = placed(black)
                val name = if (black) "Black" else "White"
                if (p == 0) return "$name needs at least one checker."
                if (p > PIECES) return "$name: too many checkers."
                if (p < PIECES && !allHome(black)) {
                    return "$name: place all $PIECES ($p placed), or move the rest into the home board to bear off."
                }
            }
            return null
        }

    override fun equals(other: Any?): Boolean = other is PositionEditor && board.contentEquals(other.board) &&
        tool == other.tool && sideToMove == other.sideToMove && status == other.status
    override fun hashCode(): Int = ((board.contentHashCode() * 31 + tool.hashCode()) * 31 + sideToMove) * 31 + status.hashCode()

    companion object {
        const val PIECES = 15
        const val COLS = 12
        private val STANDARD = IntArray(NardiEngine.BOARD_CELLS).also { it[0] = 15; it[COLS] = -15 }
    }
}
