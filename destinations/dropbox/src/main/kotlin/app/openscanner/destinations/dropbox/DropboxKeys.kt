// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.dropbox

/**
 * The names this destination keeps in the `SecretVault` (FR-SND-009).
 *
 * The `pending.*` names hold one sign-in in progress: what the app sent when it opened the browser, and what the browser brought
 * back. They are deleted as soon as the sign-in is finished or refused, so a code or a verifier is never reused.
 */
object DropboxVaultNames {
    const val REFRESH_TOKEN = "dropbox.refresh_token"

    /** The account's display name, read once after the sign-in, so [app.openscanner.feature.sendto.api.DestinationConnection] needs no request. */
    const val ACCOUNT = "dropbox.account"

    /** Present when Dropbox refused the stored sign-in: the person is asked to sign in again rather than to connect. */
    const val SIGN_IN_AGAIN = "dropbox.sign_in_again"

    const val PENDING_VERIFIER = "dropbox.pending.verifier"
    const val PENDING_STATE = "dropbox.pending.state"
    const val PENDING_CODE = "dropbox.pending.code"
    const val PENDING_RETURNED_STATE = "dropbox.pending.returned_state"
    const val PENDING_ERROR = "dropbox.pending.error"

    val PENDING = listOf(PENDING_VERIFIER, PENDING_STATE, PENDING_CODE, PENDING_RETURNED_STATE, PENDING_ERROR)
}

/**
 * The reason keys this destination reports in [app.openscanner.feature.sendto.api.UploadResult.Retry] and
 * [app.openscanner.feature.sendto.api.UploadResult.Failed]. The egress block uses the shared
 * [app.openscanner.feature.sendto.api.ReasonKeys.EGRESS_BLOCKED].
 */
object DropboxReasons {
    /** The network failed or the connection dropped. */
    const val NETWORK = "dropbox_network"

    /** Dropbox asked the app to slow down (429, or a too-many-writes error). */
    const val RATE_LIMITED = "dropbox_rate_limited"

    /** Dropbox or its sign-in service answered with a server error. */
    const val UNAVAILABLE = "dropbox_unavailable"

    /** The person's Dropbox is full. Not retried: it needs them to free space. */
    const val STORAGE_FULL = "dropbox_storage_full"

    /** An upload session Dropbox no longer knows; the next attempt starts a new one. */
    const val SESSION_EXPIRED = "dropbox_session_expired"

    /** The file the queue prepared is no longer on the device. */
    const val FILE_MISSING = "dropbox_file_missing"

    /** Dropbox refused the request for a reason retrying will not change. */
    const val REFUSED = "dropbox_refused"

    /** The name is not a path Dropbox accepts. Not retried: the name needs changing. */
    const val PATH_REFUSED = "dropbox_path_refused"

    /** A file of the same name appeared while the upload was being prepared. The next attempt looks again. */
    const val CONFLICT = "dropbox_conflict"

    /** Dropbox answered with something this client does not understand. */
    const val BAD_REPLY = "dropbox_bad_reply"

    /** Dropbox refused this build's app key: a configuration problem, not the person's. */
    const val CLIENT_REFUSED = "dropbox_client_refused"
}
