// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PinHasherTest {
    /** The lowest work factor the hasher allows, so the suite runs in milliseconds. The default is tested once, below. */
    private val quick = PinHasher(iterations = PinHasher.MIN_ITERATIONS)

    @Test
    fun `the right PIN verifies against its own record`() {
        val record = quick.hash("4826")
        assertTrue(quick.verify("4826", record))
    }

    @Test
    fun `a wrong PIN does not verify`() {
        val record = quick.hash("4826")
        assertFalse(quick.verify("4827", record))
        assertFalse(quick.verify("482", record))
        assertFalse(quick.verify("48260", record))
        assertFalse(quick.verify("", record))
    }

    @Test
    fun `the record is not the PIN`() {
        val record = quick.hash("4826")
        assertFalse(record.contains("4826"))
    }

    @Test
    fun `the same PIN hashed twice gives two different records, because the salt is random`() {
        val first = quick.hash("1234")
        val second = quick.hash("1234")
        assertNotEquals(first, second)
        assertTrue(quick.verify("1234", first))
        assertTrue(quick.verify("1234", second))
    }

    @Test
    fun `the record names its algorithm, its work factor, and carries salt and hash`() {
        val parts = quick.hash("1234").split(":")
        assertEquals(4, parts.size)
        assertEquals("pbkdf2-sha256", parts[0])
        assertEquals(PinHasher.MIN_ITERATIONS, parts[1].toInt())
        assertEquals(PinHasher.SALT_BYTES, java.util.Base64.getDecoder().decode(parts[2]).size)
        assertEquals(PinHasher.HASH_BITS / 8, java.util.Base64.getDecoder().decode(parts[3]).size)
    }

    @Test
    fun `verification uses the work factor stored in the record, not the hasher's own`() {
        val record = PinHasher(iterations = PinHasher.MIN_ITERATIONS).hash("9081")
        val raised = PinHasher(iterations = PinHasher.MIN_ITERATIONS * 2)
        assertTrue(raised.verify("9081", record))
    }

    @Test
    fun `a malformed record verifies nothing rather than throwing`() {
        val good = quick.hash("1234")
        val parts = good.split(":")
        val malformed = listOf(
            "",
            "pbkdf2-sha256",
            "pbkdf2-sha256:1000:abc",
            "md5:${parts[1]}:${parts[2]}:${parts[3]}",
            "pbkdf2-sha256:not-a-number:${parts[2]}:${parts[3]}",
            "pbkdf2-sha256:${PinHasher.MIN_ITERATIONS - 1}:${parts[2]}:${parts[3]}",
            "pbkdf2-sha256:${PinHasher.MAX_ITERATIONS + 1}:${parts[2]}:${parts[3]}",
            "pbkdf2-sha256:${parts[1]}:!!!not-base64!!!:${parts[3]}",
            "pbkdf2-sha256:${parts[1]}:${parts[2]}:",
            "pbkdf2-sha256:${parts[1]}:${parts[2]}:${parts[3]}:extra",
        )
        malformed.forEach { record ->
            assertFalse("record '$record' should verify nothing", quick.verify("1234", record))
        }
    }

    @Test
    fun `a PIN that is not four to eight digits cannot be hashed`() {
        listOf("", "123", "123456789", "12a4", " 1234", "1234 ", "١٢٣٤").forEach { pin ->
            assertThrows(IllegalArgumentException::class.java) { quick.hash(pin) }
        }
    }

    @Test
    fun `a hasher below the minimum work factor is refused`() {
        assertThrows(IllegalArgumentException::class.java) { PinHasher(iterations = PinHasher.MIN_ITERATIONS - 1) }
    }

    @Test
    fun `the default work factor is the OWASP figure`() {
        assertEquals(600_000, PinHasher.DEFAULT_ITERATIONS)
        val record = PinHasher().hash("2468")
        assertEquals("600000", record.split(":")[1])
        assertTrue(PinHasher().verify("2468", record))
    }

    @Test
    fun `PIN policy accepts four to eight ASCII digits only`() {
        listOf("1234", "00000", "123456", "12345678").forEach { assertTrue(PinPolicy.isValid(it)) }
        listOf("", "1", "123", "123456789", "12a4", "1234 ", "-123", "١٢٣٤", "12.4").forEach {
            assertFalse("'$it' should be refused", PinPolicy.isValid(it))
        }
    }
}
