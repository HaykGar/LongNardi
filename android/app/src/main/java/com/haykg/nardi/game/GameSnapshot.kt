package com.haykg.nardi.game

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A game in progress, small enough for saved instance state, so it survives
 * process death ([GameSession.snapshot] / [GameSession.restore]). Holds what the
 * engine needs to carry on: the position at the start of the current turn, the
 * side to move, on a human turn the roll and the sub-moves already played, and
 * the engine's game record so far ([record]), so a restored game keeps it.
 */
@Serializable
data class GameSnapshot(
    val mode: GameMode,
    val opponent: Opponent,
    val humanIsWhite: Boolean,
    /** Engine cell order, +white / -black. */
    val board: List<Int>,
    /** 0 = white, 1 = black. */
    val side: Int,
    /** The human's roll (engine order); null when the engine rolls next. */
    val dice: List<Int>?,
    /** Sub-moves played this turn, flat (row, col, die index) triples. */
    val moves: List<Int>,
    /**
     * The confirmed turns so far as ADR-0002 JSON, White first, for a game that began
     * at the opening position; null for one set up from a position (dev hooks), whose
     * record then starts at the restore point.
     */
    val record: String? = null,
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Null for anything unreadable (an old or damaged save starts no game). */
        fun decode(text: String?): GameSnapshot? =
            text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }
                ?.takeIf { it.board.size == 24 && it.side in 0..1 && (it.dice?.size ?: 2) == 2 && it.moves.size % 3 == 0 }
    }
}
