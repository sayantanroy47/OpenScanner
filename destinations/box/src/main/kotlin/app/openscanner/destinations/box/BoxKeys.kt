// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.box

/**
 * The names this destination keeps in the `SecretVault` (FR-SND-009).
 *
 * The `pending.*` names hold one sign-in in progress: what the app sent when it opened the browser, and what the browser brought
 * back. They are deleted as soon as the sign-in is finished or refused, so a code or a verifier is never reused.
 */
object BoxVaultNames {
    /** Box rotates the refresh token on every refresh, so this is overwritten each time Box hands out a new one. */
    const val REFRESH_TOKEN = "box.refresh_token"

    /** The account's name, read once after the sign-in, so the connection state needs no request. */
    const val ACCOUNT = "box.account"

    /** Present when Box refused the stored sign-in: the person is asked to sign in again rather than to connect. */
    const val SIGN_IN_AGAIN = "box.sign_in_again"

    const val PENDING_VERIFIER = "box.pending.verifier"
    const val PENDING_STATE = "box.pending.state"
    const val PENDING_CODE = "box.pending.code"
    const val PENDING_RETURNED_STATE = "box.pending.returned_state"
    const val PENDING_ERROR = "box.pending.error"

    val PENDING = listOf(PENDING_VERIFIER, PENDING_STATE, PENDING_CODE, PENDING_RETURNED_STATE, PENDING_ERROR)
}

/**
 * The reason keys this destination reports in [app.openscanner.feature.sendto.api.UploadResult.Retry] and
 * [app.openscanner.feature.sendto.api.UploadResult.Failed]. The egress block uses the shared
 * [app.openscanner.feature.sendto.api.ReasonKeys.EGRESS_BLOCKED].
 */
object BoxReasons {
    /** The network failed or the connection dropped. */
    const val NETWORK = "box_network"

    /** Box asked the app to slow down (429). */
    const val RATE_LIMITED = "box_rate_limited"

    /** Box or its sign-in service answered with a server error. */
    const val UNAVAILABLE = "box_unavailable"

    /** The person's Box is full. Not retried: it needs them to free space. */
    const val STORAGE_FULL = "box_storage_full"

    /** A folder the app had found was deleted meanwhile; the next attempt finds or creates it again. */
    const val FOLDER_GONE = "box_folder_gone"

    /** An upload session Box no longer knows; the next attempt starts a new one. */
    const val SESSION_EXPIRED = "box_session_expired"

    /** The file the queue prepared is no longer on the device. */
    const val FILE_MISSING = "box_file_missing"

    /** Box refused the request for a reason retrying will not change. */
    const val REFUSED = "box_refused"

    /** Box does not accept the name. Not retried: the name needs changing. */
    const val NAME_REFUSED = "box_name_refused"

    /** The file is over the account's per-file size limit (Box's file_size_limit_exceeded). Not retried: the file must be smaller. */
    const val FILE_TOO_LARGE = "box_file_too_large"

    /** A file of the same name appeared while the upload was being prepared. The next attempt looks again. */
    const val CONFLICT = "box_conflict"

    /** Box answered with something this client does not understand. */
    const val BAD_REPLY = "box_bad_reply"

    /** Box refused this build's client id or secret: a configuration problem, not the person's. */
    const val CLIENT_REFUSED = "box_client_refused"
}
