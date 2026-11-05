// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationOptions
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.StepKind
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TextMatcher
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.JsonObject
import org.junit.Test

/** The draft is what the sentence builder saves, so its checks decide what can reach the engines, and its round trip must keep everything. */
class AutomationDraftTest {
    private val tagged = AutomationDraft(steps = listOf(AutomationStep.AddTags(listOf(TagId("t-tax")))))

    @Test
    fun `an empty draft needs a step, and a name is not required`() {
        assertThat(AutomationDraft.blank().problems()).containsExactly(DraftProblem.NO_STEPS)
        assertThat(tagged.problems()).isEmpty()
    }

    @Test
    fun `an unnamed automation is named by its sentence`() {
        val saved = tagged.toAutomation(now = 5L, fallbackName = "When a document has been read, tag it Tax.")
        assertThat(saved.name).isEqualTo("When a document has been read, tag it Tax.")
        assertThat(tagged.copy(name = " Receipts ").toAutomation(5L, "ignored").name).isEqualTo("Receipts")
    }

    @Test
    fun `a saved automation opens as the same draft and saves back unchanged`() {
        val automation = Automation(
            id = AutomationId("a1"),
            name = "Receipts",
            enabled = false,
            trigger = AutomationTrigger.Scanned(SourceMode.RECEIPT),
            conditions = RuleCondition.Group(all = false, items = listOf(RuleCondition.TextContains(terms = "Lidl"))),
            steps = listOf(AutomationStep.ReadTotals, AutomationStep.MoveToFolder(FolderId("f"))),
            options = AutomationOptions(stopProcessing = true, holdWhenUnsure = false),
            lastRunAt = 3L,
            createdAt = 1L,
            updatedAt = 2L,
        )
        val back = AutomationDraft.of(automation).toAutomation(now = 9L, fallbackName = "")
        assertThat(back).isEqualTo(automation.copy(updatedAt = 9L))
    }

    @Test
    fun `a file step is not offered for a scan, and Protect only for I tap Run`() {
        val smaller = AutomationDraft.starter(StepKind.MAKE_SMALLER)
        val scan = AutomationDraft(trigger = AutomationTrigger.Scanned(), steps = listOf(smaller))
        assertThat(scan.problems()).contains(DraftProblem.STEP_NOT_FOR_TRIGGER)
        assertThat(scan.copy(trigger = AutomationTrigger.Imported).problems()).isEmpty()

        val protect = AutomationDraft.starter(StepKind.PROTECT)
        assertThat(AutomationDraft(trigger = AutomationTrigger.Finished, steps = listOf(protect)).problems())
            .contains(DraftProblem.STEP_NOT_FOR_TRIGGER)
        assertThat(AutomationDraft(trigger = AutomationTrigger.Manual, steps = listOf(protect)).problems()).isEmpty()
        assertThat(StepKind.offeredFor(AutomationTrigger.OtherApp)).isEmpty()
    }

    @Test
    fun `a copy is saved with the steps that make it first`() {
        val draft = AutomationDraft(
            trigger = AutomationTrigger.Manual,
            steps = listOf(
                AutomationStep.SendTo("drive"),
                AutomationStep.FileStep("compress", JsonObject(emptyMap())),
                AutomationStep.Rename("{title}"),
            ),
        )
        assertThat(draft.makesCopies).isTrue()
        assertThat(draft.toAutomation(1L, "x").steps).containsExactly(
            AutomationStep.FileStep("compress", JsonObject(emptyMap())),
            AutomationStep.Rename("{title}"),
            AutomationStep.SendTo("drive"),
        ).inOrder()
    }

    @Test
    fun `the steps a person sets wrong are each named`() {
        val draft = AutomationDraft(
            steps = listOf(AutomationStep.AddTags(emptyList()), AutomationStep.SendTo(""), AutomationStep.Rename(" ")),
            conditions = listOf(RuleCondition.TextContains(terms = " "), RuleCondition.TextContains(matcher = TextMatcher.REGEX, terms = "(")),
        )
        assertThat(draft.problems()).containsExactly(
            DraftProblem.TERMS_MISSING,
            DraftProblem.REGEX_INVALID,
            DraftProblem.NO_TAGS,
            DraftProblem.NO_DESTINATION,
            DraftProblem.TEMPLATE_PROBLEM,
        )
    }

    @Test
    fun `steps move within the list and not past either end`() {
        val draft = AutomationDraft(steps = listOf(AutomationStep.ReadTotals, AutomationStep.SetPinned(true)))
        assertThat(draft.movingStep(1, up = true).steps.first()).isEqualTo(AutomationStep.SetPinned(true))
        assertThat(draft.movingStep(0, up = true)).isEqualTo(draft)
        assertThat(draft.removingStep(0).steps).containsExactly(AutomationStep.SetPinned(true))
    }

    @Test
    fun `a new scheduled automation waits a period before its first run`() {
        val saved = AutomationDraft(trigger = AutomationTrigger.Scheduled(Cadence.WEEKLY), steps = tagged.steps).toAutomation(7L, "x")
        assertThat(saved.lastRunAt).isEqualTo(7L)
    }

    private val stored = Automation(
        id = AutomationId("a-1"),
        name = "Monthly",
        trigger = AutomationTrigger.Scheduled(Cadence.MONTHLY),
        steps = tagged.steps,
        lastRunAt = 500L,
    )

    @Test
    fun `saving keeps the run stamp the stored copy has, not the one the editor opened with (A11c-038)`() {
        // The editor opened with lastRunAt 100; a scheduled run has since stamped 500.
        val edited = stored.copy(lastRunAt = 100L, name = "Renamed")
        assertThat(keepingRunStamps(edited, stored, now = 900L).lastRunAt).isEqualTo(500L)
    }

    @Test
    fun `an automation switched to scheduled counts its first period from now (A11c-039)`() {
        val manual = stored.copy(trigger = AutomationTrigger.Manual, lastRunAt = null)
        val switched = manual.copy(trigger = AutomationTrigger.Scheduled(Cadence.DAILY))
        assertThat(keepingRunStamps(switched, manual, now = 900L).lastRunAt).isEqualTo(900L)
    }

    @Test
    fun `a new automation is saved as it is drafted`() {
        val draft = AutomationDraft(trigger = AutomationTrigger.Manual, steps = tagged.steps)
        val fresh = draft.toAutomation(now = 42L, fallbackName = "x")
        assertThat(keepingRunStamps(fresh, null, now = 42L)).isEqualTo(fresh)
    }
}
