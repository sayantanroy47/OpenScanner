// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

/**
 * Dropbox's `content_hash` for a file (FR-SND-009, NFR-REL-003).
 *
 * The file is cut into 4 MiB blocks; the SHA-256 of each block is concatenated as raw bytes, and the SHA-256 of that is the hash, in
 * lower-case hex. An empty file has no blocks, so its hash is the SHA-256 of the empty string. Dropbox reports the same value on
 * every file's metadata, which is how a retry recognises its own earlier upload without a second copy (the upload's own SHA-256 is
 * not stored there).
 */
internal object DropboxContentHash {
    const val BLOCK_BYTES = 4 * 1024 * 1024

    fun of(file: File): String {
        val digests = java.io.ByteArrayOutputStream()
        FileInputStream(file).use { input ->
            val buffer = ByteArray(BLOCK_BYTES)
            while (true) {
                val filled = fill(input, buffer)
                if (filled == 0) break
                digests.write(sha256(buffer, filled))
            }
        }
        return sha256(digests.toByteArray()).toHex()
    }

    /** Reads until [buffer] is full or the file ends, so every block but the last is exactly [BLOCK_BYTES]. */
    private fun fill(input: InputStream, buffer: ByteArray): Int {
        var filled = 0
        while (filled < buffer.size) {
            val read = input.read(buffer, filled, buffer.size - filled)
            if (read < 0) break
            filled += read
        }
        return filled
    }

    private fun sha256(bytes: ByteArray, length: Int = bytes.size): ByteArray =
        MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, length) }.digest()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
