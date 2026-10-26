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
    /** Every finished document is copied to [defaultFolderUri] as it is finished (FR-SND-003). Off until the person turns it on. */
    val autoExport: Boolean = false,
    /** The format sends and auto-export write: `ExportFormat.id`. Single-file formats only; a folder-shaped export is not offered. */
    val sendFormat: String = "pdf",
    /**
     * "Move to a folder after sending" (FR-SND-003, once called inbox mode): once a document is verified in the device folder, it
     * moves to the library folder [inboxFolderId]. Nothing goes to Trash after sending (Milestone R, the owner's answer). The
     * stored name is the old one, so a setting saved by an earlier build keeps its meaning: on still means "move it".
     */
    val inboxMode: Boolean = false,
    /**
     * The library folder sent documents move to, as a `FolderId` value; null for the default, a top-level folder called "Sent",
     * made the first time a document moves. New in Milestone R, with a default, so older settings files read unchanged.
     */
    val inboxFolderId: String? = null,
    /** Uploads to a cloud destination wait for an unmetered connection (FR-SND-007). */
    val wifiOnly: Boolean = true,
    /** Uploads to a cloud destination wait until the phone is charging. */
    val chargingOnly: Boolean = false,
    /** The address an email is addressed to by default; empty for none (FR-SND-005). */
    val emailRecipient: String = "",
    /** The person's own address, for the "email to myself" preset (FR-SND-005). */
    val emailSelfAddress: String = "",
    /** The subject template, with the file-name tokens; empty uses the app's default. */
    val emailSubject: String = "",
    /** The body template, with the file-name tokens; empty uses the app's default. */
    val emailBody: String = "",
    /** True once the person has been asked to allow notifications for sends, so the question is asked at most once (FR-SND-007). */
    val notificationsAsked: Boolean = false,
    /**
     * True to look for national ID, tax ID, card and account numbers before a share, and offer a masked copy (FR-SND-018).
     * On by default; the person can turn it off, and the choice is kept.
     */
    val shareSafeCheck: Boolean = true,
    /** The apps the person has shared to from this app, newest first, one per app, at most [RecentShareRules.SHOWN] (R.9, D8). */
    val recentShareTargets: List<RecentShareTarget> = emptyList(),
    /**
     * The format a saved place sends, by its destination id (`ExportFormat.id`), for a destination that is not a profile (R.9). A
     * profile keeps its own format. An absent place sends [sendFormat].
     */
    val placeFormats: Map<String, String> = emptyMap(),
    /** The size preset a saved place sends with, by its destination id, for a destination that is not a profile (R.9). */
    val placePresets: Map<String, String> = emptyMap(),
) {
    /** True when the review card is due: enough files have gone out, and it has not been asked before. */
    val shouldAskForReview: Boolean get() = !reviewAsked && handedOff >= ASK_FOR_A_REVIEW_AFTER

    companion object {
        val Default = SendToSettings()

        /** A person who has sent five files out of the app has used it for what it is for. */
        const val ASK_FOR_A_REVIEW_AFTER = 5
    }
}
