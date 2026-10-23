package com.haykg.nardi.upload

import com.haykg.nardi.engine.NardiEngine
import com.haykg.nardi.history.SavedGame
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The game uploader, only through its public interface (`submit`, `retryPending`,
 * `awaitIdle`), with a fake transport standing in for Supabase (iOS
 * `GameUploaderTests`). Nothing here touches the network.
 */
class GameUploaderTest {
    private val dir: File = Files.createTempDirectory("uploads").toFile()

    @After
    fun tearDown() { dir.deleteRecursively() }

    private fun uploader(
        transport: UploadTransport?,
        sendPlatform: Boolean = false,
        sharing: () -> Boolean = { true },
    ) = GameUploader(dir, transport, appVersion = "2.4.0", build = "3", sendPlatform = sendPlatform,
        sharingEnabled = sharing)

    private fun game(
        id: String = "11111111-2222-3333-4444-555555555555",
        opponent: String? = "HARD",
        humanIsWhite: Boolean = false,
        winnerWhite: Boolean = false,
        mars: Boolean = true,
        resigned: Boolean = false,
        turns: String = """[{"d":[5,3],"m":[[0,0],[5,1]]},{"d":[6,6],"m":[]}]""",
    ) = SavedGame(
        id = id, dateMillis = 1_790_000_000_000, opponent = opponent, humanIsWhite = humanIsWhite, firstSide = 0,
        winnerWhite = winnerWhite, mars = mars, turnCount = 2, turns = turns, resigned = resigned,
    )

    private fun json(row: String): JsonObject = Json.parseToJsonElement(row).jsonObject

    @Test
    fun aFinishedBotGameBecomesOneGamesRowFromSeatOnesView() = runBlocking {
        val t = FakeTransport()
        val up = uploader(t)
        up.submit(game())
        up.awaitIdle()

        assertEquals(1, t.sent.size)
        val row = json(t.sent.single())
        assertEquals("11111111-2222-3333-4444-555555555555", row["id"]!!.jsonPrimitive.content)
        assertEquals("anon-uid", row["seat1_user"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, row["seat2_user"])
        assertEquals("bot_hard", row["opponent_kind"]!!.jsonPrimitive.content)
        assertEquals("vzg0", row["bot_model"]!!.jsonPrimitive.content)
        assertEquals(false, row["user_first"]!!.jsonPrimitive.boolean)
        assertEquals(2, row["outcome"]!!.jsonPrimitive.int)
        assertEquals(false, row["resigned"]!!.jsonPrimitive.boolean)
        assertEquals("2.4.0", row["app_version"]!!.jsonPrimitive.content)
        assertEquals("3", row["build"]!!.jsonPrimitive.content)
        assertEquals("2026-09-21T14:13:20Z", row["finished_at"]!!.jsonPrimitive.content)
        val turns = row["turns"]!!.jsonArray
        assertEquals(2, turns.size)
        assertEquals("[5,3]", turns[0].jsonObject["d"].toString())
        assertEquals("[[0,0],[5,1]]", turns[0].jsonObject["m"].toString())
        assertEquals(JsonArray(emptyList()), turns[1].jsonObject["m"]) // a pass
    }

    /**
     * The uploaded `turns` are the engine's ADR-0002 serialization of the game
     * (`nardi_record_adr0002`), byte for byte: each golden game, replayed into the
     * engine and saved the way a finished game is, uploads exactly the fixture's
     * bytes, under the fixture's opponent kind, first seat and outcome.
     */
    @Test
    fun goldenGamesUploadTheEnginesTurnBytesUnchanged() = runBlocking {
        val goldenDir = File(System.getProperty("nardi.fixtures") ?: error("-Dnardi.fixtures not set"), "golden")
        val files = goldenDir.listFiles { f -> f.extension == "json" }.orEmpty().sortedBy { it.name }
        assertTrue("golden fixtures in $goldenDir", files.isNotEmpty())
        val t = FakeTransport()
        val up = uploader(t)
        NardiEngine().use { engine ->
            for ((i, file) in files.withIndex()) {
                val g = json(file.readText())
                val adr0002 = g["adr0002"]!!.jsonPrimitive.content
                val kind = g["opponent_kind"]!!.jsonPrimitive.content
                val userFirst = g["user_first"]!!.jsonPrimitive.boolean
                val whiteWon = g["winner"]!!.jsonPrimitive.content == "white"
                val mars = g["mars"]!!.jsonPrimitive.boolean
                assertTrue(file.name, engine.recordRebuild(adr0002, firstSide = 0))
                val opponent = mapOf("bot_easy" to "EASY", "bot_medium" to "MEDIUM", "bot_hard" to "HARD")[kind]
                val saved = SavedGame.fromEngine(engine, opponent, humanIsWhite = userFirst,
                    dateMillis = 1_790_000_000_000, winnerWhite = whiteWon, mars = mars,
                    id = "00000000-0000-0000-0000-00000000000$i")
                up.submit(saved)
                up.awaitIdle()

                val sent = t.sent.last()
                assertTrue("${file.name}: $sent", sent.endsWith(",\"turns\":$adr0002}"))
                val row = json(sent)
                assertEquals(file.name, kind, row["opponent_kind"]!!.jsonPrimitive.content)
                assertEquals(file.name, userFirst, row["user_first"]!!.jsonPrimitive.boolean)
                val expected = (if (whiteWon == userFirst) 1 else -1) * (if (mars) 2 else 1)
                assertEquals(file.name, expected, row["outcome"]!!.jsonPrimitive.int)
            }
        }
        assertEquals(files.size, t.sent.size)
    }
}

/** Stand-in for Supabase: records inserted rows; scripted results per insert call. */
class FakeTransport : UploadTransport {
    val sent: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val threads: MutableList<String> = Collections.synchronizedList(mutableListOf())
    /** Results for successive inserts (an exception is thrown); when exhausted, INSERTED. */
    val script: MutableList<Result<InsertOutcome>> = Collections.synchronizedList(mutableListOf())
    var installIdCalls = 0
        private set

    override suspend fun installId(): String { installIdCalls++; return "anon-uid" }

    override suspend fun insert(row: String): InsertOutcome {
        threads += Thread.currentThread().name
        val r = synchronized(script) { if (script.isEmpty()) Result.success(InsertOutcome.INSERTED) else script.removeAt(0) }
        if (r.isSuccess) sent += row
        return r.getOrThrow()
    }
}

class FakeNetworkError : Exception("offline")
