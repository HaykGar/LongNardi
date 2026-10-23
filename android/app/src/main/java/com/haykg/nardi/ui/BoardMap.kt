package com.haykg.nardi.ui

/** A board point: engine (row, col) or visual (vRow, vCol), 2 rows x 12 columns. */
data class Cell(val row: Int, val col: Int) {
    val index: Int get() = row * BoardMap.COLS + col
}

/**
 * Coordinate math between the engine board and what is drawn, copied from iOS
 * `BoardMap` (BoardGeometry.swift). Row 0 (white) draws along the visual top with
 * columns reversed; row 1 (black) along the bottom. The 180° flip (black's
 * perspective) puts the perspective player's head at the top-right.
 */
object BoardMap {
    const val COLS = 12
    const val ROWS = 2

    /** Engine cell -> visual cell. */
    fun visual(cell: Cell, flipped: Boolean): Cell {
        var vRow = cell.row
        var vCol = if (cell.row == 0) COLS - 1 - cell.col else cell.col
        if (flipped) {
            vRow = 1 - vRow
            vCol = COLS - 1 - vCol
        }
        return Cell(vRow, vCol)
    }

    /** Visual cell -> engine cell (inverse of [visual]). */
    fun engine(visual: Cell, flipped: Boolean): Cell {
        var r = visual.row
        var c = visual.col
        if (flipped) {
            r = 1 - r
            c = COLS - 1 - c
        }
        return Cell(r, if (r == 0) COLS - 1 - c else c)
    }

    /** One checker's diameter for a slot of the given size (iOS checkerDiameter). */
    fun checkerDiameter(cellW: Float, cellH: Float): Float = minOf(cellW * 0.82f, cellH * 0.40f)

    const val STACK_OVERLAP = 0.60f
    const val MAX_SHOWN = 5
    const val STACK_INSET = 2f

    /** Distance between stacked checkers, clamped so a full stack stays in its half. */
    fun stackStep(d: Float, cellH: Float): Float {
        val fit = (cellH - d - 2 * STACK_INSET) / (MAX_SHOWN - 1)
        return maxOf(0f, minOf(d * STACK_OVERLAP, fit))
    }
}
