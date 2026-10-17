// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.domain.rules.RuleSender
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * The rules' send action, through the same queue a person's own send uses (FR-WFL-001, FR-SND-007).
 *
 * A rule that sends a document therefore gets the queue's guarantees for free: one row per document and destination, no second
 * upload of the same content, and the retries and sign-in prompts the Sending list shows.
 */
@ContributesBinding(AppScope::class, binding = binding<RuleSender>())
@SingleIn(AppScope::class)
@Inject
class SendQueueRuleSender(
    private val queue: SendQueue,
) : RuleSender {
    override suspend fun offered(): Set<String> = queue.offeredDestinationIds().toSet()

    override suspend fun send(documentId: DocumentId, destinationId: String): Long? =
        when (val request = queue.request(documentId, destinationId)) {
            is SendRequest.Queued -> request.job.id
            is SendRequest.AlreadySent -> request.job.id
            SendRequest.NoDestination, SendRequest.NoDocument -> null
        }
}
