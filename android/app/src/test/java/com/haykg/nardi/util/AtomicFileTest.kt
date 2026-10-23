package com.haykg.nardi.util

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [writeAtomically]: whole contents or none, no temp files left behind, safe with concurrent writers. */
class AtomicFileTest {
    private val dir: File = Files.createTempDirectory("atomic").toFile()

    @After
    fun tearDown() { dir.deleteRecursively() }

    @Test
    fun writesAndReplacesTheWholeFileAndLeavesNoTempFile() {
        val f = File(dir, "sub/games.json")
        f.writeAtomically("first")
        assertEquals("first", f.readText())
        f.writeAtomically("second, longer")
        assertEquals("second, longer", f.readText())
        assertEquals(listOf("games.json"), f.parentFile!!.list()!!.toList())
    }

    @Test
    fun aCachedCopyIsReplacedWhenItsBytesChangeEvenAtTheSameSize() {
        val f = File(dir, "models/vzg0.nardiw")
        assertTrue("first copy", f.ensureContents(byteArrayOf(1, 2, 3)))
        assertEquals(false, f.ensureContents(byteArrayOf(1, 2, 3)))
        assertTrue("retrained, same size", f.ensureContents(byteArrayOf(1, 2, 4)))
        assertEquals(listOf<Byte>(1, 2, 4), f.readBytes().toList())
    }

    @Test
    fun concurrentWritersEachLeaveACompleteFile() {
        val f = File(dir, "model.bin")
        val payloads = List(8) { i -> ByteArray(200_000) { (i + 1).toByte() } }
        val go = CountDownLatch(1)
        val writers = payloads.map { p -> thread { go.await(); repeat(5) { f.writeAtomically(p) } } }
        go.countDown()
        writers.forEach { it.join() }
        val got = f.readBytes()
        assertTrue("one writer's bytes, whole", payloads.any { it.contentEquals(got) })
        assertEquals(listOf("model.bin"), dir.list()!!.toList())
    }
}
