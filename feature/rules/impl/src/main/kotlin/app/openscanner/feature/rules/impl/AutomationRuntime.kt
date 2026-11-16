// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.money.ExpenseRepository
import app.openscanner.core.domain.export.RunSourcePdfs
import app.openscanner.core.domain.money.MoneyActions
import app.openscanner.core.domain.money.ReadToLedger
import app.openscanner.core.domain.recipe.RecipeDocument
import app.openscanner.core.domain.recipe.RecipeLibrary
import app.openscanner.core.domain.recipe.RecipeRunHost
import app.openscanner.core.domain.recipe.RecipeStepExecutor
import app.openscanner.core.domain.recipe.StepContext
import app.openscanner.core.domain.recipe.StepOutcome
import app.openscanner.core.domain.rules.AutomationCopies
import app.openscanner.core.domain.rules.AutomationMoney
import app.openscanner.core.domain.rules.AutomationRunIds
import app.openscanner.core.domain.rules.ExpenseOutcome
import app.openscanner.core.domain.rules.RuleDocuments
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationConversion
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationStepTypes
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseId
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.Currency
import java.util.Locale

/*
 * What the automation engine reaches through (Milestone R, R.7): the money steps over the receipt reader and the ledger, the copies
 * a file step makes over the recipe engine, and the document steps a copy takes once it exists (file it, tag it, colour it, pin it,
 * read its totals, add it to Expenses), as recipe steps that run after the copy is published.
 */

/** The money steps over the receipt reader and the Expenses ledger (M2 6.2). */
@ContributesBinding(AppScope::class, binding = binding<AutomationMoney>())
@SingleIn(AppScope::class)
@Inject
class LedgerAutomationMoney(
    private val money: MoneyActions,
    private val expenses: ExpenseRepository,
    private val documents: DocumentRepository,
) : AutomationMoney {
    override suspend fun readTotals(documentId: DocumentId): Boolean = money.readDocument(documentId)?.total != null

    override suspend fun addToExpenses(documentId: DocumentId, category: ExpenseCategoryId?): ExpenseOutcome {
        if (expenses.entriesOfDocument(documentId).isNotEmpty()) return ExpenseOutcome.AlreadyFiled
        val read = money.readingOf(documentId)?.takeIf { it.total != null } ?: money.readDocument(documentId)
            ?: return ExpenseOutcome.NoTotal
        val title = documents.document(documentId)?.title.orEmpty()
        val draft = ReadToLedger.draft(
            read = read,
            documentId = documentId,
            defaultCurrency = runCatching { Currency.getInstance(Locale.getDefault()).currencyCode }.getOrDefault(FALLBACK_CURRENCY),
            fallbackVendor = title,
        ) ?: return ExpenseOutcome.NoTotal
        // An automation has no one to ask, so a receipt with no date is left out rather than filed under today (A12c-214).
        if (draft.occurredOn == null) return ExpenseOutcome.NoDate
        // A ledger write that fails is a failed step, not a receipt without a total: the run is left PENDING and says so (A11c-041).
        val entry = expenses.add(draft.copy(categoryId = category)).getOrThrow()
        return ExpenseOutcome.Added(entry.id.value)
    }

    override suspend fun removeExpense(expenseId: String): Boolean = expenses.delete(ExpenseId(expenseId)).isSuccess

    private companion object {
        const val FALLBACK_CURRENCY = "EUR"
    }
}

/**
 * The copies an automation with a file step makes: one recipe run per document, recorded and queued to the background worker, which
 * publishes a new PDF and leaves the original as it was. The run's id names the automation, so the log and the list can say whose it
 * is. A scan of pages has no PDF file of its own, so it is exported as a PDF for the run (X7-011), the way Share makes one; that
 * copy is the run's, and goes when the run is cleared or at the latest a week later ([RunSourcePdfs.sweep]).
 */
@ContributesBinding(AppScope::class, binding = binding<AutomationCopies>())
@SingleIn(AppScope::class)
@Inject
class RecipeAutomationCopies(
    private val documents: DocumentRepository,
    private val host: RecipeRunHost,
    private val sources: RunSourcePdfs,
) : AutomationCopies {
    override suspend fun canCopy(documentId: DocumentId): Boolean = sources.canProvide(documentId)

    override suspend fun queueCopy(automation: Automation, documentId: DocumentId): String? {
        val document = documents.document(documentId)?.takeUnless { it.isTrashed } ?: return null
        val runId = AutomationRunIds.next(automation.id)
        val file = sources.sourceFor(documentId, runId) ?: return null
        host.create(
            runId,
            RecipeLibrary.recipeOf(automation),
            listOf(RecipeDocument(documentId = documentId.value, sourcePath = file.absolutePath, title = document.title)),
        )
        host.queue(runId)
        return runId
    }
}

/**
 * A document step on a finished copy (R.7): the step is the automation's own, read back from the recipe step's settings with the
 * same conversion that wrote them, and it acts on the published copy, never on the original.
 */
abstract class CopyDocumentStep(final override val type: String) : RecipeStepExecutor {
    final override val afterPublish: Boolean = true

    override fun validate(params: JsonObject): String? = null

    override suspend fun run(context: StepContext, params: JsonObject): StepOutcome =
        act(DocumentId(context.documentId), AutomationConversion.stepOfRecipe(type, params))

    abstract suspend fun act(copy: DocumentId, step: AutomationStep): StepOutcome
}

/** Files the copy in a folder ("move": `folder`, or none for the top level). */
@ContributesIntoSet(AppScope::class, binding<RecipeStepExecutor>())
@Inject
class MoveCopyStep(private val documents: RuleDocuments) : CopyDocumentStep(AutomationStepTypes.MOVE) {
    override fun validate(params: JsonObject): String? =
        if (params["folder"] != null && (params["folder"] as? JsonPrimitive)?.isString != true) "folder must be text" else null

    override suspend fun act(copy: DocumentId, step: AutomationStep): StepOutcome {
        val folder = (step as? AutomationStep.MoveToFolder)?.folder
        if (folder != null && folder !in documents.folders()) return StepOutcome.Failed(REASON_FOLDER_MISSING)
        documents.setFolder(copy, folder)
        return StepOutcome.Succeeded()
    }
}

/** Tags the copy ("add-tags": `tags`, a list of tag ids). */
@ContributesIntoSet(AppScope::class, binding<RecipeStepExecutor>())
@Inject
class AddTagsCopyStep(private val documents: RuleDocuments) : CopyDocumentStep(AutomationStepTypes.ADD_TAGS) {
    override fun validate(params: JsonObject): String? = tagsProblem(params)

    override suspend fun act(copy: DocumentId, step: AutomationStep): StepOutcome {
        documents.addTags(copy, (step as? AutomationStep.AddTags)?.tags.orEmpty())
        return StepOutcome.Succeeded()
    }
}

/** Takes tags off the copy ("remove-tags": `tags`). */
@ContributesIntoSet(AppScope::class, binding<RecipeStepExecutor>())
@Inject
class RemoveTagsCopyStep(private val documents: RuleDocuments) : CopyDocumentStep(AutomationStepTypes.REMOVE_TAGS) {
    override fun validate(params: JsonObject): String? = tagsProblem(params)

    override suspend fun act(copy: DocumentId, step: AutomationStep): StepOutcome {
        documents.removeTags(copy, (step as? AutomationStep.RemoveTags)?.tags.orEmpty())
        return StepOutcome.Succeeded()
    }
}

/** Sets the copy's colour label ("colour": `color`, or none to clear it). */
@ContributesIntoSet(AppScope::class, binding<RecipeStepExecutor>())
@Inject
class ColourCopyStep(private val documents: RuleDocuments) : CopyDocumentStep(AutomationStepTypes.COLOUR) {
    override suspend fun act(copy: DocumentId, step: AutomationStep): StepOutcome {
        documents.setColor(copy, (step as? AutomationStep.SetColor)?.color)
        return StepOutcome.Succeeded()
    }
}

/** Pins or unpins the copy ("pin": `pinned`). */
@ContributesIntoSet(AppScope::class, binding<RecipeStepExecutor>())
@Inject
class PinCopyStep(private val documents: RuleDocuments) : CopyDocumentStep(AutomationStepTypes.PIN) {
    override fun validate(params: JsonObject): String? =
        if (params["pinned"] != null &&
            (params["pinned"] as? JsonPrimitive)?.booleanOrNull == null
        )
            "pinned must be true or false"
        else
            null

    override suspend fun act(copy: DocumentId, step: AutomationStep): StepOutcome {
        documents.setPinned(copy, (step as? AutomationStep.SetPinned)?.pinned ?: true)
        return StepOutcome.Succeeded()
    }
}

/** Reads the copy's totals ("read-totals"). Finding none is not a failure: the copy is made, and there was nothing to read. */
@ContributesIntoSet(AppScope::class, binding<RecipeStepExecutor>())
@Inject
class ReadTotalsCopyStep(private val money: AutomationMoney) : CopyDocumentStep(AutomationStepTypes.READ_TOTALS) {
    override suspend fun act(copy: DocumentId, step: AutomationStep): StepOutcome {
        money.readTotals(copy)
        return StepOutcome.Succeeded()
    }
}

/** Files the copy's totals in Expenses ("add-to-expenses": `category`, or none). With no total, the step fails with its reason. */
@ContributesIntoSet(AppScope::class, binding<RecipeStepExecutor>())
@Inject
class AddToExpensesCopyStep(private val money: AutomationMoney) : CopyDocumentStep(AutomationStepTypes.ADD_TO_EXPENSES) {
    override suspend fun act(copy: DocumentId, step: AutomationStep): StepOutcome =
        when (money.addToExpenses(copy, (step as? AutomationStep.AddToExpenses)?.categoryId)) {
            is ExpenseOutcome.Added, ExpenseOutcome.AlreadyFiled -> StepOutcome.Succeeded()
            ExpenseOutcome.NoTotal -> StepOutcome.Failed(REASON_NO_TOTAL)
            ExpenseOutcome.NoDate -> StepOutcome.Failed(REASON_NO_DATE)
        }
}

/** Why a copy's document step failed: the folder was deleted since the automation was saved. */
const val REASON_FOLDER_MISSING: String = "recipe_folder_missing"

/** Why Add to expenses failed on a copy: no total was read from it. */
const val REASON_NO_TOTAL: String = "recipe_no_total"

/** Why Add to expenses failed on a copy: the receipt shows no date, and the ledger does not file one under today. */
const val REASON_NO_DATE: String = "recipe_no_date"

private fun tagsProblem(params: JsonObject): String? {
    val tags = params["tags"] as? JsonArray ?: return "tags is required"
    if (tags.isEmpty()) return "tags is empty"
    return if (tags.all { (it as? JsonPrimitive)?.isString == true }) null else "tags must be text"
}
