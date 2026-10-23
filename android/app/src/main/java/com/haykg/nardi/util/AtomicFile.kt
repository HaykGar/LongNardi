package com.haykg.nardi.util

import java.io.File
import java.io.IOException

/**
 * Replace this file's contents all at once: write a temp file next to it, then
 * rename it over this one (copy, if the rename fails), so a reader never sees half
 * a file. Each call writes its own temp file (`.<name>.<random>.tmp`), so
 * concurrent writers never interleave; the last rename wins. Throws [IOException].
 */
fun File.writeAtomically(bytes: ByteArray) {
    val dir = absoluteFile.parentFile ?: throw IOException("no parent directory for $this")
    dir.mkdirs()
    val tmp = File.createTempFile(".$name.", ".tmp", dir)
    try {
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(this)) tmp.copyTo(this, overwrite = true)
    } finally {
        tmp.delete() // gone already after a successful rename
    }
}

/** [writeAtomically] with UTF-8 text. */
fun File.writeAtomically(text: String) = writeAtomically(text.toByteArray(Charsets.UTF_8))

/**
 * Make this file hold exactly [bytes], rewriting it ([writeAtomically]) only when
 * it is missing or differs in any byte, not just in size: a retrained model of the
 * same architecture has the same size. Returns true when it wrote.
 */
fun File.ensureContents(bytes: ByteArray): Boolean {
    if (isFile && length() == bytes.size.toLong() && readBytes().contentEquals(bytes)) return false
    writeAtomically(bytes)
    return true
}
