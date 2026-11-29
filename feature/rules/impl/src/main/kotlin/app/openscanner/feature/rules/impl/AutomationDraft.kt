// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.domain.naming.NamingTemplate
import app.openscanner.core.domain.recipe.PdfRecipeCodec
import app.openscanner.core.domain.rules.Compare
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationConversion
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationOptions
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.StepKind
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TextSubject
import app.openscanner.core.model.findAllIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The automation being edited, as the sentence builder holds it while the person works (Milestone R, R.7, pick A2).
 *
 * The conditions are one flat group, all-of or any-of; a nested group an earlier build saved is kept as it is. A draft is not an
 * automation until [toAutomation]; [problems] says what stops it from being saved. Pure, so the rules are tested as functions.
 */
data class AutomationDraft(
    val id: AutomationId? = null,
    val name: String = "",
    val enabled: Boolean = true,
    val trigger: AutomationTrigger = AutomationTrigger.Finished,
    val anyOf: Boolean = false,
    val conditions: List<RuleCondition> = emptyList(),
    val steps: List<AutomationStep> = emptyList(),
    val stopProcessing: Boolean = false,
    val holdWhenUnsure: Boolean = true,
    val lastRunAt: Long? = null,
    val createdAt: Long = 0,
) {
    /**
     * The automation this draft saves as, stamped with [now]. A new one gets a new id. With no name typed, [fallbackName] (the
     * sentence's plain text, cut short) names it in the log and in Trash. The steps are saved in the order they run.
     */
    fun toAutomation(now: Long, fallbackName: String): Automation = Automation(
        id = id ?: AutomationId.next(),
        name = name.trim().ifEmpty { fallbackName.trim().take(PdfRecipeCodec.MAX_NAME_LENGTH) },
        enabled = enabled,
        trigger = trigger,
        conditions = RuleCondition.Group(all = !anyOf, items = conditions),
        steps = AutomationConversion.inRunOrder(steps),
        options = AutomationOptions(stopProcessing = stopProcessing, holdWhenUnsure = holdWhenUnsure),
        // A new scheduled automation counts its first period from when it is made, so it does not fire the day it is saved.
        lastRunAt = lastRunAt ?: if (id == null && trigger is AutomationTrigger.Scheduled) now else null,
        createdAt = if (id == null) now else createdAt,
        updatedAt = now,
    )

    /** Every reason this draft cannot be saved yet. Empty means it can. */
    fun problems(): List<DraftProblem> {
        val found = mutableListOf<DraftProblem>()
        if (steps.isEmpty()) found += DraftProblem.NO_STEPS
        if (steps.size > PdfRecipeCodec.MAX_STEPS) found += DraftProblem.TOO_MANY_STEPS
        if (steps.any { step -> StepKind.of(step)?.offeredFor(trigger) == false }) found += DraftProblem.STEP_NOT_FOR_TRIGGER
        conditions.forEach { found += conditionProblems(it) }
        steps.forEach { found += stepProblems(it) }
        return found.distinct()
    }

    val canSave: Boolean get() = problems().isEmpty()

    /** True when a step makes a new copy, so the editor says the original stays as it is. */
    val makesCopies: Boolean get() = steps.any { it is AutomationStep.FileStep }

    fun withCondition(kind: ConditionKind): AutomationDraft = copy(conditions = conditions + kind.starter())

    fun replacingCondition(index: Int, condition: RuleCondition): AutomationDraft =
        copy(conditions = conditions.mapIndexed { i, old -> if (i == index) condition else old })

    fun removingCondition(index: Int): AutomationDraft = copy(conditions = conditions.filterIndexed { i, _ -> i != index })

    /** The step added at the end of the list, which the run order then keeps in its place (copy steps first). */
    fun withStep(step: AutomationStep): AutomationDraft = copy(steps = AutomationConversion.inRunOrder(steps + step))

    /**
     * Where a new step of [kind] lands in the list once the run order is kept. The list and the saved automation must show the same
     * numbers, so the step sheet opens on this place.
     */
    fun indexOfNewStep(kind: StepKind): Int {
        val probe = starter(kind)
        return withStep(probe).steps.indexOfLast { it === probe }
    }

    fun replacingStep(index: Int, step: AutomationStep): AutomationDraft =
        copy(steps = steps.mapIndexed { i, old -> if (i == index) step else old })

    fun removingStep(index: Int): AutomationDraft = copy(steps = steps.filterIndexed { i, _ -> i != index })

    /**
     * The step at [index] moved one place earlier ([up]) or later; a move past either end changes nothing. A copy step cannot move
     * behind a step that changes the original, or the run order would put it back: such a move is the same draft, so the editor
     * shows it as not possible.
     */
    fun movingStep(index: Int, up: Boolean): AutomationDraft {
        val target = if (up) index - 1 else index + 1
        if (index !in steps.indices || target !in steps.indices) return this
        val moved = steps.toMutableList().apply { add(target, removeAt(index)) }
        return copy(steps = AutomationConversion.inRunOrder(moved))
    }

    companion object {
        /** The draft a saved automation opens as. */
        fun of(automation: Automation): AutomationDraft {
            val group = automation.conditions as? RuleCondition.Group
            return AutomationDraft(
                id = automation.id,
                name = automation.name,
                enabled = automation.enabled,
                trigger = automation.trigger,
                anyOf = group?.all == false,
                conditions = group?.items ?: listOf(automation.conditions),
                steps = automation.steps,
                stopProcessing = automation.options.stopProcessing,
                holdWhenUnsure = automation.options.holdWhenUnsure,
                lastRunAt = automation.lastRunAt,
                createdAt = automation.createdAt,
            )
        }

        /** A new automation: [trigger] ("I tap Run" when it was started from documents), and nothing else yet. */
        fun blank(trigger: AutomationTrigger = AutomationTrigger.Finished): AutomationDraft = AutomationDraft(trigger = trigger)

        /** A new step of [kind] with the values a new one starts with. [fileDefaults] are a file step's default settings. */
        fun starter(kind: StepKind, fileDefaults: JsonObject = JsonObject(emptyMap())): AutomationStep = when (kind) {
            StepKind.READ_TOTALS -> {
                AutomationStep.ReadTotals
            }

            StepKind.ADD_TO_EXPENSES -> {
                AutomationStep.AddToExpenses(null)
            }

            StepKind.RENAME -> {
                AutomationStep.Rename(DEFAULT_TEMPLATE)
            }

            StepKind.MOVE -> {
                AutomationStep.MoveToFolder(null)
            }

            StepKind.ADD_TAG -> {
                AutomationStep.AddTags(emptyList())
            }

            StepKind.REMOVE_TAG -> {
                AutomationStep.RemoveTags(emptyList())
            }

            StepKind.COLOUR -> {
                AutomationStep.SetColor(DocumentColor.SAFFRON)
            }

            StepKind.PIN -> {
                AutomationStep.SetPinned(true)
            }

            StepKind.SEND -> {
                AutomationStep.SendTo("")
            }

            StepKind.MAKE_SMALLER, StepKind.MAKE_SEARCHABLE, StepKind.PAGE_NUMBERS, StepKind.WATERMARK, StepKind.PROTECT -> {
                AutomationStep.FileStep(kind.fileType.orEmpty(), fileDefaults)
            }
        }

        /** The name a new Rename step starts with: the date, then the issuer (or the title, or the first line). */
        const val DEFAULT_TEMPLATE: String = "{date:yyyy-MM-dd} {issuer|title|firstline}"

        private fun conditionProblems(condition: RuleCondition): List<DraftProblem> = when (condition) {
            is RuleCondition.TextContains -> buildList {
                if (condition.terms.isBlank()) add(DraftProblem.TERMS_MISSING)
                if (condition.matcher == TextMatcher.REGEX && condition.terms.isNotBlank() &&
                    runCatching { Regex(condition.terms.trim()) }.isFailure
                ) {
                    add(DraftProblem.REGEX_INVALID)
                }
            }

            is RuleCondition.FieldIs -> buildList {
                val operand = condition.operand.trim()
                // A date field compares its ordering with dates, as Compare.holds does; before and after only ever compare dates,
                // so on any other field they would hold for nothing and the rule would never run (A11e).
                val dated = condition.field == DATE_FIELD
                when {
                    operand.isEmpty() -> add(DraftProblem.OPERAND_MISSING)

                    condition.op == CompareOp.BEFORE || condition.op == CompareOp.AFTER -> when {
                        !dated -> add(DraftProblem.BEFORE_AFTER_NEEDS_DATE)
                        Compare.date(operand) == null -> add(DraftProblem.OPERAND_NOT_DATE)
                    }

                    dated && condition.op in ORDERING -> if (Compare.date(operand) == null) add(DraftProblem.OPERAND_NOT_DATE)

                    condition.op in ORDERING && Compare.amount(operand) == null -> add(DraftProblem.OPERAND_NOT_NUMBER)
                }
            }

            is RuleCondition.HasTag -> if (condition.tag.value.isBlank()) listOf(DraftProblem.NO_TAG_CHOSEN) else emptyList()

            is RuleCondition.InFolder -> if (condition.folder.value.isBlank()) listOf(DraftProblem.NO_FOLDER_CHOSEN) else emptyList()

            is RuleCondition.DocumentTypeIs,
            is RuleCondition.PageCount,
            is RuleCondition.SourceModeIs,
            is RuleCondition.Group,
            -> emptyList()
        }

        private fun stepProblems(step: AutomationStep): List<DraftProblem> = when (step) {
            is AutomationStep.Rename -> when {
                step.template.isBlank() -> listOf(DraftProblem.TEMPLATE_PROBLEM)
                NamingTemplate.problems(step.template).isNotEmpty() -> listOf(DraftProblem.TEMPLATE_PROBLEM)
                else -> emptyList()
            }

            is AutomationStep.AddTags -> if (step.tags.isEmpty()) listOf(DraftProblem.NO_TAGS) else emptyList()

            is AutomationStep.RemoveTags -> if (step.tags.isEmpty()) listOf(DraftProblem.NO_TAGS) else emptyList()

            is AutomationStep.SendTo -> if (step.destinationId.isBlank()) listOf(DraftProblem.NO_DESTINATION) else emptyList()

            is AutomationStep.MoveToFolder, is AutomationStep.SetColor, is AutomationStep.SetPinned,
            is AutomationStep.FileStep, AutomationStep.ReadTotals, is AutomationStep.AddToExpenses,
            -> emptyList()
        }

        /** The comparisons that need a number (or, on the date field, a date). */
        private val ORDERING = setOf(CompareOp.LESS_THAN, CompareOp.AT_MOST, CompareOp.GREATER_THAN, CompareOp.AT_LEAST)

        /** The field a document's date is read into (see [OfferedFields]). */
        private const val DATE_FIELD = "DATE"
    }
}

private val keptJson = Json { ignoreUnknownKeys = true }

private const val KEPT_NEW = "new"
private const val KEPT_AUTOMATION = "automation"

/**
 * The draft as text, for the editor to keep in its saved state (R13b): a process death must not lose what the person typed. It is kept
 * as the automation it would save as, and whether it is new, since a new one has no id until it is saved.
 */
internal fun keptDraftJson(draft: AutomationDraft): String = buildJsonObject {
    put(KEPT_NEW, draft.id == null)
    put(KEPT_AUTOMATION, keptJson.encodeToJsonElement(Automation.serializer(), draft.toAutomation(now = 0L, fallbackName = "")))
}.toString()

/**
 * The draft [kept] holds, when it is for the automation [id] (null for a new one). Null when it cannot be read, or is for another
 * automation, so the editor then opens the stored one as it would have.
 */
internal fun draftFromKept(kept: String, id: String?): AutomationDraft? = runCatching {
    val root = keptJson.parseToJsonElement(kept).jsonObject
    val isNew = root.getValue(KEPT_NEW).jsonPrimitive.boolean
    val draft = AutomationDraft.of(keptJson.decodeFromJsonElement(Automation.serializer(), root.getValue(KEPT_AUTOMATION)))
    when {
        // A new draft's run stamp is set when it is saved, not when it was kept, so it is cleared as a new draft's is.
        isNew && id == null -> draft.copy(id = null, lastRunAt = null, createdAt = 0L)

        !isNew && id != null && draft.id?.value == id -> draft

        else -> null
    }
}.getOrNull()

/**
 * The automation to write for an edited automation, given the copy stored now ([stored]; null for a new one). The run stamp is the
 * stored one: the editor opened with an older copy, and a scheduled run may have stamped the stored copy since, so writing the
 * editor's copy back would make the run due again (A11c-038). An automation switched to Scheduled now counts its first period from
 * [now], so it does not fire at the next check (A11c-039).
 */
internal fun keepingRunStamps(automation: Automation, stored: Automation?, now: Long): Automation {
    if (stored == null) return automation
    val becameScheduled = automation.trigger is AutomationTrigger.Scheduled && stored.trigger !is AutomationTrigger.Scheduled
    return automation.copy(lastRunAt = if (becameScheduled) now else stored.lastRunAt)
}

/** Why a draft cannot be saved. The screen words each one. */
enum class DraftProblem {
    NO_STEPS,
    TOO_MANY_STEPS,
    STEP_NOT_FOR_TRIGGER,
    TERMS_MISSING,
    REGEX_INVALID,
    OPERAND_MISSING,
    OPERAND_NOT_DATE,
    OPERAND_NOT_NUMBER,
    BEFORE_AFTER_NEEDS_DATE,
    NO_TAG_CHOSEN,
    NO_FOLDER_CHOSEN,
    TEMPLATE_PROBLEM,
    NO_TAGS,
    NO_DESTINATION,
}

/** The kinds of condition the editor can add. "It mentions" is the sentence's own; the rest are under More conditions. */
enum class ConditionKind {
    TEXT,
    TYPE,
    FIELD,
    TAG,
    FOLDER,
    PAGES,
    MODE,
    ;

    fun starter(): RuleCondition = when (this) {
        TYPE -> RuleCondition.DocumentTypeIs(DocumentType.RECEIPT)
        TEXT -> RuleCondition.TextContains(subject = TextSubject.TEXT, matcher = TextMatcher.ANY_WORD, terms = "")
        FIELD -> RuleCondition.FieldIs(field = "DATE", op = CompareOp.AFTER, operand = "")
        TAG -> RuleCondition.HasTag(TagId(""))
        FOLDER -> RuleCondition.InFolder(FolderId(""))
        PAGES -> RuleCondition.PageCount(op = CompareOp.AT_LEAST, count = 1)
        MODE -> RuleCondition.SourceModeIs(SourceMode.RECEIPT)
    }
}

/** The document types the editor offers, in the order the picker shows them. */
val OfferedDocumentTypes: List<DocumentType> = listOf(
    DocumentType.RECEIPT,
    DocumentType.DOCUMENT,
    DocumentType.ID_CARD,
    DocumentType.PASSPORT,
    DocumentType.BUSINESS_CARD,
    DocumentType.BOOK,
    DocumentType.WHITEBOARD,
    DocumentType.TABLE,
    DocumentType.PHOTO,
    DocumentType.BARCODE,
)

/** The capture modes a trigger or a condition can be limited to. */
val OfferedSourceModes: List<SourceMode> = listOf(
    SourceMode.DOCUMENT,
    SourceMode.RECEIPT,
    SourceMode.ID_CARD,
    SourceMode.PASSPORT,
    SourceMode.BUSINESS_CARD,
    SourceMode.BOOK,
    SourceMode.WHITEBOARD,
    SourceMode.TABLE,
    SourceMode.PHOTO,
    SourceMode.BARCODE,
)

/** The colours a Colour step can set. */
val OfferedColors: List<DocumentColor> = DocumentColor.entries

/** The fields a field condition can read: the three a document is named from, and the total read from its lines. */
val OfferedFields: List<String> = listOf("DATE", "ISSUER", "TITLE", "AMOUNT")

/** The comparisons a field condition offers. */
val OfferedOps: List<CompareOp> = listOf(
    CompareOp.EQUALS,
    CompareOp.NOT_EQUALS,
    CompareOp.BEFORE,
    CompareOp.AFTER,
    CompareOp.CONTAINS,
    CompareOp.LESS_THAN,
    CompareOp.AT_MOST,
    CompareOp.GREATER_THAN,
    CompareOp.AT_LEAST,
)

/** The comparisons a page-count condition offers. */
val PageOps: List<CompareOp> = listOf(
    CompareOp.EQUALS,
    CompareOp.AT_LEAST,
    CompareOp.AT_MOST,
    CompareOp.LESS_THAN,
    CompareOp.GREATER_THAN,
)

/** The schedules a scheduled automation offers. */
val OfferedCadences: List<Cadence> = Cadence.entries

/**
 * The parts of a naming template as labelled chips, never braces (the glossary: "Tokens show as labelled chips"): each
 * `{token…}` becomes its [label], and the text between stays as typed. Pure, so a test can check it.
 */
object TemplateParts {
    private val TOKEN = Regex("""\{([a-zA-Z]+)[^}]*\}""")

    sealed interface Part {
        data class Text(val text: String) : Part

        data class Token(val name: String) : Part
    }

    fun parts(template: String): List<Part> {
        val out = mutableListOf<Part>()
        var last = 0
        for (match in TOKEN.findAllIn(template)) {
            if (match.range.first > last) out += Part.Text(template.substring(last, match.range.first))
            out += Part.Token(match.groupValues[1].lowercase())
            last = match.range.last + 1
        }
        if (last < template.length) out += Part.Text(template.substring(last))
        return out.filterNot { it is Part.Text && it.text.isBlank() }
    }

    /** The template as words: each token's [label], joined by the text between, trimmed. */
    fun label(template: String, label: (String) -> String, separator: String): String =
        parts(template).joinToString(separator) { part ->
            when (part) {
                is Part.Text -> part.text.trim()
                is Part.Token -> label(part.name)
            }
        }
}
