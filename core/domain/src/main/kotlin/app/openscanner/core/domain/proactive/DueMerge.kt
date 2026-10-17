// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

/** What a new reading of a document's text changes in the due dates kept for it (M6 6.3, FR-AI-011). */
data class DuePlan(
    /** Candidates that are new: no row for their kind and date exists. */
    val insert: List<DueCandidate>,
    /** Ids of suggestions the new reading no longer finds. */
    val delete: List<Long>,
)

/**
 * Merges a new reading into the rows already kept, without losing anything the person decided (FR-AI-011).
 *
 * The key of a due date is its kind and its date. A row whose key is still found stays as it is, whatever its state, so a
 * reminder that was set is not set again and a dismissed date is not offered again. A plain suggestion the new reading no
 * longer finds is removed, because the text it came from has changed. A reminder or a dismissal the new reading does not find
 * is kept: the person decided it, and a text that moved should not undo that.
 */
object DueMerge {
    fun plan(existing: List<DueRecord>, candidates: List<DueCandidate>): DuePlan {
        val found = candidates.mapTo(HashSet()) { it.kind to it.date }
        val kept = existing.mapTo(HashSet()) { it.kind to it.date }
        val insert = candidates.filter { (it.kind to it.date) !in kept }
        val delete = existing
            .filter { (it.kind to it.date) !in found && it.state == DueState.SUGGESTED }
            .map { it.id }
        return DuePlan(insert = insert, delete = delete)
    }
}
