// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ml.onnx

import java.security.MessageDigest

/**
 * One model this app ships, with the hash that proves the file is the one that was reviewed (D4).
 *
 * `docs/models.md` is the register of what each model is and under what licence. The hash here is what ties a
 * file on disk to a row there: a weight swapped for another, truncated, or corrupted in transit does not load,
 * and the failure names the model rather than surfacing as a native crash three layers down.
 */
data class ModelSpec(
    /** A stable name, also the key of the session cache. */
    val id: String,
    /** Lower-case hex SHA-256 of the file. */
    val sha256: String,
) {
    /** Returns [bytes] when they hash to [sha256], and throws [ModelIntegrityException] when they do not. */
    fun verified(bytes: ByteArray): ByteArray {
        val actual = sha256Hex(bytes)
        if (!actual.equals(sha256, ignoreCase = true)) throw ModelIntegrityException(id, sha256, actual)
        return bytes
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/** A model file whose hash does not match the register; the engine falls back or reports it. */
class ModelIntegrityException(
    val modelId: String,
    val expected: String,
    val actual: String,
) : Exception("Model '$modelId' does not match its recorded hash (expected $expected, found $actual)")
