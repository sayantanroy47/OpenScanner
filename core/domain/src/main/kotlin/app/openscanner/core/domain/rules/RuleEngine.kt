// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleChange
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.TagId
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/**
 * What the rules read and change about documents (FR-WFL-001). The engine depends on this interface, so its tests use fakes and
 * the app uses [RepositoryRuleDocuments].
 */
interface RuleDocuments {
    /** What a rule may look at, or null when the document is gone or in the trash. */
    suspend fun facts(id: DocumentId): DocumentFacts?

    /** Every live document, for a scheduled run. */
    suspend fun liveDocuments(): List<DocumentId>

    /** The titles of the other live documents, so a `{counter}` steps past them. */
    suspend fun titlesExcept(id: DocumentId): List<String>

    /** The ids of every folder that exists. */
    suspend fun folders(): Set<FolderId>

    suspend fun setFolder(id: DocumentId, folder: FolderId?)

    suspend fun setPinned(id: DocumentId, pinned: Boolean)

    suspend fun setColor(id: DocumentId, color: DocumentColor?)

    /** Gives the document [title] unless the person named it. False when it was refused for that reason. */
    suspend fun rename(id: DocumentId, title: String): Boolean

    suspend fun addTags(id: DocumentId, tags: List<TagId>)

    suspend fun removeTags(id: DocumentId, tags: List<TagId>)
}

/** Sends a document for a rule's `SendTo` action, through the upload queue (FR-SND-007). */
interface RuleSender {
    /** The ids of the destinations the person has turned on. */
    suspend fun offered(): Set<String>

    /** Asks for [documentId] to be sent to [destinationId]. The job's id, or null when it could not be asked for. */
    suspend fun send(documentId: DocumentId, destinationId: String): Long?
}

/**
 * Called once for each document whose processing has finished (FR-WFL-001: the pipeline's finish is the rules' trigger).
 * [DocumentPipeline] calls it after the text, the fields and the name are done.
 */
fun interface DocumentFinishedHook {
    suspend fun finished(documentId: DocumentId)
}

/** One rule's effect on one document, as the log records it. */
data class RuleRun(
    val ruleId: RuleId,
    val documentId: DocumentId,
    val status: RuleLogStatus,
    val entryId: Long,
    /** True when the rule asks that later rules not see this document. Only an applied run stops processing. */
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

/** What a rule would do to one document in a dry run. */
enum class DryRunOutcome {
    /** The rule matches and would act. */
    ACTS,

    /** The match is unsure and would wait in the log for the person. */
    HELD_FOR_REVIEW,

    /** The match is unsure and the rule does not hold unsure matches, so nothing happens. */
    UNSURE_SKIPPED,

    NO_MATCH,

    /** The document is gone or in the trash. */
    MISSING,
}

data class DryRunLine(
    val documentId: DocumentId,
    val title: String,
    val outcome: DryRunOutcome,
    /** What each action would do; empty when nothing would happen. */
    val steps: List<PlannedStep>,
)

data class DryRunReport(val lines: List<DryRunLine>) {
    val acting: Int get() = lines.count { it.outcome == DryRunOutcome.ACTS }
    val held: Int get() = lines.count { it.outcome == DryRunOutcome.HELD_FOR_REVIEW }
}

/**
 * Runs rules (FR-WFL-001, FR-WFL-002, ARD 14).
 *
 * - **Events.** [documentFinished] runs every rule whose trigger fires for a finished document, in the order the person set, and
 *   stops for a document when an applied rule says so. [runScheduled] runs the scheduled rules that are due, over every live
 *   document.
 * - **Idempotency.** Each run is one log entry per rule, document and event, and the entry is written before a second run could
 *   look for it, so an event delivered twice acts once.
 * - **Loop protection.** A rule's own actions never produce an event: renaming, moving, tagging and sending do not finish a
 *   document, so a rule cannot trigger itself. The events are serialised by a lock, so two runs never interleave.
 * - **Review.** A match the app is unsure of is logged as held, with its actions; [applyHeld] runs them later and [dismissHeld]
 *   drops them.
 * - **Undo.** Every change an applied run made can be taken back, newest first; a send cannot be taken back.
 * - **Dry run.** [dryRun] plans a rule over documents with the same code the engine runs, and writes nothing.
 */
class RuleEngine(
    private val store: RuleStore,
    private val documents: RuleDocuments,
    private val sender: RuleSender,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val locale: () -> Locale = { Locale.getDefault() },
) : DocumentFinishedHook {
    private val gate = Mutex()

    override suspend fun finished(documentId: DocumentId) {
        documentFinished(documentId)
    }

    /** Runs the rules that fire for [documentId], which has just finished processing. */
    suspend fun documentFinished(documentId: DocumentId): List<RuleRun> = gate.withLock {
        val eventKey = "finished:${clock()}"
        val runs = mutableListOf<RuleRun>()
        for (rule in store.rules()) {
            if (!rule.enabled || rule.trigger is RuleTrigger.Scheduled) continue
            val facts = documents.facts(documentId) ?: break
            if (!RuleTriggers.fires(rule.trigger, facts.sourceMode)) continue
            val run = applyOne(rule, documentId, eventKey) ?: continue
            runs += run
            if (run.status == RuleLogStatus.APPLIED && run.stopsProcessing) break
        }
        runs
    }

    /** Runs every enabled scheduled rule that is due, over every live document. Returns how many rules ran. */
    suspend fun runScheduled(): Int = gate.withLock {
        val now = clock()
        var ran = 0
        for (rule in store.rules()) {
            val trigger = rule.trigger as? RuleTrigger.Scheduled ?: continue
            if (!rule.enabled || !RuleTriggers.due(trigger, rule.lastRunAt, now)) continue
            val eventKey = "scheduled:$now"
            for (id in documents.liveDocuments()) {
                applyOne(rule, id, eventKey)
            }
            store.markRun(rule.id, now)
            ran++
        }
        ran
    }

    /** Runs the actions of a held entry on its document now, and marks the entry applied. Null when there is no such held entry. */
    suspend fun applyHeld(entryId: Long): RuleLogEntry? = gate.withLock {
        val entry = store.entry(entryId) ?: return@withLock null
        if (entry.status != RuleLogStatus.HELD) return@withLock null
        val changes = execute(entry.planned, entry.documentId)
        val title = documents.facts(entry.documentId)?.title ?: entry.documentTitle
        val applied = entry.copy(status = RuleLogStatus.APPLIED, changes = changes, documentTitle = title, at = clock())
        store.updateEntry(applied)
        applied
    }

    /** Drops a held entry without running its actions. */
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
            when (change) {
                is RuleChange.FolderSet -> {
                    documents.setFolder(id, change.before)
                    reverted++
                }

                is RuleChange.PinSet -> {
                    documents.setPinned(id, change.before)
                    reverted++
                }

                is RuleChange.ColorSet -> {
                    documents.setColor(id, change.before)
                    reverted++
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

                is RuleChange.Sent, is RuleChange.Skipped -> Unit
            }
        }
        store.updateEntry(entry.copy(status = RuleLogStatus.UNDONE, undoneAt = clock()))
        UndoResult.Undone(reverted, kept)
    }

    /** Plans [rule] over [documentIds] and reports what it would do. Writes nothing. The trigger is not checked: the preview asks "what would it do here". */
    suspend fun dryRun(rule: Rule, documentIds: List<DocumentId>): DryRunReport {
        val lines = documentIds.map { id ->
            val facts = documents.facts(id)
                ?: return@map DryRunLine(id, title = "", outcome = DryRunOutcome.MISSING, steps = emptyList())
            when (RuleEvaluator.evaluate(rule.condition, facts)) {
                Verdict.NO_MATCH -> DryRunLine(id, facts.title, DryRunOutcome.NO_MATCH, emptyList())
                Verdict.MATCH -> DryRunLine(
                    id,
                    facts.title,
                    DryRunOutcome.ACTS,
                    RulePlanner.plan(rule.actions, facts, planContext(rule.actions, id)),
                )

                Verdict.UNSURE -> if (rule.holdWhenUnsure) {
                    DryRunLine(
                        id,
                        facts.title,
                        DryRunOutcome.HELD_FOR_REVIEW,
                        RulePlanner.plan(rule.actions, facts, planContext(rule.actions, id)),
                    )
                } else {
                    DryRunLine(id, facts.title, DryRunOutcome.UNSURE_SKIPPED, emptyList())
                }
            }
        }
        return DryRunReport(lines)
    }

    /** The destinations the person has turned on, for the rule editor's pickers. */
    suspend fun offeredDestinations(): Set<String> = sender.offered()

    /** Evaluates one rule for one document and records what happened. Null when the rule does not apply to it or already ran. */
    private suspend fun applyOne(rule: Rule, documentId: DocumentId, eventKey: String): RuleRun? {
        if (store.hasEntry(rule.id, documentId, eventKey)) return null
        val facts = documents.facts(documentId) ?: return null
        return when (RuleEvaluator.evaluate(rule.condition, facts)) {
            Verdict.NO_MATCH -> null

            Verdict.UNSURE -> {
                if (!rule.holdWhenUnsure) return null
                val entry = newEntry(rule, documentId, facts.title, eventKey, RuleLogStatus.HELD, emptyList(), rule.actions)
                val id = store.append(entry)
                if (id < 0) null else RuleRun(rule.id, documentId, RuleLogStatus.HELD, id, stopsProcessing = false)
            }

            Verdict.MATCH -> {
                val changes = execute(rule.actions, documentId)
                val title = documents.facts(documentId)?.title ?: facts.title
                val entry = newEntry(rule, documentId, title, eventKey, RuleLogStatus.APPLIED, changes, emptyList())
                val id = store.append(entry)
                if (id < 0) null else RuleRun(rule.id, documentId, RuleLogStatus.APPLIED, id, stopsProcessing = rule.stopProcessing)
            }
        }
    }

    /** Runs [actions] on [documentId] in order and returns what changed. Each action is planned on the document as the earlier ones left it. */
    private suspend fun execute(actions: List<RuleAction>, documentId: DocumentId): List<RuleChange> {
        val changes = mutableListOf<RuleChange>()
        if (actions.isEmpty()) return changes
        val context = planContext(actions, documentId)
        for (action in actions) {
            val facts = documents.facts(documentId) ?: break
            when (val step = RulePlanner.plan(action, facts, context)) {
                is PlannedStep.Move -> {
                    documents.setFolder(documentId, step.to)
                    changes += RuleChange.FolderSet(step.from, step.to)
                }

                is PlannedStep.Rename -> {
                    if (documents.rename(documentId, step.to)) {
                        changes += RuleChange.TitleSet(step.from, step.to)
                    } else {
                        changes += RuleChange.Skipped(SkipReason.TITLE_LOCKED.name)
                    }
                }

                is PlannedStep.AddTags -> {
                    documents.addTags(documentId, step.tags)
                    changes += RuleChange.TagsAdded(step.tags)
                }

                is PlannedStep.RemoveTags -> {
                    documents.removeTags(documentId, step.tags)
                    changes += RuleChange.TagsRemoved(step.tags)
                }

                is PlannedStep.SetColor -> {
                    documents.setColor(documentId, step.to)
                    changes += RuleChange.ColorSet(step.from, step.to)
                }

                is PlannedStep.SetPinned -> {
                    documents.setPinned(documentId, step.to)
                    changes += RuleChange.PinSet(step.from, step.to)
                }

                is PlannedStep.Send -> {
                    val job = sender.send(documentId, step.destinationId)
                    changes += if (job != null) {
                        RuleChange.Sent(step.destinationId, job)
                    } else {
                        RuleChange.Skipped(SkipReason.DESTINATION_UNAVAILABLE.name)
                    }
                }

                is PlannedStep.Skipped -> changes += RuleChange.Skipped(step.reason.name)
                is PlannedStep.Unchanged -> Unit
            }
        }
        return changes
    }

    /** What planning needs beyond the document, read only for the kinds of action that use it. */
    private suspend fun planContext(actions: List<RuleAction>, documentId: DocumentId): PlanContext = PlanContext(
        folders = if (actions.any { it is RuleAction.MoveToFolder }) documents.folders() else emptySet(),
        destinations = if (actions.any { it is RuleAction.SendTo }) sender.offered() else emptySet(),
        takenTitles = if (actions.any { it is RuleAction.Rename }) documents.titlesExcept(documentId) else emptyList(),
        locale = locale(),
    )

    private fun newEntry(
        rule: Rule,
        documentId: DocumentId,
        title: String,
        eventKey: String,
        status: RuleLogStatus,
        changes: List<RuleChange>,
        planned: List<RuleAction>,
    ): RuleLogEntry = RuleLogEntry(
        id = 0,
        ruleId = rule.id,
        ruleName = rule.name,
        documentId = documentId,
        documentTitle = title,
        eventKey = eventKey,
        status = status,
        at = clock(),
        changes = changes,
        planned = planned,
    )
}
