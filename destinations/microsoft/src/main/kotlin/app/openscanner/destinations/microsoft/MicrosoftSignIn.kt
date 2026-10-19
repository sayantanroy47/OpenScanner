// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

/**
 * One sign-in to Microsoft: the scopes it asks for and the vault names it keeps its tokens under (FR-SND-009,
 * FR-SND-014).
 *
 * Each of the three destinations has its own sign-in, so a person can use OneDrive, which needs no administrator
 * consent, without
 * ever granting SharePoint's wider `Sites.ReadWrite.All`. The sign-in in progress is the one shared slot, because
 * Microsoft sends
 * every sign-in back to the same redirect (see [MicrosoftVaultNames.PENDING_KIND]).
 *
 * @param requiredScopes the scopes the upload needs. The consent page lets the person untick one; a token without them
 * is refused.
 */
class MicrosoftSignIn(
    val vaultPrefix: String,
    val scopes: List<String>,
    val requiredScopes: List<String>,
) {
    /** The `scope` parameter: the requested scopes, space separated. */
    val scopeParameter: String get() = scopes.joinToString(" ")

    fun vaultName(suffix: String): String = "$vaultPrefix.$suffix"

    companion object {
        /** The personal and work OneDrive app folder (FR-SND-009). `User.Read` names the account in Settings. */
        val ONEDRIVE = MicrosoftSignIn(
            vaultPrefix = "microsoft.onedrive",
            scopes = listOf("offline_access", "User.Read", "Files.ReadWrite.AppFolder"),
            requiredScopes = listOf("Files.ReadWrite.AppFolder"),
        )

        /**
         * A SharePoint document library. An administrator may need to consent to `Sites.ReadWrite.All` (FR-SND-009).
         */
        val SHAREPOINT = MicrosoftSignIn(
            vaultPrefix = "microsoft.sharepoint",
            scopes = listOf("offline_access", "User.Read", "Sites.ReadWrite.All"),
            requiredScopes = listOf("Sites.ReadWrite.All"),
        )

        /** OneNote pages in a section the person chooses, or in the OpenScanner notebook (FR-SND-014). */
        val ONENOTE = MicrosoftSignIn(
            vaultPrefix = "microsoft.onenote",
            scopes = listOf("offline_access", "User.Read", "Notes.Create", "Notes.ReadWrite"),
            requiredScopes = listOf("Notes.Create", "Notes.ReadWrite"),
        )
    }
}

/**
 * The names this module keeps in the `SecretVault` (FR-SND-009, FR-SND-014).
 *
 * The `pending` names hold the one sign-in in progress: what the app sent when it opened the browser, and what the
 * browser brought
 * back. They are deleted as soon as the sign-in is finished or refused, so a code or a verifier is never reused.
 */
object MicrosoftVaultNames {
    /** Which sign-in ([MicrosoftSignIn.vaultPrefix]) the pending values belong to: one redirect serves all three. */
    const val PENDING_KIND = "microsoft.pending.kind"
    const val PENDING_VERIFIER = "microsoft.pending.verifier"
    const val PENDING_STATE = "microsoft.pending.state"
    const val PENDING_CODE = "microsoft.pending.code"
    const val PENDING_RETURNED_STATE = "microsoft.pending.returned_state"
    const val PENDING_ERROR = "microsoft.pending.error"

    val PENDING = listOf(
        PENDING_KIND,
        PENDING_VERIFIER,
        PENDING_STATE,
        PENDING_CODE,
        PENDING_RETURNED_STATE,
        PENDING_ERROR,
    )

    /** The SharePoint library the person chose: its drive id, and the name the picker showed for it. */
    const val SHAREPOINT_DRIVE_ID = "microsoft.sharepoint.drive_id"
    const val SHAREPOINT_DRIVE_NAME = "microsoft.sharepoint.drive_name"

    /** The OneNote section the person chose: its id, and the name the picker showed for it. */
    const val ONENOTE_SECTION_ID = "microsoft.onenote.section_id"
    const val ONENOTE_SECTION_NAME = "microsoft.onenote.section_name"

    /**
     * The OpenScanner notebook's Scans section, found or created the first time it is needed, when no section was
     * chosen.
     */
    const val ONENOTE_DEFAULT_SECTION_ID = "microsoft.onenote.default_section_id"
}

/**
 * The reason keys this module reports in [app.openscanner.feature.sendto.api.UploadResult.Retry] and
 * [app.openscanner.feature.sendto.api.UploadResult.Failed]. Plain strings: the Sending list maps each to its own words.
 */
object MicrosoftReasons {
    /** The person has not allowed destination traffic in the egress settings. */
    const val EGRESS_BLOCKED = "egress_blocked"

    /** The network failed or the connection dropped. */
    const val NETWORK = "microsoft_network"

    /** Microsoft asked the app to slow down (429), with the wait it gave when it did. */
    const val RATE_LIMITED = "microsoft_rate_limited"

    /** Microsoft answered with a server error. */
    const val UNAVAILABLE = "microsoft_unavailable"

    /** The person's storage is full (507). Not retried: it needs them to free space. */
    const val STORAGE_FULL = "microsoft_storage_full"

    /** An upload session Microsoft no longer knows. The next attempt starts a new one. */
    const val SESSION_EXPIRED = "microsoft_session_expired"

    /** The file the queue prepared is no longer on the device. */
    const val FILE_MISSING = "microsoft_file_missing"

    /** Microsoft refused the request for a reason retrying will not change. */
    const val REFUSED = "microsoft_refused"

    /** Microsoft answered with something this client does not understand. */
    const val BAD_REPLY = "microsoft_bad_reply"

    /** Microsoft refused this build's application id: a configuration problem, not the person's. */
    const val CLIENT_REFUSED = "microsoft_client_refused"

    /** A file of that name appeared between the check and the write. The next attempt sees it and reports it. */
    const val NAME_TAKEN = "microsoft_name_taken"

    /** The drive or notebook the file was going to is gone. The next attempt looks it up again. */
    const val LOCATION_GONE = "microsoft_location_gone"

    /** No SharePoint document library is chosen yet (FR-SND-009). Not retried: the person chooses one in Settings. */
    const val SHAREPOINT_NO_LIBRARY = "sharepoint_no_library"

    /** A page over OneNote's 25 MB limit per part (FR-SND-014). Not retried. */
    const val ONENOTE_TOO_LARGE = "onenote_too_large"
}
