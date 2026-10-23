package com.haykg.nardi.history

import com.haykg.nardi.engine.NardiEngine
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * One finished **Game** kept on the device (iOS `SavedMatch`, glossary name
 * `SavedGame`). The moves are the engine's own game record: [turns] is the
 * canonical ADR-0002 JSON from `nardi_record_adr0002`, replayed from the opening
 * with `nardi_record_rebuild(turns, firstSide)` for review. No board snapshots.
 */
@Serializable
data class SavedGame(
    val id: String,
    /** When the game ended (epoch millis). */
    val dateMillis: Long,
    /** The **opponent kind**: an [com.haykg.nardi.game.Opponent] name, null for pass & play. */
    val opponent: String?,
    /** Seat 1 (the device's player) played White. */
    val humanIsWhite: Boolean,
    /** The **first seat**'s side for the rebuild: 0 white, 1 black. */
    val firstSide: Int,
    val winnerWhite: Boolean,
    val mars: Boolean,
    /** Number of turns in [turns] (shown as "N moves", as on iOS). */
    val turnCount: Int,
    /** ADR-0002 record, verbatim from the engine. */
    val turns: String,
) {
    /** Seat 1 won (in pass & play, seat 1 is White). */
    val seat1Won: Boolean get() = winnerWhite == humanIsWhite

    companion object {
        /**
         * The finished game on [engine] (game over, played from the opening with
         * White first), read from the engine: winner, oin/mars and the record.
         */
        suspend fun fromEngine(engine: NardiEngine, opponent: String?, humanIsWhite: Boolean, dateMillis: Long,
                               id: String = UUID.randomUUID().toString()) = SavedGame(
            id = id, dateMillis = dateMillis, opponent = opponent, humanIsWhite = humanIsWhite, firstSide = 0,
            // After the game ends the loser is to move.
            winnerWhite = engine.currentPlayer() == 1, mars = engine.winnerResult() == 2,
            turnCount = engine.recordCount(), turns = engine.recordAdr0002(),
        )
    }
}

/**
 * The on-device history (glossary `GameStore`, iOS `MatchStore`): every saved game
 * in one JSON file in app-private storage, held in memory newest first and rewritten
 * whole on each change (atomically, via a temp file). An unreadable file counts as
 * empty. Calls are blocking file I/O, so the app calls them off the main thread.
 */
class GameStore(private val file: File) {
    private val lock = Any()
    private val _games = MutableStateFlow(load())
    /** Newest first. */
    val games: StateFlow<List<SavedGame>> = _games.asStateFlow()

    fun add(game: SavedGame) = change { (it + game).sortedByDescending(SavedGame::dateMillis) }

    fun delete(id: String) = change { list -> list.filterNot { it.id == id } }

    fun clear() = change { emptyList() }

    private fun change(f: (List<SavedGame>) -> List<SavedGame>) = synchronized(lock) {
        val next = f(_games.value)
        if (next == _games.value) return@synchronized
        persist(next)
        _games.value = next
    }

    private fun load(): List<SavedGame> = runCatching {
        if (!file.exists()) emptyList()
        else json.decodeFromString(serializer, file.readText()).sortedByDescending(SavedGame::dateMillis)
    }.getOrDefault(emptyList())

    private fun persist(games: List<SavedGame>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(serializer, games))
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val serializer = ListSerializer(SavedGame.serializer())
    }
}
