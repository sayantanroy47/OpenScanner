// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * SHA-256 of a stream, as lower-case hex (phase 2.4, NFR-REL-003).
 *
 * The hash is what makes a send idempotent: it is the content's identity at the destination, and a file already there with the
 * same hash is not sent again. The stream is read once and not closed; the caller owns it.
 */
fun InputStream.sha256Hex(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** SHA-256 of a file's bytes, as lower-case hex. */
fun File.sha256Hex(): String = inputStream().use { it.sha256Hex() }
