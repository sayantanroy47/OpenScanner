// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.domain.pdf.PdfPasswords
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProtectionKeyTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `the key is made once and read back the same on the next send`() {
        val file = File(temp.root, ProtectionKey.FILE)

        val first = ProtectionKey.load(file)
        val second = ProtectionKey.load(file)

        assertEquals(32, first.size)
        assertArrayEquals(first, second)
    }

    @Test
    fun `a key file of the wrong length is replaced rather than used`() {
        val file = File(temp.root, ProtectionKey.FILE).apply { writeBytes(ByteArray(5)) }

        val key = ProtectionKey.load(file)

        assertEquals(32, key.size)
        assertArrayEquals(key, file.readBytes())
    }

    @Test
    fun `the key is written in one step, leaving no temporary file beside it`() {
        val file = File(temp.root, ProtectionKey.FILE)

        val key = ProtectionKey.load(file)

        assertArrayEquals(key, file.readBytes())
        assertFalse(File(file.path + ".tmp").exists())
    }

    @Test
    fun `the owner password is the same string every send makes for the same password`() {
        val key = ProtectionKey.load(File(temp.root, ProtectionKey.FILE))

        val first = PdfPasswords.keyedOwner(key, "s3cret")
        val retry = PdfPasswords.keyedOwner(key, "s3cret")

        assertEquals(first, retry)
        assertTrue(first.toByteArray(Charsets.UTF_8).size <= PdfPasswords.MAX_BYTES)
    }

    @Test
    fun `the owner password is not the recipient's password nor the name of the copy`() {
        val key = ProtectionKey.load(File(temp.root, ProtectionKey.FILE))

        val owner = PdfPasswords.keyedOwner(key, "s3cret")

        assertNotEquals("s3cret", owner)
        assertNotEquals(ProtectionKey.digest(key, "s3cret"), owner)
    }

    @Test
    fun `a different install's key gives a different owner password`() {
        val mine = ProtectionKey.load(File(temp.root, "a.key"))
        val other = ProtectionKey.load(File(temp.root, "b.key"))

        assertNotEquals(PdfPasswords.keyedOwner(mine, "s3cret"), PdfPasswords.keyedOwner(other, "s3cret"))
    }

    @Test
    fun `the digest that names a copy changes with the password`() {
        val key = ProtectionKey.load(File(temp.root, ProtectionKey.FILE))

        assertEquals(ProtectionKey.digest(key, "one"), ProtectionKey.digest(key, "one"))
        assertNotEquals(ProtectionKey.digest(key, "one"), ProtectionKey.digest(key, "two"))
    }
}
