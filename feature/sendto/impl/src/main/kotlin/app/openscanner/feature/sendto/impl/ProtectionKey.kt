// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * This install's random key for protected sends. It names a protected copy by a keyed digest of its password, so a changed password
 * is a different file and an unchanged one is reused. The owner password of the copy is derived from the same key by
 * [app.openscanner.core.domain.pdf.PdfPasswords.keyedOwner] (A10-202, A4c-016), so the send path has one rule for it, shared with the
 * core. The key is created once in the app's files and read back after that, so a retry writes the same bytes.
 */
internal object ProtectionKey {
    /** The file in the app's files that holds the key. */
    const val FILE = "send-protection.key"

    private const val BYTES = 32
    private const val HMAC = "HmacSHA256"

    /**
     * The key in [file]: read when it is there at the right length, else created. Synchronised, because two sends protected at once
     * could both find no key file and write two different keys.
     */
    @Synchronized
    fun load(file: File): ByteArray {
        if (file.isFile && file.length() == BYTES.toLong()) return file.readBytes()
        val key = ByteArray(BYTES).also { SecureRandom().nextBytes(it) }
        // Written to a temporary file, synced to disk and renamed over the key, so a write that is interrupted never leaves a key of the
        // wrong length behind, which would be replaced by a new key and change every protected copy's name and owner password.
        val temporary = File(file.path + ".tmp")
        FileOutputStream(temporary).use { out ->
            out.write(key)
            out.flush()
            out.fd.sync()
        }
        // File.renameTo does not replace an existing file on Windows, and the wrong-length key being replaced is exactly that case, so the
        // move replaces it explicitly. Where an atomic replace is not supported, a plain replacing move is used instead.
        try {
            try {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            Files.deleteIfExists(temporary.toPath())
            throw IOException("the protection key could not be saved", e)
        }
        return key
    }

    /** HMAC-SHA256 of [password] under [key], as hex: the name a protected copy is kept under. */
    fun digest(key: ByteArray, password: String): String {
        val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(key, HMAC)) }
        return mac.doFinal(password.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
