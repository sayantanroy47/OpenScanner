// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/** Dropbox's content hash, the value a retry compares to recognise its own earlier upload (FR-SND-009, NFR-REL-003). */
class DropboxContentHashTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `an empty file hashes to the SHA-256 of the empty string`() {
        val file = temp.newFile("empty.bin")

        assertThat(DropboxContentHash.of(file)).isEqualTo(sha256(ByteArray(0)))
    }

    @Test
    fun `a file within one block is the SHA-256 of the SHA-256 of its bytes`() {
        val bytes = "%PDF-1.7 scan".toByteArray()
        val file = temp.newFile("small.pdf").apply { writeBytes(bytes) }

        assertThat(DropboxContentHash.of(file)).isEqualTo(dropboxContentHash(bytes))
        assertThat(DropboxContentHash.of(file)).isEqualTo(sha256(sha256Bytes(bytes)))
    }

    @Test
    fun `a file over one block is cut at 4 MiB and its blocks are hashed in order`() {
        val bytes = Random(7).nextBytes(DropboxContentHash.BLOCK_BYTES + 10)
        val file = temp.newFile("two-blocks.pdf").apply { writeBytes(bytes) }

        val first = sha256Bytes(bytes.copyOfRange(0, DropboxContentHash.BLOCK_BYTES))
        val second = sha256Bytes(bytes.copyOfRange(DropboxContentHash.BLOCK_BYTES, bytes.size))
        assertThat(DropboxContentHash.of(file)).isEqualTo(sha256(first + second))
        assertThat(DropboxContentHash.of(file)).isEqualTo(dropboxContentHash(bytes))
    }

    @Test
    fun `the final step matches the value Dropbox publishes for its three-block example`() {
        // The block digests and the content_hash from https://www.dropbox.com/developers/reference/content-hash. The file itself is
        // not in the repository, so this checks the last step of the rule against the published numbers.
        val blockDigests = listOf(
            "2a846fa617c3361fc117e1c5c1e1838c336b6a5cef982c1a2d9bdf68f2f1992a",
            "c68469027410ea393eba6551b9fa1e26db775f00eae70a0c3c129a0011a39cf9",
            "7376192de020925ce6c5ef5a8a0405e931b0a9a8c75517aacd9ca24a8a56818b",
        )
        val concatenated = blockDigests.fold(ByteArray(0)) { acc, hex -> acc + hexToBytes(hex) }

        assertThat(sha256(concatenated))
            .isEqualTo("485291fa0ee50c016982abbfa943957bcd231aae0492ccbaa22c58e3997b35e0")
    }

    private fun sha256Bytes(bytes: ByteArray): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun hexToBytes(hex: String): ByteArray = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
