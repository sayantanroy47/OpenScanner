// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.naming.NamingFacts
import app.openscanner.core.domain.naming.NamingTemplate
import app.openscanner.core.model.AutomationConversion
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.TagId
import java.time.LocalDate
import java.util.Locale

/** Why an action could not run. The name is what the log stores. */
enum class SkipReason {
    /** The person named the document, so a rule may not rename it. */
    TITLE_LOCKED,

    /** The template gave an empty name. */
    NAME_EMPTY,

    /** The folder the rule moves to no longer exists. */
    FOLDER_MISSING,

    /** The destination is not turned on in this build or was turned off. */
    DESTINATION_UNAVAILABLE,

    /** A file step needs a PDF, and this document is a scan of pages (R.7). */
    NOT_A_PDF,

    /** The receipt reader or the ledger is not part of this build's graph (R.7). */
    MONEY_UNAVAILABLE,

    /** Read totals found no total in the document's text (R.7). */
    NOTHING_TO_READ,

    /** Add to expenses had no total to file: an entry without an amount is not a ledger line (R.7). */
    NO_TOTAL,

    /** Add to expenses had no date to file it under: the receipt shows none, and the ledger does not guess one (A12c-214). */
    NO_DATE,
}

/** What one action would do to one document, decided from the facts without touching anything (FR-WFL-001 dry run). */
sealed interface PlannedStep {
    data class Move(val from: FolderId?, val to: FolderId?) : PlannedStep
    data class Rename(val from: String, val to: String) : PlannedStep
    data class AddTags(val tags: List<TagId>) : PlannedStep
    data class RemoveTags(val tags: List<TagId>) : PlannedStep
    data class SetColor(val from: DocumentColor?, val to: DocumentColor?) : PlannedStep
    data class SetPinned(val from: Boolean, val to: Boolean) : PlannedStep
    data class Send(val destinationId: String) : PlannedStep

    /** The document already is as the action asks: nothing to do, and nothing to log. */
    data class Unchanged(val action: RuleAction) : PlannedStep

    /** The action cannot run for this document. */
    data class Skipped(val action: RuleAction, val reason: SkipReason) : PlannedStep

    /** Reads the receipt's totals (R.7). */
    data object ReadTotals : PlannedStep

    /** Files the receipt's totals as an Expenses entry in [categoryId], or uncategorised (R.7). */
    data class AddToExpenses(val categoryId: ExpenseCategoryId?) : PlannedStep

    /** Makes a new PDF with the file steps [fileTypes] and the steps after them; the original stays as it is (R.7). */
    data class MakeCopy(val fileTypes: List<String>) : PlannedStep

    /** A step that cannot run for this document, for [reason] (R.7). */
    data class StepSkipped(val step: AutomationStep, val reason: SkipReason) : PlannedStep
}

/**
 * What the planner may check besides the document: which folders exist, which destinations are on, the titles already in use
 * and the locale names are written in. Read once by the engine, so planning stays a pure function.
 */
data class PlanContext(
    val folders: Set<FolderId> = emptySet(),
    val destinations: Set<String> = emptySet(),
    val takenTitles: List<String> = emptyList(),
    val locale: Locale = Locale.getDefault(),
    /** The tags that exist, when the engine read them; null when not read, and every tag is then planned as existing. */
    val liveTags: Set<TagId>? = null,
)

/**
 * Turns a rule's actions into the steps they would take on one document (FR-WFL-001, FR-WFL-002).
 *
 * The engine executes the steps it gets back, and the dry run shows the same steps, so what the person previews is what
 * happens. An action that would change nothing is [PlannedStep.Unchanged], so it is not logged as if it had acted.
 */
object RulePlanner {
    fun plan(actions: List<RuleAction>, facts: DocumentFacts, context: PlanContext): List<PlannedStep> =
        actions.map { plan(it, facts, context) }

    /**
     * What an automation's [steps] would do to one document in place (R.7). The shared steps plan as the rule actions they are;
     * the money steps plan as themselves, since what they find is known only when they read. An automation with a file step is
     * planned by the engine as one copy, not step by step.
     *
     * Each step is planned on the document as the steps before it leave it, as the engine runs them (it reads the document again
     * before every step). So a preview and a run agree: a tag added twice plans one change, and a second move plans from the
     * folder the first one put the document in (A11e).
     */
    fun planSteps(steps: List<AutomationStep>, facts: DocumentFacts, context: PlanContext): List<PlannedStep> {
        var current = facts
        return steps.map { step ->
            val planned = planStep(step, current, context)
            current = current.after(planned)
            planned
        }
    }

    /** The document as [step] leaves it, so the next step is planned on that. Steps that change nothing leave it as it is. */
    private fun DocumentFacts.after(step: PlannedStep): DocumentFacts = when (step) {
        is PlannedStep.Move -> copy(folder = step.to)
        is PlannedStep.Rename -> copy(title = step.to)
        is PlannedStep.AddTags -> copy(tags = tags + step.tags)
        is PlannedStep.RemoveTags -> copy(tags = tags - step.tags.toSet())
        is PlannedStep.SetColor -> copy(color = step.to)
        is PlannedStep.SetPinned -> copy(pinned = step.to)
        else -> this
    }

    fun planStep(step: AutomationStep, facts: DocumentFacts, context: PlanContext): PlannedStep {
        val action = AutomationConversion.ruleActionOf(step)
        if (action != null) return plan(action, facts, context)
        return when (step) {
            is AutomationStep.AddToExpenses -> PlannedStep.AddToExpenses(step.categoryId)
            is AutomationStep.FileStep -> PlannedStep.MakeCopy(listOf(step.type))
            else -> PlannedStep.ReadTotals
        }
    }

    fun plan(action: RuleAction, facts: DocumentFacts, context: PlanContext): PlannedStep = when (action) {
        is RuleAction.MoveToFolder -> {
            when {
                action.folder != null && action.folder !in context.folders -> PlannedStep.Skipped(action, SkipReason.FOLDER_MISSING)
                action.folder == facts.folder -> PlannedStep.Unchanged(action)
                else -> PlannedStep.Move(facts.folder, action.folder)
            }
        }

        is RuleAction.Rename -> {
            when {
                facts.titleLocked -> {
                    PlannedStep.Skipped(action, SkipReason.TITLE_LOCKED)
                }

                else -> {
                    val name = NamingTemplate.render(
                        template = action.template,
                        facts = namingFacts(facts),
                        locale = context.locale,
                        takenTitles = context.takenTitles,
                    )
                    when {
                        name == null -> PlannedStep.Skipped(action, SkipReason.NAME_EMPTY)
                        name == facts.title -> PlannedStep.Unchanged(action)
                        else -> PlannedStep.Rename(facts.title, name)
                    }
                }
            }
        }

        is RuleAction.AddTags -> {
            // A tag deleted since the rule was saved is not planned, so the dry run and the log do not say it was added (R13a-011).
            val live = context.liveTags
            val missing = action.tags.distinct().filter { it !in facts.tags && (live == null || it in live) }
            if (missing.isEmpty()) PlannedStep.Unchanged(action) else PlannedStep.AddTags(missing)
        }

        is RuleAction.RemoveTags -> {
            val present = action.tags.distinct().filter { it in facts.tags }
            if (present.isEmpty()) PlannedStep.Unchanged(action) else PlannedStep.RemoveTags(present)
        }

        is RuleAction.SetColor -> {
            when (action.color) {
                facts.color -> PlannedStep.Unchanged(action)
                else -> PlannedStep.SetColor(facts.color, action.color)
            }
        }

        is RuleAction.SetPinned -> {
            when (action.pinned) {
                facts.pinned -> PlannedStep.Unchanged(action)
                else -> PlannedStep.SetPinned(facts.pinned, action.pinned)
            }
        }

        is RuleAction.SendTo -> {
            when (action.destinationId) {
                in context.destinations -> PlannedStep.Send(action.destinationId)
                else -> PlannedStep.Skipped(action, SkipReason.DESTINATION_UNAVAILABLE)
            }
        }
    }

    /** The facts the naming template reads, from the document's extracted values (the same tokens a saved name uses). */
    fun namingFacts(facts: DocumentFacts): NamingFacts = NamingFacts(
        date = facts.fields[MetadataField.DATE.name]?.value?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
        issuer = facts.fields[MetadataField.ISSUER.name]?.value,
        title = facts.fields[MetadataField.TITLE.name]?.value,
        firstLine = facts.firstLine,
        // An unread type names nothing, so `{type}` falls through to the next part of the template, as it does when naming.
        type = facts.docType.takeIf { it != DocumentType.UNKNOWN }?.id,
    )
}
