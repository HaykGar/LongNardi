package com.haykg.nardi.dev

import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.engine.NardiStep
import com.haykg.nardi.engine.NardiStrategy

/** Positions the dev launch hooks start a game from (screenshots only). */
object DevPositions {
    /**
     * A realistic board [plies] turns into a self-played game (random vs the
     * heuristic, like iOS `devSelfPlayBoard`), at the first turn from there with
     * White to move. Uses its own engine.
     */
    suspend fun selfPlayBoard(plies: Int): IntArray = NardiEngine().use { e ->
        e.configurePlayers(NardiStrategy.RANDOM, NardiStrategy.HEURISTIC)
        e.reset()
        var last = e.board()
        var turn = 0
        while (e.shouldContinue()) {
            val board = e.board()
            if (turn >= plies && e.currentPlayer() == 0) return@use board
            last = board
            if (e.advance() !in setOf(NardiStep.BOT_MOVED, NardiStep.TURN_PASSED)) break
            turn++
        }
        last
    }

    /** White (you) one checker from home, any roll bears it off; [mars] = Black has none off. */
    fun oneFromTheEnd(mars: Boolean): IntArray = IntArray(NardiEngine.BOARD_CELLS).also { b ->
        b[23] = 1 // White's last point (row 1, col 11)
        if (mars) {
            b[12] = -15 // Black still on its head
        } else {
            // Black home (row 0, cols 6..11) with one checker off.
            intArrayOf(3, 3, 2, 2, 2, 2).forEachIndexed { i, n -> b[6 + i] = -n }
        }
    }
}
