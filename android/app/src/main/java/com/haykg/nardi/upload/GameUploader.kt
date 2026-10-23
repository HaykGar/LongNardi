package com.haykg.nardi.upload

import com.haykg.nardi.history.SavedGame
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// MARK: Transport

enum class InsertOutcome {
    INSERTED,
    /** The row's id already exists (Postgres 23505 / HTTP 409): an earlier attempt landed, so it counts as sent. */
    DUPLICATE,
}

/**
 * Thrown by a transport when the server refuses a row for good (a 4xx other than
 * auth, timeout or rate limit): sending the same row again can never succeed.
 */
class UploadRejected(val status: Int) : Exception("upload rejected: HTTP $status")

/** Where rows go (iOS `GameUploadTransport`). The real one is [SupabaseTransport]; tests use a fake. */
interface UploadTransport {
    /** The anonymous **Install ID** (auth uid) that owns seat 1. */
    suspend fun installId(): String

    /** Insert one `games` row (a JSON object). Throws on any failure, to retry later. */
    suspend fun insert(row: String): InsertOutcome
}

// MARK: Row

/**
 * The `games` row minus `seat1_user`, which is only known once signed in (iOS
 * `GameRow`). Queued on disk as JSON; [turnsJson] is the engine's ADR-0002 string,
 * sent byte for byte.
 */
@Serializable
data class GameRow(
    val id: String,
    val opponentKind: String,
    val botModel: String?,
    val userFirst: Boolean,
    val outcome: Int,
    val resigned: Boolean,
    val appVersion: String,
    val build: String,
    val finishedAt: String,
    val turnsJson: String,
) {
    /**
     * The JSON object sent to `games`: seat 1 filled in, seat 2 null. `platform` is
     * included only when non-null (the column exists only once the `games_platform`
     * migration is applied). `turns` goes last, as the engine's bytes unchanged.
     */
    fun payload(seat1User: String, platform: String? = null): String {
        val head = buildJsonObject {
            put("id", id.lowercase())
            put("seat1_user", seat1User)
            put("seat2_user", JsonNull)
            put("opponent_kind", opponentKind)
            put("bot_model", botModel)
            put("user_first", userFirst)
            put("outcome", outcome)
            put("resigned", resigned)
            put("app_version", appVersion)
            put("build", build)
            if (platform != null) put("platform", platform)
            put("finished_at", finishedAt)
        }.toString()
        return head.dropLast(1) + ",\"turns\":" + turnsJson + "}"
    }

    companion object {
        /** The row for a finished game from the opening, seen from seat 1 (the device's player; White in pass & play). */
        fun of(game: SavedGame, appVersion: String, build: String): GameRow {
            val (kind, model) = when (game.opponent) {
                null -> "local_human" to null
                "EASY" -> "bot_easy" to "heuristic"
                "MEDIUM" -> "bot_medium" to "mlp"
                "HARD" -> "bot_hard" to "vzg0"
                else -> error("unknown opponent ${game.opponent}")
            }
            return GameRow(
                id = game.id,
                opponentKind = kind,
                botModel = model,
                userFirst = game.humanIsWhite, // White moves first
                outcome = (if (game.seat1Won) 1 else -1) * (if (game.mars) 2 else 1),
                resigned = game.resigned,
                appVersion = appVersion,
                build = build,
                finishedAt = ISO.format(Instant.ofEpochMilli(game.dateMillis).truncatedTo(ChronoUnit.SECONDS)),
                turnsJson = game.turns,
            )
        }

        private val ISO: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)
    }
}

// MARK: Uploader

/**
 * Uploads finished games to the cloud history at most once each (iOS
 * `GameUploader`). A submitted game becomes a [GameRow] written to a pending queue
 * on disk (one file per game), then is sent through the transport.
 */
class GameUploader(
    private val directory: File,
    private val transport: UploadTransport?,
    private val appVersion: String,
    private val build: String,
    private val sendPlatform: Boolean = false,
    private val sharingEnabled: () -> Boolean = { true },
) {
    suspend fun submit(game: SavedGame) {
        enqueue(game)
        drain()
    }

    suspend fun awaitIdle() {}

    private fun enqueue(game: SavedGame) {
        directory.mkdirs()
        File(directory, "${game.id}.json").writeText(json.encodeToString(GameRow.serializer(), GameRow.of(game, appVersion, build)))
    }

    private suspend fun drain() {
        val transport = transport ?: return
        val files = directory.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty().sortedBy { it.name }
        if (files.isEmpty()) return
        val uid = transport.installId()
        for (file in files) {
            val row = json.decodeFromString(GameRow.serializer(), file.readText())
            transport.insert(row.payload(uid))
            file.delete()
        }
    }

    companion object {
        /** This app's value for the `games.platform` column. */
        const val PLATFORM = "android"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
