// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.domain.naming.NamingTemplate
import app.openscanner.core.domain.rules.Compare
import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TextSubject
import app.openscanner.core.model.Cadence

/**
 * The rule being edited, as the editor holds it while the person works (FR-WFL-001).
 *
 * The editor builds one flat group: the conditions are all-of or any-of, and a nested group an earlier build saved is kept as it
 * is. A draft is not a rule until [toRule]; [problems] says what stops it from being saved, and the screen shows each one under
 * the field it is about.
 */
data class RuleDraft(
    val id: RuleId? = null,
    val name: String = "",
    val enabled: Boolean = true,
    val trigger: RuleTrigger = RuleTrigger.Finished,
    val anyOf: Boolean = false,
    val conditions: List<RuleCondition> = emptyList(),
    val actions: List<RuleAction> = emptyList(),
    val stopProcessing: Boolean = false,
    val holdWhenUnsure: Boolean = true,
    val lastRunAt: Long? = null,
    val createdAt: Long = 0,
) {
    /** The rule this draft saves as, stamped with [now]. A new rule gets a new id. */
    fun toRule(now: Long): Rule = Rule(
        id = id ?: Ids.rule(),
        name = name.trim(),
        enabled = enabled,
        trigger = trigger,
        condition = RuleCondition.Group(all = !anyOf, items = conditions),
        actions = actions,
        stopProcessing = stopProcessing,
        holdWhenUnsure = holdWhenUnsure,
        // A new scheduled rule counts its first period from when it is made, so it does not fire the day it is saved.
        lastRunAt = lastRunAt ?: if (id == null && trigger is RuleTrigger.Scheduled) now else null,
        createdAt = if (id == null) now else createdAt,
        updatedAt = now,
    )

    /** Every reason this draft cannot be saved yet. Empty means it can. */
    fun problems(): List<DraftProblem> {
        val found = mutableListOf<DraftProblem>()
        if (name.isBlank()) found += DraftProblem.NAME_MISSING
        if (actions.isEmpty()) found += DraftProblem.NO_ACTIONS
        conditions.forEach { found += conditionProblems(it) }
        actions.forEach { found += actionProblems(it) }
        return found.distinct()
    }

    val canSave: Boolean get() = problems().isEmpty()

    /** Adds a condition of [kind], with the values a new one starts with. */
    fun withCondition(kind: ConditionKind): RuleDraft = copy(conditions = conditions + kind.starter())

    fun replacingCondition(index: Int, condition: RuleCondition): RuleDraft =
        copy(conditions = conditions.mapIndexed { i, old -> if (i == index) condition else old })

    fun removingCondition(index: Int): RuleDraft = copy(conditions = conditions.filterIndexed { i, _ -> i != index })

    fun withAction(kind: ActionKind): RuleDraft = copy(actions = actions + kind.starter())

    fun replacingAction(index: Int, action: RuleAction): RuleDraft =
        copy(actions = actions.mapIndexed { i, old -> if (i == index) action else old })

    fun removingAction(index: Int): RuleDraft = copy(actions = actions.filterIndexed { i, _ -> i != index })

    companion object {
        /** The draft a saved rule opens as. */
        fun of(rule: Rule): RuleDraft {
            val group = rule.condition as? RuleCondition.Group
            return RuleDraft(
                id = rule.id,
                name = rule.name,
                enabled = rule.enabled,
                trigger = rule.trigger,
                anyOf = group?.all == false,
                conditions = group?.items ?: listOf(rule.condition),
                actions = rule.actions,
                stopProcessing = rule.stopProcessing,
                holdWhenUnsure = rule.holdWhenUnsure,
                lastRunAt = rule.lastRunAt,
                createdAt = rule.createdAt,
            )
        }

        /** A new rule with nothing in it yet: the editor asks for a name, a condition if there is one to add, and an action. */
        fun blank(): RuleDraft = RuleDraft()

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
                when {
                    operand.isEmpty() -> add(DraftProblem.OPERAND_MISSING)
                    condition.op == CompareOp.BEFORE || condition.op == CompareOp.AFTER ->
                        if (Compare.date(operand) == null) add(DraftProblem.OPERAND_NOT_DATE)
                    condition.op in ORDERING && Compare.amount(operand) == null -> add(DraftProblem.OPERAND_NOT_NUMBER)
                }
            }

            is RuleCondition.HasTag -> if (condition.tag.value.isBlank()) listOf(DraftProblem.NO_TAG_CHOSEN) else emptyList()
            is RuleCondition.InFolder -> if (condition.folder.value.isBlank()) listOf(DraftProblem.NO_FOLDER_CHOSEN) else emptyList()
            is RuleCondition.DocumentTypeIs, is RuleCondition.PageCount, is RuleCondition.SourceModeIs, is RuleCondition.Group -> emptyList()
        }

        private fun actionProblems(action: RuleAction): List<DraftProblem> = when (action) {
            is RuleAction.Rename -> when {
                action.template.isBlank() -> listOf(DraftProblem.TEMPLATE_PROBLEM)
                NamingTemplate.problems(action.template).isNotEmpty() -> listOf(DraftProblem.TEMPLATE_PROBLEM)
                else -> emptyList()
            }

            is RuleAction.AddTags -> if (action.tags.isEmpty()) listOf(DraftProblem.NO_TAGS) else emptyList()
            is RuleAction.RemoveTags -> if (action.tags.isEmpty()) listOf(DraftProblem.NO_TAGS) else emptyList()
            is RuleAction.SendTo -> if (action.destinationId.isBlank()) listOf(DraftProblem.NO_DESTINATION) else emptyList()
            is RuleAction.MoveToFolder, is RuleAction.SetColor, is RuleAction.SetPinned -> emptyList()
        }

        /** The comparisons that need a number, or a date for the two that order by date. */
        private val ORDERING = setOf(CompareOp.LESS_THAN, CompareOp.AT_MOST, CompareOp.GREATER_THAN, CompareOp.AT_LEAST)
    }
}

/** Why a draft cannot be saved. The screen words each one. */
enum class DraftProblem {
    NAME_MISSING,
    NO_ACTIONS,
    TERMS_MISSING,
    REGEX_INVALID,
    OPERAND_MISSING,
    OPERAND_NOT_DATE,
    OPERAND_NOT_NUMBER,
    NO_TAG_CHOSEN,
    NO_FOLDER_CHOSEN,
    TEMPLATE_PROBLEM,
    NO_TAGS,
    NO_DESTINATION,
}

/** The kinds of condition the editor can add. */
enum class ConditionKind {
    TYPE,
    TEXT,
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

/** The kinds of action the editor can add. */
enum class ActionKind {
    RENAME,
    MOVE,
    ADD_TAG,
    REMOVE_TAG,
    COLOR,
    PIN,
    SEND,
    ;

    fun starter(): RuleAction = when (this) {
        RENAME -> RuleAction.Rename("{date:yyyy-MM-dd} {issuer|title|firstline}")
        MOVE -> RuleAction.MoveToFolder(null)
        ADD_TAG -> RuleAction.AddTags(emptyList())
        REMOVE_TAG -> RuleAction.RemoveTags(emptyList())
        COLOR -> RuleAction.SetColor(null)
        PIN -> RuleAction.SetPinned(true)
        SEND -> RuleAction.SendTo("")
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

/** The capture modes a rule can be limited to. */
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

/** The colours a rule can set. */
val OfferedColors: List<DocumentColor> = DocumentColor.entries

/** The fields a field condition can read: the three the document is named from, and the total read from its lines. */
val OfferedFields: List<String> = listOf("DATE", "ISSUER", "TITLE", "AMOUNT")

/** The comparisons a field or page-count condition offers. */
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

/** The text matchers a text condition offers. */
val OfferedMatchers: List<TextMatcher> = TextMatcher.entries

/** The places a text condition can look. */
val OfferedSubjects: List<TextSubject> = TextSubject.entries

/** The schedules a scheduled rule offers. */
val OfferedCadences: List<Cadence> = Cadence.entries
