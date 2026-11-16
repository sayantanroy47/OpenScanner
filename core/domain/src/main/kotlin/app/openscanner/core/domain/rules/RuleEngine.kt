// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.common.FailureNotices
import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationConversion
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.CopyQueued
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseAdded
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleChange
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TotalsRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 * What the automations read and change about documents (FR-WFL-001). The engine depends on this interface, so its tests use fakes
 * and the app uses [RepositoryRuleDocuments].
 */
interface RuleDocuments {
    /** What an automation may look at, or null when the document is gone or in the trash. */
    suspend fun facts(id: DocumentId): DocumentFacts?

    /** Every live document, for a scheduled run. */
    suspend fun liveDocuments(): List<DocumentId>

    /** The titles of the other live documents, so a `{counter}` steps past them. */
    suspend fun titlesExcept(id: DocumentId): List<String>

    /** The ids of every folder that exists. */
    suspend fun folders(): Set<FolderId>

    /**
     * The ids of the tags that exist now, so a rule does not plan a tag deleted since it was saved (R13a-011): the dry run and the run both
     * leave it out. Null when the documents cannot tell, and every tag is then taken as there.
     */
    suspend fun liveTags(): Set<TagId>? = null

    suspend fun setFolder(id: DocumentId, folder: FolderId?)

    suspend fun setPinned(id: DocumentId, pinned: Boolean)

    suspend fun setColor(id: DocumentId, color: DocumentColor?)

    /** Gives the document [title] unless the person named it. False when it was refused for that reason. */
    suspend fun rename(id: DocumentId, title: String): Boolean

    suspend fun addTags(id: DocumentId, tags: List<TagId>)

    suspend fun removeTags(id: DocumentId, tags: List<TagId>)
}

/** Shares a document for a Send step, through the Sending queue (FR-SND-007). */
interface RuleSender {
    /** The ids of the destinations the person has turned on. */
    suspend fun offered(): Set<String>

    /** Asks for [documentId] to be sent to [destinationId]. The job's id, or null when it could not be asked for. */
    suspend fun send(documentId: DocumentId, destinationId: String): Long?
}

/**
 * Called once for each document whose processing has finished (FR-WFL-001: the pipeline's finish is the automations' trigger).
 * [DocumentPipeline] calls it after the text, the fields and the name are done.
 */
fun interface DocumentFinishedHook {
    suspend fun finished(documentId: DocumentId)
}

/** One automation's effect on one document, as the log records it. [ruleId] is the automation's id. */
data class RuleRun(
    val ruleId: RuleId,
    val documentId: DocumentId,
    val status: RuleLogStatus,
    /** The log entry's id, or -1 when the run changed nothing and so was not logged. */
    val entryId: Long,
    /** True when the automation asks that later ones not see this document. Only an applied run stops processing. */
    val stopsProcessing: Boolean,
)

/** The answer to taking a log entry back. */
sealed interface UndoResult {
    /** [reverted] changes were taken back; [kept] were not, because the person has changed the name since. */
    data class Undone(val reverted: Int, val kept: Int) : UndoResult

    /** The entry is not an applied run with something to take back. */
    data object NotUndoable : UndoResult

    data object NotFound : UndoResult
}

/** What an automation would do to one document in a dry run. */
enum class DryRunOutcome {
    /** The automation matches and would act. */
    ACTS,

    /** The match is unsure and would wait in the log for the person. */
    HELD_FOR_REVIEW,

    /** The match is unsure and the automation does not hold unsure matches, so nothing happens. */
    UNSURE_SKIPPED,

    NO_MATCH,

    /** The document is gone or in the trash. */
    MISSING,

    /** The automation makes a copy from a PDF, and this document is a scan of pages, so it is left alone (R.7). */
    NOT_A_PDF,
}

data class DryRunLine(
    val documentId: DocumentId,
    val title: String,
    val outcome: DryRunOutcome,
    /** What each step would do; empty when nothing would happen. */
    val steps: List<PlannedStep>,
)

data class DryRunReport(val lines: List<DryRunLine>) {
    val acting: Int get() = lines.count { it.outcome == DryRunOutcome.ACTS }
    val held: Int get() = lines.count { it.outcome == DryRunOutcome.HELD_FOR_REVIEW }
}

/**
 * Runs automations (FR-WFL-001, FR-WFL-002, ARD 14; Milestone R, R.7: one engine for rules and recipes).
 *
 * - **Events.** [documentFinished] runs every automation whose trigger fires for a finished document, in the order the person set,
 *   and stops for a document when an applied one says so. [runScheduled] runs the scheduled automations that are due, over every
 *   live document. [runNow] is "I tap Run" for an automation that changes documents in place.
 * - **Two ways of acting.** An automation without a file step changes the document itself, step by step, and every change it makes
 *   is logged so it can be undone. One with a file step ([Automation.makesCopies]) hands the document to [copies]: a recipe run that
 *   publishes a new PDF with all its steps and leaves the original as it was; the log records the copy it queued.
 * - **Idempotency.** Each run is one log entry per automation, document and event, and the entry is written before a second run
 *   could look for it, so an event delivered twice acts once.
 * - **Loop protection.** An automation's own steps never produce an event: renaming, moving, tagging, sending and making a copy do
 *   not finish a document, so an automation cannot trigger itself. The events are serialised by a lock, so two runs never interleave.
 * - **Review.** A match the app is unsure of is logged as held; [applyHeld] runs the automation's steps later and [dismissHeld] drops
 *   them.
 * - **Undo.** Every change an applied run made can be taken back, newest first; a send and a copy cannot be taken back.
 * - **Dry run.** [dryRun] plans an automation over documents with the same code the engine runs, and writes nothing.
 *
 * [money] and [copies] are null in a build (or a test) without them; their steps are then logged as skipped, never dropped silently.
 */
class RuleEngine(
    private val store: RuleStore,
    private val documents: RuleDocuments,
    private val sender: RuleSender,
    private val money: AutomationMoney? = null,
    private val copies: AutomationCopies? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val locale: () -> Locale = { Locale.getDefault() },
) : DocumentFinishedHook {
    private val gate = Mutex()

    override suspend fun finished(documentId: DocumentId) {
        documentFinished(documentId)
    }

    /**
     * Runs the automations that fire for [documentId], which has just finished processing. A "when finished" automation fires once
     * per document: the event key is the same for every finish, so a page move, a duplicate or a re-processing that finishes the
     * document again does not send, copy or file it a second time.
     */
    suspend fun documentFinished(documentId: DocumentId): List<RuleRun> = gate.withLock {
        val runs = mutableListOf<RuleRun>()
        for (automation in store.automations()) {
            if (!automation.enabled || !automation.trigger.isEvent) continue
            val facts = documents.facts(documentId) ?: break
            if (!AutomationTriggers.fires(automation.trigger, facts.sourceMode)) continue
            val run = applyIsolated(automation, documentId) ?: continue
            runs += run
            if (run.status == RuleLogStatus.APPLIED && run.stopsProcessing) break
        }
        runs
    }

    /**
     * One automation's run on a finished document, with its failure reported rather than thrown: the pipeline's finish is not
     * the place to lose the other automations for the document. A cancellation still stops everything.
     */
    private suspend fun applyIsolated(automation: Automation, documentId: DocumentId): RuleRun? = try {
        applyOne(automation, documentId, FINISHED_EVENT)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        FailureNotices.report("automation.run", failure)
        null
    }

    /** Runs every enabled scheduled automation that is due, over every live document. Returns how many ran. */
    suspend fun runScheduled(): Int = gate.withLock {
        val now = clock()
        var ran = 0
        for (automation in store.automations()) {
            val trigger = automation.trigger as? AutomationTrigger.Scheduled ?: continue
            if (!automation.enabled || !AutomationTriggers.due(trigger, automation.lastRunAt, now)) continue
            // The key names the due slot (the last run, or none yet), not this attempt's clock: a run that died part way is run
            // again from the same slot. The documents it finished are recognised and left alone, and the one it died on is logged
            // as PENDING, so it is left alone too: a send that may already have gone is never repeated.
            val eventKey = "scheduled:${automation.id.value}:${automation.lastRunAt ?: 0L}"
            for (id in documents.liveDocuments()) {
                // One document's failure (a read, a write) is reported and the rest of the run goes on; a cancellation still stops it.
                try {
                    applyOne(automation, id, eventKey)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    FailureNotices.report("automation.run", failure)
                }
            }
            store.markRun(automation.id, now)
            ran++
        }
        ran
    }

    /**
     * "I tap Run" for an automation that changes documents in place (R.7): its conditions and steps over [documentIds], each logged
     * as one entry the log can undo. An automation that makes copies runs through the recipe engine instead, from the run screen.
     */
    suspend fun runNow(automation: Automation, documentIds: List<DocumentId>): List<RuleRun> = gate.withLock {
        val eventKey = "manual:${clock()}"
        documentIds.distinct().mapNotNull { applyOne(automation, it, eventKey) }
    }

    /** Runs the steps of a held entry on its document now, and marks the entry applied. Null when there is no such held entry. */
    suspend fun applyHeld(entryId: Long): RuleLogEntry? = gate.withLock {
        val entry = store.entry(entryId) ?: return@withLock null
        if (entry.status != RuleLogStatus.HELD) return@withLock null
        // Marked PENDING before any step runs, as an automatic run is: a run that dies part way (a send, in particular) is then
        // seen as done, and a second tap on Apply does not send it again.
        val pending = entry.copy(status = RuleLogStatus.PENDING)
        store.updateEntry(pending)
        // The automation as it is now; when it has been deleted since, the actions the entry planned.
        val automation = store.automation(AutomationId(entry.ruleId.value))
        val changes = mutableListOf<RuleChange>()
        try {
            if (automation != null && automation.makesCopies) {
                changes += copyOf(automation, entry.documentId)
            } else {
                // In run order, as the automatic run does: an automation edited so that a rename comes before a read of the totals
                // must give the same result either way.
                execute(
                    AutomationConversion.inRunOrder(automation?.steps ?: entry.planned.map(AutomationConversion::stepOf)),
                    entry.documentId,
                    changes,
                )
            }
        } catch (failure: Exception) {
            // The changes made before the failure are kept on the entry, which stays PENDING, so a second tap does not run them again.
            store.updateEntry(pending.copy(changes = changes.toList()))
            throw failure
        }
        val title = documents.facts(entry.documentId)?.title ?: entry.documentTitle
        val applied = entry.copy(status = RuleLogStatus.APPLIED, changes = changes.toList(), documentTitle = title, at = clock())
        store.updateEntry(applied)
        applied
    }

    /** Drops a held entry without running its steps. */
    suspend fun dismissHeld(entryId: Long): Boolean = gate.withLock {
        val entry = store.entry(entryId) ?: return@withLock false
        if (entry.status != RuleLogStatus.HELD) return@withLock false
        store.updateEntry(entry.copy(status = RuleLogStatus.DISMISSED))
        true
    }

    /** Takes back every reversible change of an applied entry, newest first. */
    suspend fun undo(entryId: Long): UndoResult = gate.withLock {
        val entry = store.entry(entryId) ?: return@withLock UndoResult.NotFound
        if (!entry.undoable) return@withLock UndoResult.NotUndoable
        var reverted = 0
        var kept = 0
        for (change in entry.changes.asReversed()) {
            val id = entry.documentId
            // A folder, pin or colour the person has set since the rule set it is kept, as a changed name is: Undo takes back only what
            // the rule did and still stands. A document that is gone has nothing to take back, so it is kept too.
            when (change) {
                is RuleChange.FolderSet -> {
                    if (documents.facts(id)?.folder == change.after) {
                        documents.setFolder(id, change.before)
                        reverted++
                    } else {
                        kept++
                    }
                }

                is RuleChange.PinSet -> {
                    if (documents.facts(id)?.pinned == change.after) {
                        documents.setPinned(id, change.before)
                        reverted++
                    } else {
                        kept++
                    }
                }

                is RuleChange.ColorSet -> {
                    if (documents.facts(id)?.color == change.after) {
                        documents.setColor(id, change.before)
                        reverted++
                    } else {
                        kept++
                    }
                }

                is RuleChange.TitleSet -> {
                    if (documents.rename(id, change.before)) reverted++ else kept++
                }

                is RuleChange.TagsAdded -> {
                    documents.removeTags(id, change.tags)
                    reverted++
                }

                is RuleChange.TagsRemoved -> {
                    documents.addTags(id, change.tags)
                    reverted++
                }

                is ExpenseAdded -> {
                    if (money?.removeExpense(change.expenseId) == true) reverted++ else kept++
                }

                is RuleChange.Sent, is RuleChange.Skipped, TotalsRead, is CopyQueued -> {
                    Unit
                }
            }
        }
        store.updateEntry(entry.copy(status = RuleLogStatus.UNDONE, undoneAt = clock()))
        UndoResult.Undone(reverted, kept)
    }

    /**
     * Plans [automation] over [documentIds] and reports what it would do. Writes nothing. The trigger is not checked: the preview
     * asks "what would it do here".
     */
    suspend fun dryRun(automation: Automation, documentIds: List<DocumentId>): DryRunReport {
        val steps = AutomationConversion.inRunOrder(automation.steps)
        val lines = documentIds.map { id ->
            val facts = documents.facts(id)
                ?: return@map DryRunLine(id, title = "", outcome = DryRunOutcome.MISSING, steps = emptyList())
            if (automation.makesCopies && copies?.canCopy(id) != true) {
                return@map DryRunLine(id, facts.title, DryRunOutcome.NOT_A_PDF, emptyList())
            }
            val verdict = RuleEvaluator.evaluate(automation.conditions, facts)
            val planned: List<PlannedStep> = when {
                verdict == Verdict.NO_MATCH -> {
                    emptyList()
                }

                automation.makesCopies -> {
                    listOf<PlannedStep>(PlannedStep.MakeCopy(steps.filterIsInstance<AutomationStep.FileStep>().map { it.type }))
                }

                else -> {
                    RulePlanner.planSteps(steps, facts, planContext(steps, id))
                }
            }
            when (verdict) {
                Verdict.NO_MATCH -> DryRunLine(id, facts.title, DryRunOutcome.NO_MATCH, emptyList())

                Verdict.MATCH -> DryRunLine(id, facts.title, DryRunOutcome.ACTS, planned)

                Verdict.UNSURE -> if (automation.options.holdWhenUnsure) {
                    DryRunLine(id, facts.title, DryRunOutcome.HELD_FOR_REVIEW, planned)
                } else {
                    DryRunLine(id, facts.title, DryRunOutcome.UNSURE_SKIPPED, emptyList())
                }
            }
        }
        return DryRunReport(lines)
    }

    /** The destinations the person has turned on, for the editor's pickers. */
    suspend fun offeredDestinations(): Set<String> = sender.offered()

    /**
     * Evaluates one automation for one document and records what happened. Null when it does not apply to it or already ran.
     *
     * A copy is keyed to the document alone, whatever event asked for it: a scheduled automation that copied on every period would
     * publish the same PDF again and again. A run that changed nothing is not logged, so the log and "Ran N times" count the runs
     * that did something; it still counts as a match, so a stop-processing automation still ends the run for the document.
     */
    private suspend fun applyOne(automation: Automation, documentId: DocumentId, eventKey: String): RuleRun? {
        val ruleId = RuleId(automation.id.value)
        val key = if (automation.makesCopies) COPY_EVENT else eventKey
        if (store.hasEntry(ruleId, documentId, key)) return null
        val facts = documents.facts(documentId) ?: return null
        // A copy is made from a PDF; a scan of pages is not one this automation looks at, so it is not logged as a failure.
        if (automation.makesCopies && copies?.canCopy(documentId) != true) return null
        val steps = AutomationConversion.inRunOrder(automation.steps)
        return when (RuleEvaluator.evaluate(automation.conditions, facts)) {
            Verdict.NO_MATCH -> {
                null
            }

            Verdict.UNSURE -> {
                if (!automation.options.holdWhenUnsure) return null
                val planned = steps.mapNotNull(AutomationConversion::ruleActionOf)
                val entry = newEntry(automation, documentId, facts.title, key, RuleLogStatus.HELD, emptyList(), planned)
                val id = store.append(entry)
                if (id < 0) null else RuleRun(ruleId, documentId, RuleLogStatus.HELD, id, stopsProcessing = false)
            }

            Verdict.MATCH -> {
                // The entry is written first, as PENDING, so a run that dies part way (the app stops, a step throws) is seen as done
                // on the next event: its steps, a send in particular, are not repeated. A run that changes nothing drops its entry;
                // one that changes something becomes APPLIED.
                val pending = newEntry(automation, documentId, facts.title, key, RuleLogStatus.PENDING, emptyList(), emptyList())
                val id = store.append(pending)
                if (id < 0) return null
                val changes = mutableListOf<RuleChange>()
                try {
                    if (automation.makesCopies) changes += copyOf(automation, documentId) else execute(steps, documentId, changes)
                } catch (failure: Exception) {
                    recordStopped(
                        pending.copy(id = id),
                        changes.toList(),
                        mayHaveActed = automation.makesCopies || steps.any { it is AutomationStep.SendTo },
                    )
                    throw failure
                }
                val stops = automation.options.stopProcessing
                if (changes.isEmpty()) {
                    store.removeEntry(id)
                    return RuleRun(ruleId, documentId, RuleLogStatus.APPLIED, NOT_LOGGED, stops)
                }
                val title = documents.facts(documentId)?.title ?: facts.title
                val applied = pending.copy(
                    id = id,
                    status = RuleLogStatus.APPLIED,
                    changes = changes.toList(),
                    documentTitle = title,
                    at = clock(),
                )
                store.updateEntry(applied)
                RuleRun(ruleId, documentId, RuleLogStatus.APPLIED, id, stopsProcessing = stops)
            }
        }
    }

    /** Queues [automation]'s copy of [documentId] and says so, or why it could not be queued. */
    private suspend fun copyOf(automation: Automation, documentId: DocumentId): RuleChange {
        val queued = copies ?: return RuleChange.Skipped(SkipReason.NOT_A_PDF.name)
        if (!queued.canCopy(documentId)) return RuleChange.Skipped(SkipReason.NOT_A_PDF.name)
        val runId = queued.queueCopy(automation, documentId) ?: return RuleChange.Skipped(SkipReason.NOT_A_PDF.name)
        return CopyQueued(runId)
    }

    /**
     * A run whose step threw part way: the changes made before the throw are written to the entry, so the log says what happened and
     * Undo lists it, and the entry stays PENDING, so the steps are not run again. An entry that changed nothing and could not have
     * sent or copied anything is removed, so a later event may try the run again.
     */
    private suspend fun recordStopped(entry: RuleLogEntry, changes: List<RuleChange>, mayHaveActed: Boolean) {
        if (changes.isEmpty() && !mayHaveActed) store.removeEntry(entry.id) else store.updateEntry(entry.copy(changes = changes))
    }

    /**
     * Runs [steps] on [documentId] in order, adding what changed to [changes] as each step is done, so a step that throws leaves the
     * earlier changes in the list for the caller to record. Each step is planned on the document as the earlier ones left it.
     */
    private suspend fun execute(steps: List<AutomationStep>, documentId: DocumentId, changes: MutableList<RuleChange>) {
        if (steps.isEmpty()) return
        val context = planContext(steps, documentId)
        for (step in steps) {
            val facts = documents.facts(documentId) ?: break
            when (step) {
                AutomationStep.ReadTotals -> {
                    changes += readTotals(documentId)
                }

                is AutomationStep.AddToExpenses -> {
                    addToExpenses(documentId, step)?.let { changes += it }
                }

                // A file step is never run in place: an automation with one makes a copy (see applyOne). Kept for exhaustiveness.
                is AutomationStep.FileStep -> {
                    changes += RuleChange.Skipped(SkipReason.NOT_A_PDF.name)
                }

                is AutomationStep.Rename, is AutomationStep.MoveToFolder, is AutomationStep.AddTags,
                is AutomationStep.RemoveTags, is AutomationStep.SetColor, is AutomationStep.SetPinned,
                is AutomationStep.SendTo,
                -> {
                    val action = AutomationConversion.ruleActionOf(step) ?: continue
                    applyAction(action, facts, context, documentId)?.let { changes += it }
                }
            }
        }
    }

    /** One shared step, planned and done. Null when the document already is as the step asks. */
    private suspend fun applyAction(action: RuleAction, facts: DocumentFacts, context: PlanContext, documentId: DocumentId): RuleChange? =
        when (val step = RulePlanner.plan(action, facts, context)) {
            is PlannedStep.Move -> {
                documents.setFolder(documentId, step.to)
                RuleChange.FolderSet(step.from, step.to)
            }

            is PlannedStep.Rename -> {
                if (documents.rename(documentId, step.to)) {
                    RuleChange.TitleSet(step.from, step.to)
                } else {
                    RuleChange.Skipped(SkipReason.TITLE_LOCKED.name)
                }
            }

            is PlannedStep.AddTags -> {
                documents.addTags(documentId, step.tags)
                RuleChange.TagsAdded(step.tags)
            }

            is PlannedStep.RemoveTags -> {
                documents.removeTags(documentId, step.tags)
                RuleChange.TagsRemoved(step.tags)
            }

            is PlannedStep.SetColor -> {
                documents.setColor(documentId, step.to)
                RuleChange.ColorSet(step.from, step.to)
            }

            is PlannedStep.SetPinned -> {
                documents.setPinned(documentId, step.to)
                RuleChange.PinSet(step.from, step.to)
            }

            is PlannedStep.Send -> {
                val job = sender.send(documentId, step.destinationId)
                if (job != null) {
                    RuleChange.Sent(step.destinationId, job)
                } else {
                    RuleChange.Skipped(SkipReason.DESTINATION_UNAVAILABLE.name)
                }
            }

            is PlannedStep.Skipped -> {
                RuleChange.Skipped(step.reason.name)
            }

            is PlannedStep.StepSkipped -> {
                RuleChange.Skipped(step.reason.name)
            }

            is PlannedStep.Unchanged, PlannedStep.ReadTotals, is PlannedStep.AddToExpenses, is PlannedStep.MakeCopy -> {
                null
            }
        }

    private suspend fun readTotals(documentId: DocumentId): RuleChange {
        val reader = money ?: return RuleChange.Skipped(SkipReason.MONEY_UNAVAILABLE.name)
        return if (reader.readTotals(documentId)) TotalsRead else RuleChange.Skipped(SkipReason.NOTHING_TO_READ.name)
    }

    /** Null when the receipt is filed already: nothing changed, and nothing is logged. */
    private suspend fun addToExpenses(documentId: DocumentId, step: AutomationStep.AddToExpenses): RuleChange? {
        val ledger = money ?: return RuleChange.Skipped(SkipReason.MONEY_UNAVAILABLE.name)
        return when (val outcome = ledger.addToExpenses(documentId, step.categoryId)) {
            is ExpenseOutcome.Added -> ExpenseAdded(outcome.expenseId)
            ExpenseOutcome.AlreadyFiled -> null
            ExpenseOutcome.NoTotal -> RuleChange.Skipped(SkipReason.NO_TOTAL.name)
            ExpenseOutcome.NoDate -> RuleChange.Skipped(SkipReason.NO_DATE.name)
        }
    }

    /** What planning needs beyond the document, read only for the kinds of step that use it. */
    private suspend fun planContext(steps: List<AutomationStep>, documentId: DocumentId): PlanContext = PlanContext(
        folders = if (steps.any { it is AutomationStep.MoveToFolder }) documents.folders() else emptySet(),
        destinations = if (steps.any { it is AutomationStep.SendTo }) sender.offered() else emptySet(),
        takenTitles = if (steps.any { it is AutomationStep.Rename }) documents.titlesExcept(documentId) else emptyList(),
        locale = locale(),
        liveTags = if (steps.any { it is AutomationStep.AddTags }) documents.liveTags() else null,
    )

    private fun newEntry(
        automation: Automation,
        documentId: DocumentId,
        title: String,
        eventKey: String,
        status: RuleLogStatus,
        changes: List<RuleChange>,
        planned: List<RuleAction>,
    ): RuleLogEntry = RuleLogEntry(
        id = 0,
        ruleId = RuleId(automation.id.value),
        ruleName = automation.name,
        documentId = documentId,
        documentTitle = title,
        eventKey = eventKey,
        status = status,
        at = clock(),
        changes = changes,
        planned = planned,
    )

    private companion object {
        /** The event key of a finished document: the same for every finish, so a "when finished" automation runs once per document. */
        const val FINISHED_EVENT = "finished"

        /** The event key of a copy: a document is copied once per automation, whichever event or period asked for it. */
        const val COPY_EVENT = "copy"

        /** The [RuleRun.entryId] of a run that changed nothing and was not logged. */
        const val NOT_LOGGED = -1L
    }
}
