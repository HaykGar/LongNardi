package com.haykg.nardi.engine

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * JNI smoke test on the build machine's JVM, against libnardi built for the host
 * (Gradle passes -Dnardi.hostLib and -Dnardi.fixtures). It checks that the wrapper
 * hands back the C API's values unchanged, not the game logic itself.
 */
class NardiEngineJvmTest {
    private val fixturesDir = File(System.getProperty("nardi.fixtures") ?: error("-Dnardi.fixtures not set"))

    @Test
    fun startPositionMatchesSharedFixture() = runBlocking {
        val fx = StartPositionFixture.parse(File(fixturesDir, "start_position.json").readText())
        NardiEngine().use { assertEngineMatches(it, fx) }
    }

    @Test
    fun failedCallReportsTheEngineError() = runBlocking {
        NardiEngine().use { engine ->
            engine.reset()
            assertTrue(engine.setPosition(engine.board(), 0))
            assertEquals(1, engine.setDice(6, 6))
            assertFalse(engine.applyHumanMove(9999))
            assertTrue(engine.lastError().isNotEmpty())
            try {
                engine.optionBoard(9999)
                fail("optionBoard out of range should throw")
            } catch (e: NardiException) {
                assertTrue(e.message!!.contains("out of range"))
            }
        }
    }

    @Test
    fun callsFromManyThreadsAreSerialisedOnTheEngineThread() = runBlocking {
        NardiEngine().use { engine ->
            engine.reset()
            val boards = (1..16).map {
                async(Dispatchers.Default) { List(50) { engine.board().sum() } }
            }.awaitAll()
            assertTrue(boards.flatten().all { it == 0 })
        }
    }

    @Test
    fun closedEngineRefusesCalls() = runBlocking {
        val engine = NardiEngine()
        engine.close()
        try {
            engine.board()
            fail("closed engine should refuse calls")
        } catch (e: IllegalStateException) {
            // expected
        }
    }

    @Test
    fun theEngineReportsTheSharedEngineVersion() {
        val want = System.getProperty("nardi.engineVersion") ?: error("-Dnardi.engineVersion not set")
        org.junit.Assert.assertEquals(want, NardiEngine.engineVersion())
    }

    @Test
    fun crossThreadReviewCallsAfterCloseAreHarmless() {
        val engine = NardiEngine()
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val pollers = List(4) { kotlin.concurrent.thread { while (!stop.get()) { engine.reviewProgress(); engine.reviewCancel() } } }
        Thread.sleep(20)
        engine.close() // must not race a poller into a destroyed handle
        Thread.sleep(20)
        stop.set(true)
        pollers.forEach { it.join() }
        org.junit.Assert.assertEquals(0f, engine.reviewProgress())
    }
}
