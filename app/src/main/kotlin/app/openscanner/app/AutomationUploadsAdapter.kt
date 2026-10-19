// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import app.openscanner.core.model.DocumentId
import app.openscanner.feature.automation.impl.AutomationUploadStart
import app.openscanner.feature.automation.impl.AutomationUploads
import app.openscanner.feature.sendto.impl.SendQueue
import app.openscanner.feature.sendto.impl.SendRequest
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding

/**
 * The automation API's upload command, over the send queue (M7 7.5, FR-WFL-004).
 *
 * Here because a feature may not depend on another feature's implementation: automation names a port, and the app, which sees both,
 * supplies it.
 */
@ContributesBinding(AppScope::class, binding = binding<AutomationUploads>())
@Inject
class SendQueueAutomationUploads(private val queue: SendQueue) : AutomationUploads {
    override suspend fun request(documentId: DocumentId, destination: String): AutomationUploadStart =
        when (val answer = queue.request(documentId, destination)) {
            is SendRequest.Queued -> AutomationUploadStart.Queued(answer.job.id, answer.started)
            is SendRequest.AlreadySent -> AutomationUploadStart.AlreadySent(answer.job.id)
            SendRequest.NoDestination -> AutomationUploadStart.NoDestination
            SendRequest.NoDocument -> AutomationUploadStart.NoDocument
        }
}
