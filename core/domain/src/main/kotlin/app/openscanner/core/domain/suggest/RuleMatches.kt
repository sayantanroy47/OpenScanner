// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus

/**
 * The rules engine's held matches, as the inbox settles them (M6 6.5 integration).
 *
 * A rule whose match is unsure logs itself as held, with the actions it would run, and waits in the rule log. The inbox shows each
 * held match as a suggestion of kind [SuggestionKinds.RULE]: Apply runs its actions now, Dismiss drops them. The inbox does not run the
 * actions itself: the rules engine does, through this interface, so the rule log stays the one record of what a rule did.
 */
interface HeldRuleActions {
    /** Runs the actions of held entry [entryId] now. False when there is no such held entry. */
    suspend fun apply(entryId: Long): Boolean

    /** Drops held entry [entryId] without running it. False when there is no such held entry. */
    suspend fun dismiss(entryId: Long): Boolean
}

/** Maps the rule log's held entries to inbox suggestions, and back. */
object RuleMatchSuggestions {
    /** A rule match's suggestion id starts with this, so the inbox can tell it from a suggestion stored in the database. */
    const val PREFIX: String = "rule:"

    fun idOf(entryId: Long): String = PREFIX + entryId

    /** The rule log entry a suggestion id names, or null when the id is not a rule match's. */
    fun entryIdOf(suggestionId: String): Long? =
        if (suggestionId.startsWith(PREFIX)) suggestionId.removePrefix(PREFIX).toLongOrNull() else null

    /** The held entries of [entries] as pending suggestions, in the order given. Applied, dismissed and undone entries are not shown. */
    fun from(entries: List<RuleLogEntry>): List<Suggestion> = entries
        .filter { it.status == RuleLogStatus.HELD }
        .map { entry ->
            Suggestion(
                id = idOf(entry.id),
                documentId = entry.documentId,
                kind = SuggestionKinds.RULE,
                value = entry.ruleName,
                targetId = entry.id.toString(),
                // A held match is one the rule was unsure of, so it is never shown as more certain than the rule itself.
                confidence = HELD_CONFIDENCE,
                reason = Reason(Reason.RULE_HELD, entry.ruleName),
                evidence = null,
                status = SuggestionStatus.PENDING,
                createdAt = entry.at,
                resolvedAt = null,
            )
        }

    private const val HELD_CONFIDENCE: Float = 0.5f
}
