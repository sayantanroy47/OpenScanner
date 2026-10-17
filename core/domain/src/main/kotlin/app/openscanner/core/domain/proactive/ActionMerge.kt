// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

/** What a new reading of a document's text changes in the requests kept for it (M6 6.3, FR-AI-011). */
data class ActionPlan(
    /** Requests that are new: no row with their key exists. */
    val insert: List<ActionCandidate>,
    /** Ids of plain suggestions the new reading no longer finds. */
    val delete: List<Long>,
)

/**
 * Merges a new reading of the requests into the rows already kept (FR-AI-011), by the same rule [DueMerge] uses for dates. The key is
 * the request's text. A row the reading still finds stays as it is, whatever its state. A plain suggestion it no longer finds is
 * removed. A reminder or a dismissal it no longer finds is kept, because the person decided it.
 */
object ActionMerge {
    fun plan(existing: List<ActionRecord>, candidates: List<ActionCandidate>): ActionPlan {
        val found = candidates.mapTo(HashSet()) { it.itemKey }
        val kept = existing.mapTo(HashSet()) { it.itemKey }
        val insert = candidates.filter { it.itemKey !in kept }
        val delete = existing
            .filter { it.itemKey !in found && it.state == DueState.SUGGESTED }
            .map { it.id }
        return ActionPlan(insert = insert, delete = delete)
    }
}
