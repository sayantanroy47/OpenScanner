// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.api

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.model.Document
import java.io.File

/**
 * The destination extension point (ADR-0014, FR-SND-003 to FR-SND-007).
 *
 * A destination is a plug-in module under `destinations/` that contributes one implementation through a Metro multibinding,
 * so the share sheet, the settings and the upload queue find it without anybody editing them. There are two kinds, because
 * they are used differently:
 *
 * - [UploadDestination] takes a finished file in the background, through the upload queue, with retries, Wi-Fi-only and
 *   charging constraints and an egress ledger entry for every request. A folder the person chose and a cloud drive are both
 *   this.
 * - [IntentDestination] hands the file to an app the person picks, in the foreground, the way a share does. Email is this.
 *
 * Nothing in this module names a destination: the contributions are the only thing that does.
 */
interface DestinationInfo {
    /** A stable id, stored in the queue and in settings. It is never renamed: a rename orphans queued work (see [DestinationIds]). */
    val id: String

    /** Lower sorts first in the share sheet and in settings. */
    val order: Int

    /** The destination's name as the person sees it. */
    fun label(context: Context): String

    /** The mark shown beside the name. */
    val icon: ImageVector

    /**
     * False when this build cannot offer the destination at all, for example a cloud service whose client id was not configured.
     * A destination that is not offered is not registered in the UI: it does not appear as a dead button.
     */
    fun isOffered(): Boolean = true
}

/** A destination the upload queue sends files to in the background (FR-SND-003, FR-SND-006, FR-SND-007). */
interface UploadDestination : DestinationInfo {
    /** What the person has connected. A folder or an email address has no account to be connected to. */
    suspend fun connection(): DestinationConnection = DestinationConnection.NoAccount

    /**
     * The screen that connects the destination, as an intent for a browser or a picker, or null when there is nothing to connect.
     *
     * The intent is started by the screen that shows the destination, and it is never started from a worker.
     */
    fun connectIntent(context: Context): Intent? = null

    /**
     * Completes a connection the person began in [connectIntent], once the app is back in front of them. A no-op for a
     * destination that connects without a browser. Returns whether a connection was completed.
     */
    suspend fun finishConnect(): Boolean = false

    /**
     * Why the last connection attempt was refused, as a string resource for the Settings row, or null when it was not (or the
     * destination is connected). A destination whose setup is checked after its screen closes uses it, so a refused token is
     * said where the person is looking rather than only the next time the setup opens.
     */
    suspend fun connectProblem(): Int? = null

    /** Forgets the connection: the stored sign-in is deleted and nothing is sent until the person connects again. */
    suspend fun disconnect() = Unit

    /**
     * Sends [request] and reports what happened. Called from a worker, once for each attempt. An implementation must be safe to
     * call again with the same content: a retry after a crash is the normal case, not an edge.
     */
    suspend fun upload(request: UploadRequest): UploadResult
}

/** One file to send, as the queue has prepared it. */
data class UploadRequest(
    /** The exported file on the app's own storage. It is read, never moved. */
    val file: File,
    /** The name the file gets at the destination. */
    val displayName: String,
    val mimeType: String,
    /** The SHA-256 of [file]. Stored with the remote id, so the same content is never sent twice (NFR-REL-003). */
    val contentHash: String,
    /** An open resumable session from an earlier attempt, or null. Only a destination that resumes uses it. */
    val resumeToken: String? = null,
    /** A folder under the destination's root, or null for the root itself. */
    val subfolder: String? = null,
    /**
     * What to do when a file of [displayName] is already in the folder (a destination profile's choice, FR-SND-008). A
     * destination that cannot tell names apart treats every policy as [ConflictPolicy.KEEP_BOTH].
     */
    val conflict: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
    /**
     * The library document the file was exported from, or null for a file that is not one (a backup, say). A destination that sends
     * more than the file reads the document's title, tags and recognised text by this id: a Markdown note, a Notion page, a Google
     * Doc (FR-SND-014, FR-SND-015).
     */
    val documentId: String? = null,
    /**
     * Told the bytes the destination has confirmed so far, after each part it sends (a chunk of a resumable upload, say). The
     * queue turns it into the Sending list's progress and into the notification's. A destination that sends in one piece never
     * calls it.
     */
    val onProgress: suspend (sentBytes: Long) -> Unit = {},
)

/**
 * What a destination does when the name it is asked to write is already taken (FR-SND-008).
 *
 * A retry of the *same content* is not a conflict: every destination recognises its own earlier upload by [UploadRequest.contentHash]
 * and reports it as stored, whatever the policy says (NFR-REL-003).
 */
enum class ConflictPolicy {
    /** Write beside it under a free name ("Scan (2).pdf"). The default, and the only safe one for a destination with no names. */
    KEEP_BOTH,

    /** Replace the file that has the name. */
    REPLACE,

    /** Leave the existing file alone and report the send as done, with the existing file's id. */
    SKIP,
}

/** What one [UploadDestination.upload] attempt came to. */
sealed interface UploadResult {
    /** The file is at the destination. [remoteId] is the destination's own id for it. [remoteSize] is what it reports, when it does. */
    data class Stored(val remoteId: String, val remoteSize: Long?) : UploadResult

    /**
     * A transfer that stopped part way through. [resumeToken] lets the next attempt continue rather than start again. Only a
     * destination with resumable uploads returns this. [afterMillis] is the service's own wait (its `Retry-After` on the reply that
     * stopped the transfer), or null to use the queue's backoff; the next attempt does not start before it.
     */
    data class Partial(val resumeToken: String, val sentBytes: Long, val afterMillis: Long? = null) : UploadResult

    /** Try again later. [afterMillis] is the service's own wait (a 429 or 503 `Retry-After`), or null to use the queue's backoff. */
    data class Retry(val reasonKey: String, val afterMillis: Long? = null) : UploadResult

    /** The sign-in is gone or refused. The queue stops this destination's jobs until the person connects again. */
    data object NeedsSignIn : UploadResult

    /** It cannot succeed without the person changing something (the file is too large, the folder is gone). Not retried. */
    data class Failed(val reasonKey: String) : UploadResult
}

/** What the person has connected, as a destination reports it. */
sealed interface DestinationConnection {
    /** The destination needs no account (a folder on this device, an email app). */
    data object NoAccount : DestinationConnection

    data object NotConnected : DestinationConnection

    /** Connected. [account] is the name the service gives the account, when it gives one. */
    data class Connected(val account: String?) : DestinationConnection

    /** Connected once, but the sign-in no longer works. */
    data object SignInAgain : DestinationConnection
}

/** A destination that hands a file to an app the person chooses, in the foreground (FR-SND-005). */
interface IntentDestination : DestinationInfo {
    /**
     * The intent that starts the hand-off: a new email with [MessageContext.attachments] already attached, its subject and
     * body rendered from the person's template for [MessageContext.document].
     */
    suspend fun intent(context: Context, message: MessageContext): Intent
}

/** What an [IntentDestination] needs to compose its message. */
data class MessageContext(
    val document: Document,
    val pageCount: Int,
    /** The file name the attachment carries, as the export named it. */
    val displayName: String,
    val mimeType: String,
    /** Content URIs the receiving app may read for as long as the grant lasts. */
    val attachments: List<Uri>,
)

/**
 * The reason keys a destination may return in [UploadResult.Retry] or [UploadResult.Failed]. The Sending list turns each into words
 * (`os_feature_sendto_impl_reason_*`); a key not listed there reads as a generic failure. A new key is added here and in that list.
 */
object ReasonKeys {
    const val FOLDER_NOT_CHOSEN = "folder_not_chosen"
    const val FOLDER_PERMISSION_LOST = "folder_permission_lost"
    const val FOLDER_WRITE_FAILED = "folder_write_failed"
    const val FOLDER_VERIFY_FAILED = "folder_verify_failed"

    /** The phone's storage is full. Not retried: the person frees space and sends again (a full cloud account is `<service>_storage_full`). */
    const val FOLDER_STORAGE_FULL = "folder_storage_full"

    /**
     * The folder the person chose is no longer there: its SD card was removed, or its grant was revoked and the provider no longer
     * answers for it ([FolderUnavailableException]). Not retried: the person chooses the folder again.
     */
    const val FOLDER_GONE = "folder_gone"

    /** A request the person has not allowed the app to make (the egress consent is off for destinations). */
    const val EGRESS_BLOCKED = "egress_blocked"

    /** The organisation's managed configuration, or this build, does not allow the destination ([DestinationPolicy]). */
    const val NOT_ALLOWED = "not_allowed"
}

/**
 * A folder the person chose that the device no longer gives access to: a removed SD card, a revoked grant, a root the provider no
 * longer answers for. A folder store throws it; the writer reports [ReasonKeys.FOLDER_GONE] and does not retry.
 */
class FolderUnavailableException(cause: Throwable? = null) : Exception("The folder is no longer available", cause)

/**
 * Whether [error] is a write that ran out of space on the device. The provider's stream reports ENOSPC as "No space left on device",
 * and the error may be wrapped, so every cause is read. Shared by the destinations that write to a folder.
 */
fun isOutOfSpace(error: Throwable): Boolean = generateSequence(error) { it.cause }.any { cause ->
    cause.message?.let { it.contains("No space left", ignoreCase = true) || it.contains("ENOSPC") } == true
}

/** The ids of the destinations this app knows. A destination's [DestinationInfo.id] must be one of these, or be a plug-in's own. */
object DestinationIds {
    /** A folder the person chose, through the Storage Access Framework (FR-SND-003). */
    const val FOLDER = "folder"

    /** An email, composed in the person's mail app (FR-SND-005). */
    const val EMAIL = "email"

    /** The "email to myself" preset: the same email, addressed to the person's own address (FR-SND-005). */
    const val EMAIL_SELF = "email-self"

    /** Google Drive, with the `drive.file` scope (FR-SND-006). */
    const val DRIVE = "drive"

    /** OneDrive, personal or work, through Microsoft Graph (FR-SND-009). */
    const val ONEDRIVE = "onedrive"

    /** A SharePoint document library, through Microsoft Graph with the same sign-in as OneDrive (FR-SND-009). */
    const val SHAREPOINT = "sharepoint"

    /** Dropbox, app-folder access (FR-SND-009). */
    const val DROPBOX = "dropbox"

    /** Box (FR-SND-009). */
    const val BOX = "box"

    /** A OneNote section, through Microsoft Graph (FR-SND-014). */
    const val ONENOTE = "onenote"

    /** The recognised text as a Google Doc, through the Drive sign-in (FR-SND-014). */
    const val GOOGLE_DOCS = "google-docs"

    /** The document's tables as a Google Sheet, through the Drive sign-in (FR-SND-014). */
    const val GOOGLE_SHEETS = "google-sheets"

    /** A Notion page, with an internal-integration token the person pastes (FR-SND-014). */
    const val NOTION = "notion"

    /** A Slack channel, through an incoming-webhook address the person pastes (FR-SND-014). */
    const val SLACK = "slack"

    /** An Obsidian or Logseq vault folder: the file plus a Markdown note with frontmatter (FR-SND-015). */
    const val OBSIDIAN = "obsidian"

    /**
     * The id a destination profile is sent under (FR-SND-008): `profile:<profile id>`. The queue resolves it to the profile's
     * destination and options; a rule's "Send to" may name one.
     */
    const val PROFILE_PREFIX = "profile:"

    fun profile(profileId: Long): String = PROFILE_PREFIX + profileId

    /** The profile id in [id], or null when [id] names a destination rather than a profile. */
    fun profileIdOf(id: String): Long? = if (id.startsWith(PROFILE_PREFIX)) id.removePrefix(PROFILE_PREFIX).toLongOrNull() else null
}

/**
 * Which destinations the person's organisation, or this build, allows (FR-INT-004, FR-SEC-014).
 *
 * The app provides one implementation: the managed configuration's allowlist and "no cloud" switch, and the `fossOffline` build,
 * which allows only destinations that never use the network. A destination that is not allowed is treated exactly like one that is
 * not offered: it is not listed, a queued send to it fails with [ReasonKeys.NOT_ALLOWED], and a rule naming it is skipped.
 */
fun interface DestinationPolicy {
    fun allows(destinationId: String): Boolean

    companion object {
        /** Every destination is allowed: an unmanaged device in a networked build. */
        val ALLOW_ALL = DestinationPolicy { true }

        /** The destinations that never leave the device: a folder the person chose, and the mail app hand-off. */
        val LOCAL_ONLY_IDS = setOf(DestinationIds.FOLDER, DestinationIds.OBSIDIAN, DestinationIds.EMAIL, DestinationIds.EMAIL_SELF)
    }
}
