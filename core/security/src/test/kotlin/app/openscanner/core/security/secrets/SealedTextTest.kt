// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SealedTextTest {
    private val sealer = SealedText(TestAead.create())

    @Test
    fun `a sealed text opens to the text it was made from, under the same row`() {
        val sealed = sealer.seal("WIFI:S:Cafe;T:WPA;P:hunter2;;", "b_1")
        assertEquals("WIFI:S:Cafe;T:WPA;P:hunter2;;", sealer.open(sealed, "b_1"))
    }

    @Test
    fun `the sealed form starts with the marker and does not contain the text`() {
        val sealed = sealer.seal("hunter2-wifi-password", "b_2")
        assertTrue(sealed.startsWith(SealedText.PREFIX))
        assertFalse(sealed.contains("hunter2"))
        assertFalse(sealed.contains("wifi"))
    }

    @Test
    fun `the same text seals to a different value each time, because the nonce is random`() {
        val first = sealer.seal("same", "b_3")
        val second = sealer.seal("same", "b_3")
        assertNotEquals(first, second)
        assertEquals("same", sealer.open(first, "b_3"))
        assertEquals("same", sealer.open(second, "b_3"))
    }

    @Test
    fun `a value moved onto another row does not open there`() {
        val sealed = sealer.seal("secret", "b_4")
        assertThrows(SecretTamperedException::class.java) { sealer.open(sealed, "b_5") }
    }

    @Test
    fun `an edited value does not open`() {
        val sealed = sealer.seal("secret", "b_6")
        val index = SealedText.PREFIX.length + 10
        val flipped = if (sealed[index] == 'A') 'B' else 'A'
        val edited = sealed.substring(0, index) + flipped + sealed.substring(index + 1)
        assertThrows(SecretTamperedException::class.java) { sealer.open(edited, "b_6") }
    }

    @Test
    fun `a marker followed by text that is not base64 does not open`() {
        assertThrows(SecretTamperedException::class.java) { sealer.open("v1:!!!not base64!!!", "b_7") }
    }

    @Test
    fun `text written before sealing is read as it was written`() {
        assertEquals("plain old text", sealer.open("plain old text", "b_8"))
        assertFalse(sealer.isSealed("plain old text"))
    }

    @Test
    fun `text that only looks like the marker halfway through is not sealed`() {
        assertFalse(sealer.isSealed("text v1: in the middle"))
        assertTrue(sealer.isSealed("v1:abc"))
    }

    @Test
    fun `an empty text seals and opens`() {
        assertEquals("", sealer.open(sealer.seal("", "b_9"), "b_9"))
    }

    @Test
    fun `a value sealed under another key does not open`() {
        val other = SealedText(TestAead.create())
        val sealed = other.seal("secret", "b_10")
        assertThrows(SecretTamperedException::class.java) { sealer.open(sealed, "b_10") }
    }

    @Test
    fun `non-ASCII text round-trips`() {
        val text = "Café — 東京 — ١٢٣"
        assertEquals(text, sealer.open(sealer.seal(text, "b_11"), "b_11"))
    }

    @Test
    fun `a barcode written before sealing that starts with the marker is not sealed, so it can be sealed now`() {
        val legacy = "v1:12345670"
        assertTrue(sealer.isSealed(legacy))
        assertFalse(sealer.isSealed(legacy, "b_12"))
        assertTrue(sealer.isSealed(sealer.seal("v1:12345670", "b_12"), "b_12"))
    }
}
