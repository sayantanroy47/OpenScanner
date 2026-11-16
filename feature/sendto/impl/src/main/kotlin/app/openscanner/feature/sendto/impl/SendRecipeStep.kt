// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.domain.recipe.RecipeStepExecutor
import app.openscanner.core.domain.recipe.StepContext
import app.openscanner.core.domain.recipe.StepOutcome
import app.openscanner.core.model.DocumentId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Sends the published document to a destination (FR-SND-*, FR-WFL-003 phase 5.5). It runs after the document is published, so it is given
 * the new document's id, and it goes through the same [SendQueue] as the Send screen: the no-duplicate rule holds, so a document already
 * at the destination with the same content is recorded as sent and not sent again.
 *
 * The step takes one parameter, `destination`: the destination's id as the Send screen names it.
 */
@ContributesIntoSet(AppScope::class)
@Inject
class SendRecipeStep(
    private val sendQueue: SendQueue,
) : RecipeStepExecutor {
    override val type: String = TYPE

    override val afterPublish: Boolean = true

    override fun validate(params: JsonObject): String? = problemOf(params)

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome {
        val destination = destinationOf(params)?.takeIf { it.isNotBlank() } ?: return StepOutcome.Failed(REASON_NO_DESTINATION)
        return outcomeOf(sendQueue.request(DocumentId(context.documentId), destination, inboxRemove = false))
    }

    companion object {
        const val TYPE: String = "send"
        const val REASON_NO_DESTINATION = "recipe_send_no_destination"
        const val REASON_NO_DOCUMENT = "recipe_send_no_document"

        /** What the step reports for the send queue's answer: a document already at the destination counts as sent. */
        internal fun outcomeOf(request: SendRequest): StepOutcome = when (request) {
            is SendRequest.Queued, is SendRequest.AlreadySent -> StepOutcome.Succeeded()
            SendRequest.NoDestination -> StepOutcome.Failed(REASON_NO_DESTINATION)
            SendRequest.NoDocument -> StepOutcome.Failed(REASON_NO_DOCUMENT)
        }

        /** The reason the parameters are unusable, or null: a destination is required. */
        internal fun problemOf(params: JsonObject): String? =
            if (destinationOf(params).isNullOrBlank()) "destination is required" else null

        internal fun destinationOf(params: JsonObject): String? =
            (params["destination"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}
