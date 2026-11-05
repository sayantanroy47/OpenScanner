// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.SourceMode
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.time.ZoneId

/*
 * What the automation engine reaches beyond the documents (Milestone R, R.7): the money steps, the copies a file step makes, and
 * the "another app asks" trigger, whose settings live with the automation API. Each is an interface here, so the engine is tested
 * with fakes and a feature supplies the real one (`@ContributesBinding`), as the sending feature does for [RuleSender].
 */

/** What Add to expenses did with a document. */
sealed interface ExpenseOutcome {
    /** A ledger entry [expenseId] was filed. */
    data class Added(val expenseId: String) : ExpenseOutcome

    /** The document already has an entry, so it is not filed twice. */
    data object AlreadyFiled : ExpenseOutcome

    /** No total was read from the document, and an entry without an amount is not a ledger line. */
    data object NoTotal : ExpenseOutcome

    /** The receipt shows no date. The ledger does not file it under today: the person enters the date (A12c-214). */
    data object NoDate : ExpenseOutcome
}

/** The money steps (Read totals, Add to expenses), over the receipt reader and the ledger (M2 6.2). */
interface AutomationMoney {
    /** Reads the totals of [documentId] and keeps them with it. True when a total was found. */
    suspend fun readTotals(documentId: DocumentId): Boolean

    /** Files the document's totals as a ledger entry in [category], reading them first when they have not been read. */
    suspend fun addToExpenses(documentId: DocumentId, category: ExpenseCategoryId?): ExpenseOutcome

    /** Removes entry [expenseId] again: the Undo of an Add to expenses. True when it was there. */
    suspend fun removeExpense(expenseId: String): Boolean
}

/**
 * The copies an automation with a file step makes (Make smaller, Page numbers, Watermark, Make searchable): a recipe run over one
 * document, queued to the background worker, which publishes a new PDF and leaves the original as it was.
 */
interface AutomationCopies {
    /** True when [documentId] has a PDF file a copy can be made from. A scan of pages has none. */
    suspend fun canCopy(documentId: DocumentId): Boolean

    /** Queues [automation]'s steps on a copy of [documentId]. The run's id, or null when the copy could not be queued. */
    suspend fun queueCopy(automation: Automation, documentId: DocumentId): String?
}

/**
 * The "another app asks" trigger (Tasker, MacroDroid, Automate; M7 7.5) as the Automations list shows it: one entry, on or off.
 * Its key, the apps told of events and the Advanced settings are on its own screen in the automation feature.
 */
interface OtherAppsTrigger {
    /** The Automation switch: off, every command from another app is ignored. */
    val enabled: Flow<Boolean>

    suspend fun setEnabled(on: Boolean)
}

/** When an automation's trigger fires (R.7). Pure, so the engine and its tests agree on it. */
object AutomationTriggers {
    /** True when a document from [sourceMode] that has just finished processing should be looked at by an automation with [trigger]. */
    fun fires(trigger: AutomationTrigger, sourceMode: SourceMode): Boolean = when (trigger) {
        AutomationTrigger.Finished -> true
        is AutomationTrigger.Scanned -> sourceMode != SourceMode.IMPORT && (trigger.mode == null || trigger.mode == sourceMode)
        AutomationTrigger.Imported -> sourceMode == SourceMode.IMPORT
        is AutomationTrigger.Scheduled, AutomationTrigger.Manual, AutomationTrigger.OtherApp -> false
    }

    /**
     * A scheduled automation is due when it has never run, or when its period has passed since it last ran. A clock that has
     * been set back past the last run is due too: otherwise the automation would wait out the difference, which can be a year.
     * Daily and weekly keep a fixed period with an hour of slack: the daily worker is periodic WorkManager work, which runs
     * inexactly and often a few minutes early; without the slack a run 5 minutes short of the period is skipped and the
     * automation waits a whole extra period.
     *
     * Monthly is the calendar month, not 30 days: it is due on the same date each month, in the phone's time zone [zone]. A
     * run on the 31st is due on the last day of a shorter month (java.time clamps it), so February 28 or 29 counts.
     */
    fun due(
        trigger: AutomationTrigger.Scheduled,
        lastRunAt: Long?,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (lastRunAt == null || now < lastRunAt) return true
        if (trigger.every == Cadence.MONTHLY) {
            val lastDate = Instant.ofEpochMilli(lastRunAt).atZone(zone).toLocalDate()
            val nowDate = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            return !nowDate.isBefore(lastDate.plusMonths(1))
        }
        return now - lastRunAt >= trigger.every.periodMillis - DUE_SLACK_MILLIS
    }

    private const val DUE_SLACK_MILLIS = 60 * 60 * 1000L
}
