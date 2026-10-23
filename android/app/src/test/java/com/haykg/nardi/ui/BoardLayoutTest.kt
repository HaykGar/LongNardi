package com.haykg.nardi.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Taps on the drawn board map to the engine point under the finger (iOS slot taps). */
class BoardLayoutTest {
    private val layout = BoardLayout(width = 780f, height = 400f, pt = 1f)

    private fun outerPartOf(vRow: Int, vCol: Int) = layout.cellRect(vRow, vCol).let {
        it.center.x to if (vRow == 0) it.top + it.height * 0.2f else it.bottom - it.height * 0.2f
    }

    @Test
    fun tapTopRightIsTheHumansHeadFromEitherSide() {
        val (x, y) = outerPartOf(0, 11)
        assertEquals(Cell(0, 0), layout.hit(x, y, flipped = false, shortTap = true)) // white's head
        assertEquals(Cell(1, 0), layout.hit(x, y, flipped = true, shortTap = true))  // black's head
    }

    @Test
    fun everyDrawnPointIsHitAtItsOwnEngineCell() {
        for (flipped in listOf(false, true)) for (vRow in 0..1) for (vCol in 0..11) {
            val (x, y) = outerPartOf(vRow, vCol)
            assertEquals(BoardMap.engine(Cell(vRow, vCol), flipped), layout.hit(x, y, flipped, shortTap = true))
        }
    }

    @Test
    fun theCentreBandIsLeftForTheOnBoardControls() {
        // Undo / Confirm sit at mid-height of each half (iOS centerHalfControls).
        assertNull(layout.hit(780f * 0.25f, 200f, flipped = false, shortTap = true))
        assertNull(layout.hit(780f * 0.75f, 200f, flipped = false, shortTap = true))
    }

    @Test
    fun framesTraysAndTheCentreBarAreNotPoints() {
        assertNull(layout.hit(2f, 200f, flipped = false, shortTap = false))    // frame / left tray
        assertNull(layout.hit(390f, 60f, flipped = false, shortTap = false))   // centre bar
        assertNull(layout.hit(778f, 60f, flipped = false, shortTap = false))   // right tray / frame
    }
}
