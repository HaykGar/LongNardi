package com.haykg.nardi.upload

import com.haykg.nardi.history.SavedGame
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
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
 * Uploads finished games to the cloud history, in the background, at most once
 * each (iOS `GameUploader`). A submitted game becomes a [GameRow] written to a
 * pending queue on disk (one atomically written file per game), then is sent
 * through the transport. Pending games are retried on launch and whenever the
 * network comes back ([retryInBackground]). A duplicate-id response counts as
 * sent; a row the server refuses for good, or one that can't be read, is set
 * aside in `Rejected/` (kept, never retried). Never throws to callers.
 *
 * Consent is decided at queue time: a game finished while [sharingEnabled] is
 * false is never written, so it can't upload after consent is given later.
 *
 * With no [transport] (no Supabase credentials in the build) games are queued
 * but nothing is ever sent.
 *
 * Every row sent carries `platform = 'android'` (GLOSSARY: Platform). The
 * [sendPlatform] gate (the same switch as iOS `SUPABASE_SEND_PLATFORM`) stays off
 * until the `games_platform` migration is applied; unlike iOS, which then omits
 * the field and gets the column default `ios`, Android holds its games in the
 * queue while it is off, so none is mislabelled or refused. It is read at send
 * time, so the games held back go out once it is turned on.
 */
class GameUploader(
    private val directory: File,
    private val transport: UploadTransport?,
    private val appVersion: String,
    private val build: String,
    private val sendPlatform: Boolean = false,
    private val sharingEnabled: () -> Boolean = { true },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    /** One drain at a time, so a row is never sent twice concurrently. */
    private val draining = Mutex()
    private val jobs = mutableListOf<Job>()

    /** Fire-and-forget entry point for the game layer: checks consent now, does the disk and network work on [scope]. */
    fun submitInBackground(game: SavedGame) {
        if (!sharingEnabled()) return
        track(scope.launch { submit(game) })
    }

    /** Retry everything pending on [scope] (on launch, when the network comes back). */
    fun retryInBackground() {
        track(scope.launch { retryPending() })
    }

    /** Queue [game] (unless sharing is off) and try to send everything pending. */
    suspend fun submit(game: SavedGame) {
        if (!sharingEnabled()) return
        if (enqueue(game)) drain()
    }

    /** Try to send every pending game. */
    suspend fun retryPending() = drain()

    /** Wait for background submissions and retries to finish (tests). */
    suspend fun awaitIdle() {
        while (true) {
            val next = synchronized(jobs) { jobs.firstOrNull() } ?: return
            next.join()
            synchronized(jobs) { jobs.remove(next) }
        }
    }

    private fun track(job: Job) { synchronized(jobs) { jobs += job } }

    /** Writes the game's row to the queue; false (dropped silently, play is never affected) when it can't. */
    private suspend fun enqueue(game: SavedGame): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val text = json.encodeToString(GameRow.serializer(), GameRow.of(game, appVersion, build))
            directory.mkdirs()
            val file = File(directory, "${game.id}.json")
            val tmp = File(directory, "${game.id}.json.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
        }.isSuccess
    }

    private suspend fun drain() = draining.withLock { withContext(Dispatchers.IO) { drainOnce() } }

    private suspend fun drainOnce() {
        val transport = transport ?: return // no credentials: keep everything queued
        if (!sendPlatform) return // no `platform` column yet: hold Android rows rather than have them land as `ios`
        val files = directory.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty().sortedBy { it.name }
        if (files.isEmpty()) return
        val uid = try { transport.installId() } catch (e: CancellationException) { throw e } catch (_: Exception) { return }
        for (file in files) {
            val row = readRow(file)
            if (row == null) {
                setAside(file) // unreadable (an older/newer format, broken turns): keep it, don't send it
                continue
            }
            try {
                transport.insert(row.payload(uid, platform = PLATFORM))
            } catch (e: CancellationException) {
                throw e
            } catch (_: UploadRejected) {
                setAside(file) // refused for good: don't block the games behind it
                continue
            } catch (_: Exception) {
                return // offline / server error: leave it queued for the next retry
            }
            file.delete() // inserted or duplicate
        }
    }

    /** A queued row, or null when it can't be read or its turns are not a JSON array (they go out verbatim). */
    private fun readRow(file: File): GameRow? = runCatching {
        val row = json.decodeFromString(GameRow.serializer(), file.readText())
        Json.parseToJsonElement(row.turnsJson).jsonArray
        row
    }.getOrNull()

    /** Moves a queued file into `Rejected/`, so it is never retried but not lost. */
    private fun setAside(file: File) {
        val rejected = File(directory, REJECTED).apply { mkdirs() }
        val dest = File(rejected, file.name)
        dest.delete()
        if (!file.renameTo(dest)) file.delete()
    }

    companion object {
        /** This app's value for the `games.platform` column. */
        const val PLATFORM = "android"
        private const val REJECTED = "Rejected"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
