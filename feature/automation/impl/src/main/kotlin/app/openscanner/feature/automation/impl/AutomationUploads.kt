// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import app.openscanner.core.model.DocumentId

/**
 * Starts an upload for an automation (M7 7.5, FR-WFL-004). The upload queue lives in `feature:sendto:impl`, which this module may not
 * depend on, so the app supplies this port over `SendQueue.request` and maps its answer to [AutomationUploadStart].
 */
interface AutomationUploads {
    /** Queues [documentId] for [destination] (a destination id, or `profile:<id>`). */
    suspend fun request(documentId: DocumentId, destination: String): AutomationUploadStart
}

/** What the upload queue said about an automation's request. */
sealed interface AutomationUploadStart {
    /** The send was queued. [started] is false when the same content was already queued or running, and nothing new started. */
    data class Queued(val jobId: Long, val started: Boolean) : AutomationUploadStart

    /** The same content is already at the destination, so nothing is sent again. */
    data class AlreadySent(val jobId: Long) : AutomationUploadStart

    /** There is no such destination in this build, or it is not offered. */
    data object NoDestination : AutomationUploadStart

    /** The document no longer exists. */
    data object NoDocument : AutomationUploadStart
}
