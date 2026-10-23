package com.haykg.nardi.history

import com.haykg.nardi.engine.NardiEngine
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The on-device history ([GameStore]): finished games survive a restart (a new
 * store over the same file), newest first, and can be deleted one at a time or
 * cleared. A bad file never takes the app down.
 */
class GameStoreTest {
    private val dir: File = Files.createTempDirectory("gamestore").toFile()
    private val file = File(dir, "games.json")

    @After
    fun tearDown() { dir.deleteRecursively() }

    private fun game(id: String, date: Long, opponent: String? = "EASY", turns: String = "[]") = SavedGame(
        id = id, dateMillis = date, opponent = opponent, humanIsWhite = true, firstSide = 0,
        winnerWhite = true, mars = false, turnCount = 0, turns = turns,
    )

    @Test
    fun aNewInstallHasNoGames() {
        assertEquals(emptyList<SavedGame>(), GameStore.open(file).games.value)
    }

    @Test
    fun theFileIsReadOnlyWhenLoadedAndAChangeBeforeThatKeepsTheSavedGames() {
        GameStore.open(file).add(game("a", 1_000))
        val lazy = GameStore(file)
        assertEquals("nothing read yet", emptyList<SavedGame>(), lazy.games.value)
        assertEquals(false, lazy.loaded.value)
        lazy.load()
        assertTrue(lazy.loaded.value)
        assertEquals(listOf("a"), lazy.games.value.map { it.id })

        val early = GameStore(file)
        early.add(game("b", 2_000))
        assertEquals(listOf("b", "a"), early.games.value.map { it.id })
        assertEquals(listOf("b", "a"), GameStore.open(file).games.value.map { it.id })
    }

    @Test
    fun savedGamesSurviveARestartNewestFirst() {
        GameStore.open(file).apply {
            add(game("a", date = 1_000))
            add(game("b", date = 3_000, opponent = "HARD"))
            add(game("c", date = 2_000, opponent = null))
        }
        val reopened = GameStore.open(file).games.value
        assertEquals(listOf("b", "c", "a"), reopened.map { it.id })
        assertEquals(game("b", date = 3_000, opponent = "HARD"), reopened[0])
    }

    @Test
    fun deletingOneGameKeepsTheOthersAcrossARestart() {
        GameStore.open(file).apply {
            add(game("a", 1_000)); add(game("b", 2_000)); add(game("c", 3_000))
            delete("b")
            assertEquals(listOf("c", "a"), games.value.map { it.id })
        }
        assertEquals(listOf("c", "a"), GameStore.open(file).games.value.map { it.id })
    }

    @Test
    fun deletingAnUnknownIdChangesNothing() {
        val store = GameStore.open(file).apply { add(game("a", 1_000)) }
        store.delete("zzz")
        assertEquals(listOf("a"), GameStore.open(file).games.value.map { it.id })
    }

    @Test
    fun clearingRemovesEveryGameAcrossARestart() {
        GameStore.open(file).apply {
            add(game("a", 1_000)); add(game("b", 2_000))
            clear()
            assertEquals(emptyList<SavedGame>(), games.value)
        }
        assertEquals(emptyList<SavedGame>(), GameStore.open(file).games.value)
    }

    @Test
    fun anUnreadableFileStartsEmptyAndIsReplacedByTheNextSave() {
        file.writeText("{ not json")
        val store = GameStore.open(file)
        assertEquals(emptyList<SavedGame>(), store.games.value)
        store.add(game("a", 1_000))
        assertEquals(listOf("a"), GameStore.open(file).games.value.map { it.id })
    }

    @Test
    fun savingLeavesOnlyTheStoreFileBehind() {
        GameStore.open(file).add(game("a", 1_000))
        assertEquals(listOf("games.json"), dir.list()!!.toList())
    }

    @Test
    fun aSavedGamesTurnsAreTheEnginesRecordAndRebuildAfterARestart() = runBlocking {
        // A real game's ADR-0002 record (golden fixture), saved and read back.
        val golden = File(System.getProperty("nardi.fixtures") ?: error("-Dnardi.fixtures not set"),
            "golden/bot-hard-user-first-mars.json")
        val adr0002 = Json.parseToJsonElement(golden.readText()).jsonObject["adr0002"]!!.jsonPrimitive.content
        GameStore.open(file).add(game("g", 1_000, turns = adr0002))

        val saved = GameStore.open(file).games.value.single()
        assertEquals(adr0002, saved.turns)
        NardiEngine().use { engine ->
            assertTrue(engine.lastError(), engine.recordRebuild(saved.turns, saved.firstSide))
            assertEquals(adr0002, engine.recordAdr0002())
            assertTrue(engine.isTerminal())
        }
    }
}
