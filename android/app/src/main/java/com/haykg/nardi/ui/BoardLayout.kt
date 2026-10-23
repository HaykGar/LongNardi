package com.haykg.nardi.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/**
 * Where everything sits on a board of [width] x [height] px, as iOS `BoardCanvas`
 * lays it out: [tray · left leaf · centre bar · right leaf · tray], each leaf a
 * top row of 6 points over a bottom row of 6. [pt] is px per iOS point. Drawing
 * and hit-testing both read from here, so a tap lands on the point that is drawn.
 */
class BoardLayout(val width: Float, val height: Float, val pt: Float) {
    val framePad = width * 0.013f
    val trayW = width * 0.040f
    val leafGap = width * 0.009f
    val gutterW = width * 0.034f
    val innerH = height - 2 * framePad
    val leafW = (width - 2 * framePad - 2 * trayW - gutterW - 4 * leafGap) / 2

    /** Bear-off tray on the left (opponent's) or right (perspective player's). */
    fun trayRect(right: Boolean): Rect {
        val x = if (right) width - framePad - trayW else framePad
        return Rect(Offset(x, framePad), Size(trayW, innerH))
    }

    fun leafRect(right: Boolean): Rect {
        val x = framePad + trayW + leafGap + if (right) leafW + leafGap + gutterW + leafGap else 0f
        return Rect(Offset(x, framePad), Size(leafW, innerH))
    }

    fun centerBarRect(): Rect =
        Rect(Offset(framePad + trayW + leafGap + leafW + leafGap, framePad), Size(gutterW, innerH))

    private val padX get() = 2 * pt
    private val spacing get() = 1 * pt
    val cellW: Float get() = (leafW - 2 * padX - 5 * spacing) / 6
    val cellH: Float get() = innerH / 2

    /** The slot of visual point (vRow 0 = top, vCol 0..11 left to right). */
    fun cellRect(vRow: Int, vCol: Int): Rect {
        val leaf = leafRect(right = vCol >= 6)
        val i = vCol % 6
        return Rect(Offset(leaf.left + padX + i * (cellW + spacing), leaf.top + vRow * cellH), Size(cellW, cellH))
    }

    /**
     * Centre of stack slot [index] (0 = the base checker) on engine point [cell]:
     * where that checker is drawn, capped at the last drawn slot (iOS `slotAnchor`).
     */
    fun slotCenter(cell: Cell, flipped: Boolean, index: Int): Offset {
        val v = BoardMap.visual(cell, flipped)
        val r = cellRect(v.row, v.col)
        val d = checkerDiameter
        val step = BoardMap.stackStep(d, r.height)
        val k = index.coerceIn(0, BoardMap.MAX_SHOWN - 1)
        val inset = BoardMap.STACK_INSET * pt
        val y = if (v.row == 0) r.top + d / 2 + inset + k * step else r.bottom - d / 2 - inset - k * step
        return Offset(r.center.x, y)
    }

    /** True if engine point [cell] is drawn in the right half. */
    fun isRightHalf(cell: Cell, flipped: Boolean): Boolean = BoardMap.visual(cell, flipped).col >= 6

    val checkerDiameter: Float get() = BoardMap.checkerDiameter(cellW, cellH)

    /** Where the next borne-off chip goes in a tray already holding [count] (iOS `trayPoint`). */
    fun trayPoint(right: Boolean, count: Int): Offset {
        val t = trayRect(right)
        val n = minOf(count, 14)
        val chipH = maxOf(3 * pt, t.height * 0.028f)
        val gap = t.height * 0.006f
        return Offset(t.center.x, t.bottom - t.height * 0.03f - (n + 0.5f) * (chipH + gap))
    }

    /**
     * The engine point under (x, y), or null off the points. With [shortTap] a slot
     * only takes taps on its outer [SHORT_TAP] (from the board edge inward), leaving
     * the centre band to the on-board Undo / Confirm (iOS `SlotTapShape`).
     */
    fun hit(x: Float, y: Float, flipped: Boolean, shortTap: Boolean): Cell? {
        for (right in listOf(false, true)) {
            val leaf = leafRect(right)
            if (x < leaf.left || x >= leaf.right || y < leaf.top || y >= leaf.bottom) continue
            val vRow = if (y < leaf.top + cellH) 0 else 1
            val i = ((x - leaf.left - padX) / (cellW + spacing)).toInt().coerceIn(0, 5)
            if (shortTap) {
                val frac = if (vRow == 0) (y - leaf.top) / cellH else (leaf.bottom - y) / cellH
                if (frac > SHORT_TAP) return null
            }
            return BoardMap.engine(Cell(vRow, (if (right) 6 else 0) + i), flipped)
        }
        return null
    }

    companion object {
        const val SHORT_TAP = 0.62f
    }
}
