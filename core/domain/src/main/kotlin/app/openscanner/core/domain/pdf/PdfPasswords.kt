// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import java.security.SecureRandom

/**
 * The rules for passwords on a PDF written by this app (FR-PDF-007).
 *
 * AES-256 limits a password to 127 bytes of UTF-8 in the writer's buffer, so a longer one is refused rather than cut short:
 * a truncated password would open the file with something the user did not type. A protected file must have a user password,
 * because "protected" with no password is only a permission list that anyone can lift. When the user sets no owner password
 * and restricts nothing, the owner password is the user password. When something is restricted, it is a random one nobody is
 * shown: a reader that opens a file with its owner password grants every permission, so an owner password equal to the user
 * password would make the restrictions bind no one.
 */
object PdfPasswords {
    const val MAX_BYTES = 127

    /** Why the pair of passwords cannot protect a file, or null when it can. [confirmation] is the repeated user password, when the form has one. */
    fun problem(userPassword: String, ownerPassword: String, confirmation: String? = null): String? = when {
        userPassword.isEmpty() -> REASON_EMPTY
        bytesOf(userPassword) > MAX_BYTES || bytesOf(ownerPassword) > MAX_BYTES -> REASON_TOO_LONG
        confirmation != null && confirmation != userPassword -> REASON_MISMATCH
        else -> null
    }

    /** The owner password a protected file is written with: the one given, or the user password when none is. */
    fun ownerFor(userPassword: String, ownerPassword: String): String = ownerPassword.ifEmpty { userPassword }

    /**
     * The owner password a protected file is written with when [restricted] says whether any permission is withheld: the one
     * given; else, for a restricted file, a random one that is never shown, so the restrictions hold for whoever knows the user
     * password; else the user password.
     */
    fun ownerFor(userPassword: String, ownerPassword: String, restricted: Boolean): String = when {
        ownerPassword.isNotEmpty() -> ownerPassword
        restricted -> randomOwner()
        else -> userPassword
    }

    /** 32 random bytes as 64 hex digits: inside [MAX_BYTES], and ASCII, so every writer encodes it the same way. */
    private fun randomOwner(): String {
        val bytes = ByteArray(RANDOM_OWNER_BYTES).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private const val RANDOM_OWNER_BYTES = 32

    private fun bytesOf(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    const val REASON_EMPTY = "pdf_password_empty"
    const val REASON_TOO_LONG = "pdf_password_too_long"
    const val REASON_MISMATCH = "pdf_password_mismatch"
}
