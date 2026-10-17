// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.signature

import kotlinx.serialization.Serializable

/**
 * The signature library's settings (M3 3.4, FR-SIG-002 and FR-SIG-003).
 *
 * Nothing secret is in here: the pictures are sealed in the secret store, and this file says only how the library behaves.
 * [confirmBeforeUse] is the optional re-authentication of FR-SIG-002; the feature reads it only while the app lock is set, so a
 * switch left on when the lock is later removed does nothing. [dateFormat] is the name of the date format a date stamp uses; an
 * unknown name is read by the feature as the default.
 */
@Serializable
data class SignatureSettings(
    /** True when the person must confirm with the app lock's biometric before a signature is placed. */
    val confirmBeforeUse: Boolean = false,
    /** The name of the chosen date-stamp format. */
    val dateFormat: String = DEFAULT_DATE_FORMAT,
) {
    companion object {
        val Default = SignatureSettings()

        /** The settings store the library's switches are kept in. */
        const val STORE = "signatures"

        /** Day, abbreviated month, year: unambiguous to every reader, whatever country they are in. */
        const val DEFAULT_DATE_FORMAT = "DAY_MONTH_YEAR"
    }
}
