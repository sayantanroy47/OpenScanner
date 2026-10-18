// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TextMatcher
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The draft is what the editor saves, so its validation decides what can reach the engine, and its conversion must not lose anything. */
class RuleDraftTest {
    private val named = RuleDraft(
        name = "Receipts",
        actions = listOf(RuleAction.AddTags(listOf(TagId("t-tax")))),
    )

    @Test
    fun `an empty draft needs a name and an action`() {
        assertThat(RuleDraft.blank().problems()).containsExactly(DraftProblem.NAME_MISSING, DraftProblem.NO_ACTIONS)
        assertThat(RuleDraft.blank().canSave).isFalse()
    }

    @Test
    fun `a named draft with an action can be saved`() {
        assertThat(named.problems()).isEmpty()
        assertThat(named.canSave).isTrue()
    }

    @Test
    fun `a blank name is a problem even with spaces only`() {
        assertThat(named.copy(name = "   ").problems()).containsExactly(DraftProblem.NAME_MISSING)
    }

    @Test
    fun `a text condition needs terms`() {
        val draft = named.withCondition(ConditionKind.TEXT)
        assertThat(draft.problems()).containsExactly(DraftProblem.TERMS_MISSING)
    }

    @Test
    fun `a regular expression must compile`() {
        val draft = named.copy(conditions = listOf(RuleCondition.TextContains(matcher = TextMatcher.REGEX, terms = "([unclosed")))
        assertThat(draft.problems()).containsExactly(DraftProblem.REGEX_INVALID)
        val ok = named.copy(conditions = listOf(RuleCondition.TextContains(matcher = TextMatcher.REGEX, terms = "total\\s+\\d+")))
        assertThat(ok.problems()).isEmpty()
    }

    @Test
    fun `a date comparison needs a date operand`() {
        val bad = named.copy(conditions = listOf(RuleCondition.FieldIs("DATE", CompareOp.BEFORE, "5 Oct")))
        assertThat(bad.problems()).containsExactly(DraftProblem.OPERAND_NOT_DATE)
        val good = named.copy(conditions = listOf(RuleCondition.FieldIs("DATE", CompareOp.BEFORE, "2026-10-05")))
        assertThat(good.problems()).isEmpty()
    }

    @Test
    fun `an amount comparison needs a number operand`() {
        val bad = named.copy(conditions = listOf(RuleCondition.FieldIs("TOTAL", CompareOp.GREATER_THAN, "a lot")))
        assertThat(bad.problems()).containsExactly(DraftProblem.OPERAND_NOT_NUMBER)
        val good = named.copy(conditions = listOf(RuleCondition.FieldIs("TOTAL", CompareOp.GREATER_THAN, "1,000.50")))
        assertThat(good.problems()).isEmpty()
    }

    @Test
    fun `a field comparison needs an operand at all`() {
        val draft = named.withCondition(ConditionKind.FIELD)
        assertThat(draft.problems()).containsExactly(DraftProblem.OPERAND_MISSING)
    }

    @Test
    fun `a tag or folder condition needs one chosen`() {
        assertThat(named.withCondition(ConditionKind.TAG).problems()).containsExactly(DraftProblem.NO_TAG_CHOSEN)
        assertThat(named.withCondition(ConditionKind.FOLDER).problems()).containsExactly(DraftProblem.NO_FOLDER_CHOSEN)
    }

    @Test
    fun `a rename needs a template that is not blank and has no problem`() {
        assertThat(named.withAction(ActionKind.RENAME).replacingAction(1, RuleAction.Rename("")).problems())
            .containsExactly(DraftProblem.TEMPLATE_PROBLEM)
        assertThat(named.replacingAction(0, RuleAction.Rename("{unknown}")).problems())
            .containsExactly(DraftProblem.TEMPLATE_PROBLEM)
        assertThat(named.replacingAction(0, RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}")).problems()).isEmpty()
    }

    @Test
    fun `tags to add or remove must be chosen, and a destination must be picked`() {
        assertThat(named.replacingAction(0, RuleAction.AddTags(emptyList())).problems()).containsExactly(DraftProblem.NO_TAGS)
        assertThat(named.replacingAction(0, RuleAction.RemoveTags(emptyList())).problems()).containsExactly(DraftProblem.NO_TAGS)
        assertThat(named.replacingAction(0, RuleAction.SendTo("")).problems()).containsExactly(DraftProblem.NO_DESTINATION)
    }

    @Test
    fun `a new rule gets a new id and the time it was made, and the draft keeps its name trimmed`() {
        val rule = named.copy(name = "  Receipts  ").toRule(now = 500L)

        assertThat(rule.name).isEqualTo("Receipts")
        assertThat(rule.id.value).startsWith("r")
        assertThat(rule.createdAt).isEqualTo(500L)
        assertThat(rule.updatedAt).isEqualTo(500L)
    }

    @Test
    fun `an edited rule keeps its id and its creation time, and gets a new update time`() {
        val draft = RuleDraft(id = RuleId("r-keep"), name = "Kept", createdAt = 10L, actions = named.actions)

        val rule = draft.toRule(now = 900L)

        assertThat(rule.id).isEqualTo(RuleId("r-keep"))
        assertThat(rule.createdAt).isEqualTo(10L)
        assertThat(rule.updatedAt).isEqualTo(900L)
    }

    @Test
    fun `any-of makes the saved group an OR, and all-of an AND`() {
        val all = named.withCondition(ConditionKind.MODE).toRule(1L).condition as RuleCondition.Group
        val any = named.copy(anyOf = true).withCondition(ConditionKind.MODE).toRule(1L).condition as RuleCondition.Group

        assertThat(all.all).isTrue()
        assertThat(any.all).isFalse()
        assertThat(any.items).hasSize(1)
    }

    @Test
    fun `a new scheduled rule counts its first period from when it is saved`() {
        val scheduled = named.copy(trigger = RuleTrigger.Scheduled(app.openscanner.core.model.Cadence.MONTHLY))

        assertThat(scheduled.toRule(now = 800L).lastRunAt).isEqualTo(800L)
        assertThat(named.toRule(now = 800L).lastRunAt).isNull()
        val kept = RuleDraft(id = RuleId("r"), name = "x", trigger = RuleTrigger.Scheduled(), lastRunAt = 5L, actions = named.actions)
        assertThat(kept.toRule(now = 800L).lastRunAt).isEqualTo(5L)
    }

    @Test
    fun `a saved rule opens as the same draft it was saved from`() {
        val rule = Rule(
            id = RuleId("r-1"),
            name = "Receipts",
            trigger = RuleTrigger.Captured(SourceMode.RECEIPT),
            condition = RuleCondition.Group(
                all = false,
                items = listOf(RuleCondition.DocumentTypeIs(DocumentType.RECEIPT), RuleCondition.SourceModeIs(SourceMode.RECEIPT)),
            ),
            actions = listOf(RuleAction.SetColor(DocumentColor.SAGE)),
            stopProcessing = true,
            holdWhenUnsure = false,
            lastRunAt = 7L,
            createdAt = 3L,
            updatedAt = 4L,
        )

        val draft = RuleDraft.of(rule)

        assertThat(draft.id).isEqualTo(RuleId("r-1"))
        assertThat(draft.anyOf).isTrue()
        assertThat(draft.conditions).hasSize(2)
        assertThat(draft.trigger).isEqualTo(RuleTrigger.Captured(SourceMode.RECEIPT))
        assertThat(draft.stopProcessing).isTrue()
        assertThat(draft.holdWhenUnsure).isFalse()
        assertThat(draft.toRule(now = 99L).copy(updatedAt = 0L)).isEqualTo(rule.copy(updatedAt = 0L))
    }

    @Test
    fun `a rule whose condition is a single test opens with that test as its one condition`() {
        val rule = Rule(id = RuleId("r"), name = "one", condition = RuleCondition.SourceModeIs(SourceMode.BOOK))

        assertThat(RuleDraft.of(rule).conditions).containsExactly(RuleCondition.SourceModeIs(SourceMode.BOOK))
    }

    @Test
    fun `conditions and actions can be added, replaced and removed by position`() {
        val draft = RuleDraft.blank()
            .withCondition(ConditionKind.TYPE)
            .withCondition(ConditionKind.PAGES)
            .replacingCondition(0, RuleCondition.DocumentTypeIs(DocumentType.BOOK))
            .removingCondition(1)
            .withAction(ActionKind.PIN)
            .withAction(ActionKind.COLOR)
            .replacingAction(1, RuleAction.SetColor(DocumentColor.CLAY))
            .removingAction(0)

        assertThat(draft.conditions).containsExactly(RuleCondition.DocumentTypeIs(DocumentType.BOOK))
        assertThat(draft.actions).containsExactly(RuleAction.SetColor(DocumentColor.CLAY))
    }

    @Test
    fun `each kind of condition starts as the test it names`() {
        assertThat(ConditionKind.TYPE.starter()).isInstanceOf(RuleCondition.DocumentTypeIs::class.java)
        assertThat(ConditionKind.TEXT.starter()).isInstanceOf(RuleCondition.TextContains::class.java)
        assertThat(ConditionKind.FIELD.starter()).isInstanceOf(RuleCondition.FieldIs::class.java)
        assertThat(ConditionKind.TAG.starter()).isEqualTo(RuleCondition.HasTag(TagId("")))
        assertThat(ConditionKind.FOLDER.starter()).isEqualTo(RuleCondition.InFolder(FolderId("")))
        assertThat(ConditionKind.PAGES.starter()).isInstanceOf(RuleCondition.PageCount::class.java)
        assertThat(ConditionKind.MODE.starter()).isInstanceOf(RuleCondition.SourceModeIs::class.java)
    }

    @Test
    fun `each kind of action starts as the action it names, with nothing chosen that must be`() {
        assertThat(ActionKind.MOVE.starter()).isEqualTo(RuleAction.MoveToFolder(null))
        assertThat(ActionKind.ADD_TAG.starter()).isEqualTo(RuleAction.AddTags(emptyList()))
        assertThat(ActionKind.SEND.starter()).isEqualTo(RuleAction.SendTo(""))
        assertThat(ActionKind.PIN.starter()).isEqualTo(RuleAction.SetPinned(true))
    }

    @Test
    fun `the offered lists cover the choices the editor shows`() {
        assertThat(OfferedDocumentTypes).contains(DocumentType.RECEIPT)
        assertThat(OfferedSourceModes).contains(SourceMode.RECEIPT)
        assertThat(OfferedFields).containsExactly("DATE", "ISSUER", "TITLE", "AMOUNT").inOrder()
        assertThat(OfferedColors).hasSize(5)
    }
}
