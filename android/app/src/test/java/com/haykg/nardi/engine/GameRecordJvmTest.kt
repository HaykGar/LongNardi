package com.haykg.nardi.engine

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Game-record JNI smoke test against the shared golden fixtures: the wrapper hands
 * back the C API's record unchanged (rebuild from ADR-0002, read every turn, same
 * bytes out). The record logic itself is tested natively (test_golden_native.cpp).
 */
class GameRecordJvmTest {
    @Serializable
    private data class Golden(val name: String, val adr0002: String, val turns: List<Turn>) {
        @Serializable
        data class Turn(val side: String, val d: List<Int>, val m: List<List<Int>>, val pre: List<Int>, val post: List<Int>)
    }

    private val goldenDir = File(System.getProperty("nardi.fixtures") ?: error("-Dnardi.fixtures not set"), "golden")
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun goldenGamesRebuildAndReadBackUnchanged() = runBlocking {
        val files = goldenDir.listFiles { f -> f.extension == "json" }.orEmpty()
        assertTrue("golden fixtures in $goldenDir", files.isNotEmpty())
        NardiEngine().use { engine ->
            for (file in files) {
                val g = json.decodeFromString(Golden.serializer(), file.readText())
                assertTrue(g.name, engine.recordRebuild(g.adr0002, firstSide = 0))
                assertEquals(g.name, g.turns.size, engine.recordCount())
                g.turns.forEachIndexed { i, t ->
                    val r = engine.recordTurn(i)
                    assertArrayEquals("${g.name} $i pre", t.pre.toIntArray(), r.pre)
                    assertArrayEquals("${g.name} $i post", t.post.toIntArray(), r.post)
                    assertEquals("${g.name} $i side", if (t.side == "black") 1 else 0, r.side)
                    assertArrayEquals("${g.name} $i dice", t.d.toIntArray(), r.dice)
                    assertArrayEquals("${g.name} $i moves", t.m.flatten().toIntArray(), r.moves)
                }
                assertEquals(g.name, g.adr0002, engine.recordAdr0002())
            }
        }
    }

    @Test
    fun rebuildErrorIsReported() = runBlocking {
        NardiEngine().use { engine ->
            assertFalse(engine.recordRebuild("""[{"d":[6,5],"m":[]}]""", firstSide = 0))
            assertTrue(engine.lastError().contains("turn 0"))
            assertEquals(0, engine.recordCount())
            assertEquals("[]", engine.recordAdr0002())
        }
    }
}
