// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.datastore.sendto

import kotlinx.serialization.Serializable

/**
 * Where saved exports go and what they are called (M1 1.11-10, FR-SND-002).
 *
 * The folder is a Storage Access Framework **tree URI** the person picked once; the app holds a persisted read/write grant
 * on it, so saving is one tap after the first time and needs no storage permission. It is stored as the string the picker
 * returned, and an unreadable or revoked one is simply asked for again.
 */
@Serializable
data class SendToSettings(
    /** The folder saves go into, or null until the person has chosen one. */
    val defaultFolderUri: String? = null,
    /**
     * The filename template (`{title}`, `{date}`, ...), or null for the app's default. Kept as text because the template
     * language belongs to `core:domain`, which this module does not depend on.
     */
    val filenameTemplate: String? = null,
    /** How many files the person has handed to the share sheet, the print dialog or a folder (M1 1.25-04). */
    val handedOff: Int = 0,
    /** True once the review card has been put in front of the person and answered, either way; it is shown once. */
    val reviewAsked: Boolean = false,
    /**
     * True to look for national ID, tax ID, card and account numbers before a share, and offer a masked copy (FR-SND-018).
     * On by default; the person can turn it off, and the choice is kept.
     */
    val shareSafeCheck: Boolean = true,
) {
    /** True when the review card is due: enough files have gone out, and it has not been asked before. */
    val shouldAskForReview: Boolean get() = !reviewAsked && handedOff >= ASK_FOR_A_REVIEW_AFTER

    companion object {
        val Default = SendToSettings()

        /** A person who has sent five files out of the app has used it for what it is for. */
        const val ASK_FOR_A_REVIEW_AFTER = 5
    }
}
