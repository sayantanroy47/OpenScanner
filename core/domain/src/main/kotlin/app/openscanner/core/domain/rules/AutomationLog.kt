// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.domain.recipe.RecipeRunHistory
import app.openscanner.core.domain.recipe.RecipeRunRow
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.CopyQueued
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.util.UUID

/**
 * One line of the one automation log (Milestone R, R.7): what an automation changed on a document (the rule log, with Undo and
 * the held matches), or a run that made copies (the recipe runs, with their progress on the run screen).
 */
sealed interface AutomationLogLine {
    /** When it happened, in epoch milliseconds: the log is newest first. */
    val at: Long

    /** A stable key for a list. */
    val key: String

    data class Changed(val entry: RuleLogEntry) : AutomationLogLine {
        override val at: Long get() = entry.at
        override val key: String get() = "entry:${entry.id}"
    }

    data class CopiesMade(val run: RecipeRunRow) : AutomationLogLine {
        override val at: Long get() = run.createdAt
        override val key: String get() = "run:${run.id}"
    }
}

/** How often an automation has run and when it last did, for the list's "Ran 14 times · today 9:12". */
data class AutomationStats(val runs: Int, val lastAt: Long?)

/**
 * The run ids of copy runs name their automation (R.7): `<automation id>~<random>`, so the log and the list can say which
 * automation a run belongs to. Runs made before R.7 have a bare id and are matched by their recipe's name instead.
 */
object AutomationRunIds {
    private const val SEPARATOR = '~'

    fun next(automationId: AutomationId): String = automationId.value + SEPARATOR + UUID.randomUUID().toString()

    /** The automation a run id names, or null for a run made before R.7. */
    fun automationOf(runId: String): AutomationId? =
        runId.substringBefore(SEPARATOR, missingDelimiterValue = "").takeIf { it.isNotEmpty() }?.let(::AutomationId)
}

/** The one log: the rule log and the copy runs as one list, newest first (R.7). */
class AutomationLog(
    private val store: RuleStore,
    private val history: RecipeRunHistory,
) {
    fun observe(limit: Int): Flow<List<AutomationLogLine>> =
        combine(store.observeEntries(limit), history.observeRuns()) { entries, runs -> merge(entries, runs).take(limit) }

    companion object {
        /**
         * The two logs as one, newest first. A copy an automation queued on its own is one line: the entry that queued it (which
         * opens the run), not the run a second time.
         */
        fun merge(entries: List<RuleLogEntry>, runs: List<RecipeRunRow>): List<AutomationLogLine> {
            val queued = entries.flatMap { entry -> entry.changes.filterIsInstance<CopyQueued>().map { it.runId } }.toSet()
            val lines = entries.map { AutomationLogLine.Changed(it) } +
                runs.filterNot { it.id in queued }.map { AutomationLogLine.CopiesMade(it) }
            return lines.sortedWith(compareByDescending<AutomationLogLine> { it.at }.thenBy { it.key })
        }

        /**
         * How often each of [automations] has run: its applied log entries and its copy runs. A run made before R.7 counts for the
         * automation with its recipe's name, since a converted recipe kept its name.
         */
        fun statsOf(
            automations: List<Automation>,
            entries: List<RuleLogEntry>,
            runs: List<RecipeRunRow>,
        ): Map<AutomationId, AutomationStats> {
            val queued = entries.flatMap { entry -> entry.changes.filterIsInstance<CopyQueued>().map { it.runId } }.toSet()
            return automations.associate { automation -> automation.id to statsOf(automation, entries, runs, queued) }
        }

        private fun statsOf(
            automation: Automation,
            entries: List<RuleLogEntry>,
            runs: List<RecipeRunRow>,
            queued: Set<String>,
        ): AutomationStats {
            val applied = entries.filter { it.ruleId.value == automation.id.value && it.status == RuleLogStatus.APPLIED }
            val own = runs.filter { run -> run.id !in queued }.filter { run ->
                val named = AutomationRunIds.automationOf(run.id)
                if (named != null) named == automation.id else run.recipeName == automation.name
            }
            val times = applied.map { it.at } + own.map { it.createdAt }
            return AutomationStats(runs = times.size, lastAt = times.maxOrNull())
        }
    }
}
