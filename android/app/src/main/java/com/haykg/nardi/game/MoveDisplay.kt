package com.haykg.nardi.game

import com.haykg.nardi.ui.Cell
import kotlinx.coroutines.delay

/**
 * Play helpers the game ([GameSession]) and the analyzer share: which die a tapped
 * checker plays, the start masks and borne-off counts the board draws, and the
 * hop-by-hop slide of a move (iOS `tap` / `runFlights`). Display only: the engine
 * owns the rules.
 */
object MoveDisplay {
    /**
     * Click-to-move: the die a checker on (row, col) plays, the preferred die
     * [first] if it can start there, else the other one; null when neither can.
     * [startMasks] holds one bit per legal start (row * 12 + col) per die index.
     */
    fun pickDie(startMasks: IntArray, first: Int, row: Int, col: Int): Int? {
        val bit = 1 shl (row * 12 + col)
        return when {
            startMasks[first] and bit != 0 -> first
            startMasks[1 - first] and bit != 0 -> 1 - first
            else -> null
        }
    }

    /** The engine's per-die start masks; an error (-1) reads as no start. */
    fun startMasks(die0: Int, die1: Int): IntArray = intArrayOf(maxOf(0, die0), maxOf(0, die1))

    /** Checkers White has borne off (15 minus those on [board]). */
    fun whiteOff(board: IntArray): Int = 15 - board.filter { it > 0 }.sum()

    /** Checkers Black has borne off. */
    fun blackOff(board: IntArray): Int = 15 + board.filter { it < 0 }.sum()

    /**
     * Slide [hops] ({fromRow, fromCol, toRow, toCol}, -1 = off the board) one at a
     * time from [before]: each checker is lifted off its point while it flies
     * ([show] with its [Flight], ids from [nextId]) and lands for [Pacing.hopGapMs].
     * Returns the last frame's board.
     */
    suspend fun slideHops(
        before: IntArray,
        hops: List<IntArray>,
        white: Boolean,
        pacing: Pacing,
        nextId: () -> Int,
        show: (board: IntArray, flight: Flight?) -> Unit,
    ): IntArray {
        val sign = if (white) 1 else -1
        val shown = before.copyOf()
        for (m in hops) {
            val from = if (m[0] >= 0) Cell(m[0], m[1]) else null
            val to = if (m[2] >= 0) Cell(m[2], m[3]) else null
            from?.let { shown[it.index] -= sign } // lift off the source
            show(shown.copyOf(), Flight(nextId(), from, to, white))
            delay(pacing.flightMs)
            to?.let { shown[it.index] += sign }   // land
            show(shown.copyOf(), null)
            delay(pacing.hopGapMs)
        }
        return shown
    }
}
