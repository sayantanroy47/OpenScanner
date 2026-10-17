// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The SHA-256 a send uses as a file's identity at its destination (phase 2.4, NFR-REL-003). */
class DigestsTest {
    @Test
    fun `an empty stream hashes to the SHA-256 of nothing`() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", "".byteInputStream().sha256Hex())
    }

    @Test
    fun `a known string hashes to its published SHA-256`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", "abc".byteInputStream().sha256Hex())
    }

    @Test
    fun `a file and its bytes hash the same`() {
        val file = File.createTempFile("digest", ".bin").apply {
            writeBytes("abc".toByteArray())
            deleteOnExit()
        }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", file.sha256Hex())
    }

    @Test
    fun `a stream longer than one read buffer is hashed in full`() {
        // 200 KiB spans several 64 KiB reads, so a buffer that drops its tail would change the digest.
        val bytes = ByteArray(200 * 1024) { (it % 251).toByte() }
        val expected = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, bytes.inputStream().sha256Hex())
    }
}
