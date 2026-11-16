// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.random.Random
import kotlin.test.assertFailsWith

/**
 * The `.osbackup` cipher (FR-SND-013, M7 D7): STREAM over AES-256-GCM in 1 MiB segments, with the header as AAD and a key check.
 *
 * The iteration count is lowered to keep the tests quick; the reader takes whatever the header says, so nothing else changes.
 */
class SegmentStreamsTest {
    private val passphrase = "correct horse battery staple"
    private val segment = BackupHeader.SEGMENT_SIZE
    private val sealedSegment = segment + SegmentNonce.TAG_SIZE

    private fun seal(payload: ByteArray, words: String = passphrase): ByteArray {
        val (header, keys) = BackupKeys.create(words.toCharArray(), iterations = TEST_ITERATIONS)
        val out = ByteArrayOutputStream()
        SegmentEncryptingOutputStream(out, header, keys.encryption).use { stream ->
            // Odd-sized writes, so segment boundaries fall inside a write.
            var offset = 0
            while (offset < payload.size) {
                val n = minOf(CHUNK, payload.size - offset)
                stream.write(payload, offset, n)
                offset += n
            }
        }
        return out.toByteArray()
    }

    private fun open(sealed: ByteArray, words: String = passphrase): ByteArray {
        val input = ByteArrayInputStream(sealed)
        val header = BackupHeader.read(input)
        val keys = BackupKeys.open(words.toCharArray(), header)
        return SegmentDecryptingInputStream(input, header, keys.encryption).use { it.readBytes() }
    }

    private fun failure(sealed: ByteArray, words: String = passphrase): BackupError =
        assertFailsWith<BackupException> { open(sealed, words) }.error

    @Test
    fun `every size round trips, including empty and each side of a segment boundary`() {
        listOf(0, 1, segment - 1, segment, segment + 1, 5 * segment).forEach { size ->
            val payload = Random(size).nextBytes(size)
            assertThat(open(seal(payload))).isEqualTo(payload)
        }
    }

    @Test
    fun `the sealed size is the header plus one tag per segment, and an empty payload is one empty segment`() {
        assertThat(seal(ByteArray(0)).size).isEqualTo(BackupHeader.SIZE + SegmentNonce.TAG_SIZE)
        assertThat(seal(ByteArray(segment)).size).isEqualTo(BackupHeader.SIZE + sealedSegment)
        assertThat(seal(ByteArray(segment + 1)).size).isEqualTo(BackupHeader.SIZE + sealedSegment + 1 + SegmentNonce.TAG_SIZE)
    }

    @Test
    fun `the wrong passphrase is refused by the key check, before any segment`() {
        assertThat(failure(seal(Random(1).nextBytes(1000)), words = "not the passphrase")).isEqualTo(BackupError.WRONG_PASSPHRASE)
    }

    @Test
    fun `a flipped byte in any segment is refused as damage`() {
        val sealed = seal(Random(2).nextBytes(3 * segment + 10))
        listOf(
            BackupHeader.SIZE,
            BackupHeader.SIZE + sealedSegment + 5,
            BackupHeader.SIZE + 2 * sealedSegment + 3,
        ).forEach { at ->
            val tampered = sealed.copyOf().also { it[at] = (it[at].toInt() xor 0x01).toByte() }
            assertThat(failure(tampered)).isEqualTo(BackupError.CORRUPT)
        }
    }

    @Test
    fun `a flipped byte in the short last segment is refused too, as the file ending early`() {
        val sealed = seal(Random(12).nextBytes(3 * segment + 10))
        val tampered = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        assertThat(failure(tampered)).isEqualTo(BackupError.TRUNCATED)
    }

    @Test
    fun `a flipped byte in the header fails the key check`() {
        val sealed = seal(Random(3).nextBytes(100))
        // The salt and the nonce prefix are both covered by the key check.
        listOf(16, 33).forEach { at ->
            val tampered = sealed.copyOf().also { it[at] = (it[at].toInt() xor 0x01).toByte() }
            assertThat(failure(tampered)).isEqualTo(BackupError.WRONG_PASSPHRASE)
        }
    }

    @Test
    fun `a file cut at a segment boundary is reported as truncated`() {
        listOf(2 * segment, 2 * segment + 100).forEach { size ->
            val sealed = seal(Random(size).nextBytes(size))
            val cut = sealed.copyOf(BackupHeader.SIZE + 2 * sealedSegment)
            if (cut.size < sealed.size) assertThat(failure(cut)).isEqualTo(BackupError.TRUNCATED)
        }
        val sealed = seal(Random(4).nextBytes(2 * segment))
        val firstOnly = sealed.copyOf(BackupHeader.SIZE + sealedSegment)
        assertThat(failure(firstOnly)).isEqualTo(BackupError.TRUNCATED)
    }

    @Test
    fun `a file with no segment at all is truncated`() {
        val sealed = seal(Random(5).nextBytes(10))
        assertThat(failure(sealed.copyOf(BackupHeader.SIZE))).isEqualTo(BackupError.TRUNCATED)
    }

    @Test
    fun `a file cut inside its last segment is reported as truncated, as an interrupted copy leaves it`() {
        val sealed = seal(Random(6).nextBytes(segment + 500))
        assertThat(failure(sealed.copyOf(sealed.size - 100))).isEqualTo(BackupError.TRUNCATED)
    }

    @Test
    fun `a file cut inside a full segment that is not the last is reported as truncated`() {
        val sealed = seal(Random(13).nextBytes(3 * segment))
        assertThat(failure(sealed.copyOf(BackupHeader.SIZE + sealedSegment + 4000))).isEqualTo(BackupError.TRUNCATED)
    }

    @Test
    fun `a header cut short is truncated, and a file that does not start with the magic is not a backup`() {
        val sealed = seal(Random(7).nextBytes(10))
        assertThat(failure(sealed.copyOf(20))).isEqualTo(BackupError.TRUNCATED)
        assertThat(failure("PK\u0003\u0004 not a backup".toByteArray())).isEqualTo(BackupError.NOT_A_BACKUP)
        assertThat(failure(ByteArray(0))).isEqualTo(BackupError.NOT_A_BACKUP)
    }

    @Test
    fun `swapped segments are refused`() {
        val sealed = seal(Random(8).nextBytes(3 * segment))
        val first = BackupHeader.SIZE
        val second = first + sealedSegment
        val swapped = sealed.copyOf()
        sealed.copyInto(swapped, first, second, second + sealedSegment)
        sealed.copyInto(swapped, second, first, first + sealedSegment)
        assertThat(failure(swapped)).isEqualTo(BackupError.CORRUPT)
    }

    @Test
    fun `a repeated segment, or bytes after the last one, are refused`() {
        val sealed = seal(Random(9).nextBytes(2 * segment))
        val first = sealed.copyOfRange(BackupHeader.SIZE, BackupHeader.SIZE + sealedSegment)
        val repeated =
            sealed.copyOf(BackupHeader.SIZE + sealedSegment) + first + sealed.copyOfRange(BackupHeader.SIZE + sealedSegment, sealed.size)
        assertThat(failure(repeated)).isEqualTo(BackupError.CORRUPT)
        assertThat(failure(sealed + byteArrayOf(1, 2, 3))).isEqualTo(BackupError.CORRUPT)
    }

    @Test
    fun `a newer format, an unknown cipher or an absurd iteration count is refused before any work`() {
        val sealed = seal(Random(10).nextBytes(10))
        val newer = sealed.copyOf().also { ByteBuffer.wrap(it).putShort(4, 2) }
        val cipher = sealed.copyOf().also { it[7] = 9 }
        val costly = sealed.copyOf().also { ByteBuffer.wrap(it).putInt(8, BackupHeader.MAX_ITERATIONS + 1) }
        val segmentSize = sealed.copyOf().also { ByteBuffer.wrap(it).putInt(12, 64) }
        listOf(newer, cipher, costly, segmentSize).forEach { assertThat(failure(it)).isEqualTo(BackupError.UNSUPPORTED_FORMAT) }
    }

    @Test
    fun `two backups of the same bytes share no salt, no nonce and no ciphertext`() {
        val payload = Random(11).nextBytes(500)
        val one = seal(payload)
        val two = seal(payload)
        assertThat(one.copyOfRange(16, 39)).isNotEqualTo(two.copyOfRange(16, 39))
        assertThat(one.copyOfRange(BackupHeader.SIZE, one.size)).isNotEqualTo(two.copyOfRange(BackupHeader.SIZE, two.size))
    }

    @Test
    fun `the nonce is the prefix, the counter big-endian and the last flag`() {
        val prefix = byteArrayOf(1, 2, 3, 4, 5, 6, 7)
        assertThat(SegmentNonce.of(prefix, 0x01020304, last = true).toList())
            .isEqualTo(listOf<Byte>(1, 2, 3, 4, 5, 6, 7, 1, 2, 3, 4, 1))
        assertThat(SegmentNonce.of(prefix, 0, last = false)[11]).isEqualTo(0.toByte())
    }

    private companion object {
        const val TEST_ITERATIONS = 1_000
        const val CHUNK = 300_007
    }
}
