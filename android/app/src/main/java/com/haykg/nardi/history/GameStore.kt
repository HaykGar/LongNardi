package com.haykg.nardi.history

import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.review.CachedReview
import com.haykg.nardi.util.writeAtomically
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray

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
    /** The loser resigned (the record then stops before the end of the game). */
    val resigned: Boolean = false,
    /** The computed review, cached so reopening it is instant (absent until first reviewed). */
    val review: CachedReview? = null,
) {
    /**
     * [opponent] as a bot difficulty; null for pass & play. (The stored value stays
     * the name, so a history written by a newer app with another bot still loads.)
     */
    val bot: com.haykg.nardi.game.Opponent? get() = com.haykg.nardi.game.Opponent.named(opponent)

    /** Seat 1 won (in pass & play, seat 1 is White). */
    val seat1Won: Boolean get() = winnerWhite == humanIsWhite

    companion object {
        /**
         * The finished game on [engine] (played from the opening, White first) with
         * its record. Winner and oin/mars are read from the engine's game-over
         * position unless given (a resignation ends a game the engine sees as
         * still running). With both given, the engine is called once, so a caller
         * can read the record before anything else is queued on the engine.
         */
        suspend fun fromEngine(engine: NardiEngine, opponent: String?, humanIsWhite: Boolean, dateMillis: Long,
                               winnerWhite: Boolean? = null, mars: Boolean? = null, resigned: Boolean = false,
                               id: String = UUID.randomUUID().toString()): SavedGame {
            // After the game ends the loser is to move.
            val whiteWon = winnerWhite ?: (engine.currentPlayer() == 1)
            val isMars = mars ?: (engine.winnerResult() == 2)
            val turns = engine.recordAdr0002()
            return SavedGame(
                id = id, dateMillis = dateMillis, opponent = opponent, humanIsWhite = humanIsWhite, firstSide = 0,
                winnerWhite = whiteWon, mars = isMars, turnCount = Json.parseToJsonElement(turns).jsonArray.size,
                turns = turns, resigned = resigned,
            )
        }
    }
}

/**
 * The on-device history (glossary `GameStore`, iOS `MatchStore`): every saved game
 * in one JSON file in app-private storage, held in memory newest first and rewritten
 * whole on each change (atomically, via a temp file). An unreadable file counts as
 * empty. Calls are blocking file I/O, so the app calls them off the main thread.
 *
 * Nothing is read until [load] (or the first change): the history, cached reviews
 * included, can be large, so the app loads it in the background at launch and
 * waits on [loaded] where it needs the games.
 */
class GameStore(private val file: File) {
    private val lock = Any()
    private val _games = MutableStateFlow<List<SavedGame>>(emptyList())
    /** Newest first; empty until [loaded]. */
    val games: StateFlow<List<SavedGame>> = _games.asStateFlow()
    private val _loaded = MutableStateFlow(false)
    /** [games] holds the file's games. */
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    /** Read the file, once (later calls return at once). Blocking. */
    fun load() = synchronized(lock) {
        if (_loaded.value) return@synchronized
        _games.value = read()
        _loaded.value = true
    }

    fun add(game: SavedGame) = change { (it + game).sortedByDescending(SavedGame::dateMillis) }

    /** Cache [review] on game [id] (a game deleted meanwhile stays deleted). */
    fun setReview(id: String, review: CachedReview) = change { list ->
        list.map { if (it.id == id) it.copy(review = review) else it }
    }

    fun delete(id: String) = change { list -> list.filterNot { it.id == id } }

    fun clear() = change { emptyList() }

    private fun change(f: (List<SavedGame>) -> List<SavedGame>) = synchronized(lock) {
        load() // a change before the load must not drop the saved games
        val next = f(_games.value)
        if (next == _games.value) return@synchronized
        persist(next)
        _games.value = next
    }

    private fun read(): List<SavedGame> = runCatching {
        if (!file.exists()) emptyList()
        else json.decodeFromString(serializer, file.readText()).sortedByDescending(SavedGame::dateMillis)
    }.getOrDefault(emptyList())

    private fun persist(games: List<SavedGame>) = file.writeAtomically(json.encodeToString(serializer, games))

    companion object {
        /** A store over [file], already [load]ed (blocking). */
        fun open(file: File) = GameStore(file).apply { load() }

        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(SavedGame.serializer())
    }
}
