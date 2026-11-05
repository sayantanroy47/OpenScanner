// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The STREAM construction over AES-256-GCM (Hoang, Reyhanitabar, Rogaway, Vizár 2015), as `.osbackup` uses it (M7 D7).
 *
 * The payload is cut into segments of [BackupHeader.SEGMENT_SIZE] plaintext bytes; only the last may be shorter (and it is empty
 * only when the whole payload is). Segment *i* is sealed under the nonce `prefix(7) || i (4, big-endian) || last (1)`, where
 * `last` is 1 for the final segment and 0 for every other, with the header as AAD. So:
 *
 * - a changed byte anywhere fails that segment's tag;
 * - a moved, repeated or swapped segment is opened under the wrong counter and fails;
 * - a file cut at a segment boundary ends on a segment sealed as "not last", which fails as last and opens as not last: that is
 *   reported as [BackupError.TRUNCATED], distinct from tampering.
 */
internal object SegmentNonce {
    fun of(prefix: ByteArray, counter: Int, last: Boolean): ByteArray {
        val nonce = ByteArray(NONCE_SIZE)
        prefix.copyInto(nonce, 0, 0, BackupHeader.NONCE_PREFIX_SIZE)
        nonce[7] = (counter ushr 24).toByte()
        nonce[8] = (counter ushr 16).toByte()
        nonce[9] = (counter ushr 8).toByte()
        nonce[10] = counter.toByte()
        nonce[11] = if (last) 1 else 0
        return nonce
    }

    const val NONCE_SIZE = 12
    const val TAG_BITS = 128
    const val TAG_SIZE = TAG_BITS / 8

    /** The counter is 32 bits: 2^32 segments of 1 MiB is 4 PiB, far past any library, and refused before it can wrap. */
    const val MAX_SEGMENTS = Int.MAX_VALUE.toLong()
}

/**
 * Seals everything written to it into [out], segment by segment, after the header (which it writes first).
 *
 * A full segment is held back until the next byte arrives, because only then is it known not to be the last; [close] seals what
 * is held as the last segment and closes [out]. Memory is two segments, whatever the payload's size.
 */
class SegmentEncryptingOutputStream(
    private val out: OutputStream,
    private val header: BackupHeader,
    private val key: SecretKeySpec,
) : OutputStream() {
    private val aad = header.bytes()
    private val plain = ByteArray(header.segmentSize)
    private val sealed = ByteArray(header.segmentSize + SegmentNonce.TAG_SIZE)
    private var filled = 0
    private var counter = 0L
    private var closed = false

    init {
        out.write(aad)
    }

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        check(!closed) { "closed" }
        var offset = off
        var remaining = len
        while (remaining > 0) {
            // A full buffer with more bytes coming is, by that fact, not the last segment.
            if (filled == plain.size) seal(last = false)
            val n = minOf(remaining, plain.size - filled)
            System.arraycopy(b, offset, plain, filled, n)
            filled += n
            offset += n
            remaining -= n
        }
    }

    override fun flush() {
        out.flush()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            seal(last = true)
            out.flush()
        } finally {
            plain.fill(0)
            out.close()
        }
    }

    private fun seal(last: Boolean) {
        if (counter >= SegmentNonce.MAX_SEGMENTS) throw java.io.IOException("Backup is larger than the format allows")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.ENCRYPT_MODE,
            key,
            GCMParameterSpec(SegmentNonce.TAG_BITS, SegmentNonce.of(header.noncePrefix, counter.toInt(), last)),
        )
        cipher.updateAAD(aad)
        val n = cipher.doFinal(plain, 0, filled, sealed, 0)
        out.write(sealed, 0, n)
        counter++
        filled = 0
    }

    companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/**
 * Opens the segments [input] holds (after the header, which the caller has read) and gives back the payload.
 *
 * Nothing is returned from a segment until its tag has been checked, so a caller never sees a byte that was not authenticated.
 * The end of the payload is the end of the segment sealed as last; a stream that ends any other way throws
 * [BackupError.TRUNCATED], and a segment that does not open throws [BackupError.CORRUPT].
 */
class SegmentDecryptingInputStream(
    private val input: InputStream,
    private val header: BackupHeader,
    private val key: SecretKeySpec,
) : InputStream() {
    private val aad = header.bytes()
    private val sealedSize = header.segmentSize + SegmentNonce.TAG_SIZE

    /** One sealed segment plus one byte of look-ahead, which tells a full segment that is last from one that is not. */
    private val sealed = ByteArray(sealedSize + 1)
    private var carried = 0

    /** A tag's room more than a segment: a provider may ask for the input's length as the output, not the plaintext's. */
    private val plain = ByteArray(header.segmentSize + SegmentNonce.TAG_SIZE)
    private var plainLength = 0
    private var position = 0
    private var counter = 0L
    private var finished = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        while (position == plainLength) {
            if (finished) return -1
            openNext()
        }
        val n = minOf(len, plainLength - position)
        System.arraycopy(plain, position, b, off, n)
        position += n
        return n
    }

    override fun available(): Int = plainLength - position

    override fun close() {
        plain.fill(0)
        input.close()
    }

    private fun openNext() {
        // Fill the segment, and one byte past it: that byte exists exactly when another segment follows.
        var length = carried
        while (length < sealed.size) {
            val n = input.read(sealed, length, sealed.size - length)
            if (n < 0) break
            length += n
        }
        val more = length > sealedSize
        val segmentLength = if (more) sealedSize else length
        if (segmentLength < SegmentNonce.TAG_SIZE) {
            // Nothing (or less than a tag) where a segment must be: the last one never arrived.
            throw BackupException(BackupError.TRUNCATED)
        }
        if (counter >= SegmentNonce.MAX_SEGMENTS) throw BackupException(BackupError.CORRUPT)
        val last = !more
        val opened = open(segmentLength, last)
        if (opened < 0) {
            // A short last segment is the file's end, and it does not open: the file was cut inside a segment, which is what an
            // interrupted copy leaves. A changed byte in it reads the same, so both are refused as truncated.
            if (last && segmentLength < sealedSize) throw BackupException(BackupError.TRUNCATED)
            // A full segment that opens as "not last" but is followed by nothing: the file was cut at a segment boundary.
            if (last && open(segmentLength, last = false) >= 0) throw BackupException(BackupError.TRUNCATED)
            throw BackupException(BackupError.CORRUPT)
        }
        // A segment that is not last must be full; a short one followed by more bytes was not written by this format.
        if (!last && opened != header.segmentSize) throw BackupException(BackupError.CORRUPT)
        plainLength = opened
        position = 0
        counter++
        if (more) {
            sealed[0] = sealed[sealedSize]
            carried = 1
        } else {
            carried = 0
            finished = true
        }
    }

    /** Opens the first [length] bytes of [sealed] into [plain]; the plaintext length, or -1 when the tag does not match. */
    private fun open(length: Int, last: Boolean): Int = try {
        val cipher = Cipher.getInstance(SegmentEncryptingOutputStream.TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            key,
            GCMParameterSpec(SegmentNonce.TAG_BITS, SegmentNonce.of(header.noncePrefix, counter.toInt(), last)),
        )
        cipher.updateAAD(aad)
        cipher.doFinal(sealed, 0, length, plain, 0)
    } catch (_: GeneralSecurityException) {
        -1
    }
}
