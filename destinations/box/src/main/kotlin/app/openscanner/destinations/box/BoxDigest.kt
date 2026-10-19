// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Base64

/**
 * The SHA-1 digests Box uses (FR-SND-009, NFR-REL-003).
 *
 * Box identifies content by its SHA-1: a file's `sha1` says whether a name in use holds the same bytes, the `Content-MD5` header of a
 * single upload is the SHA-1 in hex (as Box documents it, despite the name), and each part of a chunked upload carries
 * `Digest: sha=<base64 SHA-1 of the part>`. Ranges are read through a [RandomAccessFile] so a large file is never held in memory.
 */
internal object BoxDigest {
    /** The SHA-1 of [length] bytes of [file] from [offset], as lower-case hex. */
    fun sha1Hex(file: File, offset: Long = 0, length: Long = file.length()): String =
        sha1(file, offset, length).joinToString("") { "%02x".format(it) }

    /** The SHA-1 of [length] bytes of [file] from [offset], as standard base64: the value of a `Digest` header. */
    fun sha1Base64(file: File, offset: Long, length: Long): String =
        Base64.getEncoder().encodeToString(sha1(file, offset, length))

    private fun sha1(file: File, offset: Long, length: Long): ByteArray {
        val digest = MessageDigest.getInstance("SHA-1")
        RandomAccessFile(file, "r").use { input ->
            input.seek(offset)
            val buffer = ByteArray(BUFFER_BYTES)
            var left = length
            while (left > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) throw java.io.IOException("The file is shorter than the digest expects")
                digest.update(buffer, 0, read)
                left -= read
            }
        }
        return digest.digest()
    }

    private const val BUFFER_BYTES = 64 * 1024
}
