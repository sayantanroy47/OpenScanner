// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

/** The SHA-1 values Box compares and checks (FR-SND-009). */
class BoxDigestTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `the SHA-1 of a file is the standard test vector, in hex`() {
        val file = temp.newFile("abc.bin").apply { writeBytes("abc".toByteArray()) }

        assertThat(BoxDigest.sha1Hex(file)).isEqualTo("a9993e364706816aba3e25717850c26c9cd0d89d")
    }

    @Test
    fun `a part's digest reads only its own range, as base64`() {
        val file = temp.newFile("range.bin").apply { writeBytes("xabcx".toByteArray()) }
        val expected = Base64.getEncoder().encodeToString(
            byteArrayOf(
                0xa9.toByte(), 0x99.toByte(), 0x3e, 0x36, 0x47, 0x06, 0x81.toByte(), 0x6a, 0xba.toByte(), 0x3e,
                0x25, 0x71, 0x78, 0x50, 0xc2.toByte(), 0x6c, 0x9c.toByte(), 0xd0.toByte(), 0xd8.toByte(), 0x9d.toByte(),
            ),
        )

        assertThat(BoxDigest.sha1Base64(file, offset = 1, length = 3)).isEqualTo(expected)
        assertThat(BoxDigest.sha1Hex(file, offset = 1, length = 3)).isEqualTo("a9993e364706816aba3e25717850c26c9cd0d89d")
    }

    @Test
    fun `a digest over more than one read buffer matches the same bytes read at once`() {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val file = temp.newFile("big.bin").apply { writeBytes(bytes) }

        assertThat(BoxDigest.sha1Hex(file)).isEqualTo(sha1Hex(bytes))
        assertThat(BoxDigest.sha1Base64(file, 0, bytes.size.toLong())).isEqualTo(sha1Base64(bytes))
    }
}
