// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64
import kotlin.random.Random

/**
 * Microsoft's quickXorHash against vectors worked out by hand from the documented rule (NFR-REL-003): each byte is
 * XORed into a 160-bit
 * buffer at bit `11 * index mod 160`, wrapping; the length, eight bytes little-endian, goes into the last eight bytes
 * of the buffer.
 */
class QuickXorHashTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun base64Of(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    @Test
    fun `an empty file hashes to twenty zero bytes`() {
        assertThat(QuickXorHash.of(ByteArray(0))).isEqualTo("AAAAAAAAAAAAAAAAAAAAAAAAAAA=")
    }

    @Test
    fun `one byte sets its bits at offset zero, and its length in the last eight bytes`() {
        // 0x61 is bits 0, 5 and 6; the length 1 is XORed into byte 12, the first of the last eight.
        val expected = ByteArray(20).also {
            it[0] = 0x61
            it[12] = 0x01
        }

        assertThat(QuickXorHash.of("a".toByteArray())).isEqualTo(base64Of(expected))
    }

    @Test
    fun `the second byte starts eleven bits along, and its high bits wrap into the next byte`() {
        // Byte 0 is 0x61 at offset 0. Byte 1 is 0x62 (bits 1, 5, 6) at offset 11: bits 12, 16 and 17.
        val expected = ByteArray(20).also {
            it[0] = 0x61
            it[1] = 0x10
            it[2] = 0x03
            it[12] = 0x02
        }

        assertThat(QuickXorHash.of("ab".toByteArray())).isEqualTo(base64Of(expected))
    }

    @Test
    fun `a byte past the buffer's end wraps around to the start`() {
        // Byte 14 starts at offset 154. Its top bit (7) lands at 161, which wraps to bit 1 of byte 0.
        val input = ByteArray(15).also { it[14] = 0x80.toByte() }
        val expected = ByteArray(20).also {
            it[0] = 0x02
            it[12] = 0x0F
        }

        assertThat(QuickXorHash.of(input)).isEqualTo(base64Of(expected))
    }

    @Test
    fun `a file hashes the same whether it is read in one buffer or as bytes`() {
        val bytes = Random(7).nextBytes(200_000)
        val file = temp.newFile("scan.pdf").apply { writeBytes(bytes) }

        assertThat(QuickXorHash.of(file)).isEqualTo(QuickXorHash.of(bytes))
    }

    @Test
    fun `a hasher's answer is the same whenever it is asked`() {
        val hasher = QuickXorHash.Hasher()
        "ab".toByteArray().forEach(hasher::update)
        val first = hasher.base64()

        assertThat(hasher.base64()).isEqualTo(first)
        assertThat(first).isEqualTo(QuickXorHash.of("ab".toByteArray()))
    }
}
