// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

/**
 * The rules for passwords on a PDF written by this app (FR-PDF-007).
 *
 * AES-256 limits a password to 127 bytes of UTF-8 in the writer's buffer, so a longer one is refused rather than cut short:
 * a truncated password would open the file with something the user did not type. A protected file must have a user password,
 * because "protected" with no password is only a permission list that anyone can lift; the owner password defaults to the
 * user password, so the restrictions have an owner to hold them when the user does not set one.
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

    private fun bytesOf(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    const val REASON_EMPTY = "pdf_password_empty"
    const val REASON_TOO_LONG = "pdf_password_too_long"
    const val REASON_MISMATCH = "pdf_password_mismatch"
}
