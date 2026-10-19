// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

/**
 * The names this destination keeps in the `SecretVault` (FR-SND-006).
 *
 * The `pending.*` names hold one sign-in in progress: what the app sent when it opened the browser, and what the
 * browser brought back. They are deleted as soon as the sign-in is finished or refused, so a code or a verifier is
 * never reused.
 */
object DriveVaultNames {
    const val REFRESH_TOKEN = "drive.refresh_token"

    /** Present when Google refused the stored sign-in: the person is asked to sign in again rather than to connect. */
    const val SIGN_IN_AGAIN = "drive.sign_in_again"

    const val PENDING_VERIFIER = "drive.pending.verifier"
    const val PENDING_STATE = "drive.pending.state"
    const val PENDING_CODE = "drive.pending.code"
    const val PENDING_RETURNED_STATE = "drive.pending.returned_state"
    const val PENDING_ERROR = "drive.pending.error"

    val PENDING = listOf(PENDING_VERIFIER, PENDING_STATE, PENDING_CODE, PENDING_RETURNED_STATE, PENDING_ERROR)
}

/**
 * The reason keys this destination reports in [app.openscanner.feature.sendto.api.UploadResult.Retry] and
 * [app.openscanner.feature.sendto.api.UploadResult.Failed]. Plain strings: the upload queue maps them to its own text.
 */
object DriveReasons {
    /** The person has not allowed destination traffic in the egress settings. */
    const val EGRESS_BLOCKED = "egress_blocked"

    /** The network failed or the connection dropped. */
    const val NETWORK = "drive_network"

    /** Drive asked the app to slow down (429, or a 403 rate or quota reason). */
    const val RATE_LIMITED = "drive_rate_limited"

    /** Drive or Google's sign-in service answered with a server error. */
    const val UNAVAILABLE = "drive_unavailable"

    /** The person's Drive is full. Not retried: it needs them to free space. */
    const val STORAGE_FULL = "drive_storage_full"

    /** A folder the app had found was deleted meanwhile; the next attempt finds or creates it again. */
    const val FOLDER_GONE = "drive_folder_gone"

    /** A resumable session Drive no longer knows; the next attempt starts a new one. */
    const val SESSION_EXPIRED = "drive_session_expired"

    /** The file the queue prepared is no longer on the device. */
    const val FILE_MISSING = "drive_file_missing"

    /** Drive refused the request for a reason retrying will not change. */
    const val REFUSED = "drive_refused"

    /**
     * Drive answered with something this client does not understand, such as a session at an address it does not
     * trust.
     */
    const val BAD_REPLY = "drive_bad_reply"

    /** Google refused this build's client id: a configuration problem, not the person's. */
    const val CLIENT_REFUSED = "drive_client_refused"

    /** A Google Doc or Sheet names a library document, and that document is gone (the queue's own key, `document_missing`). */
    const val DOCUMENT_MISSING = "document_missing"

    /** The document has no recognised text, so there is no Google Doc to make (FR-SND-014). Not retried. */
    const val DOCS_NO_TEXT = "docs_no_text"

    /** The document has no table, so there is no Google Sheet to make (FR-SND-014). Not retried. */
    const val SHEETS_NO_TABLE = "sheets_no_table"
}
