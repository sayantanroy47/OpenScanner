// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.domain.rules.Facts.EXPENSES
import app.openscanner.core.domain.rules.Facts.OTHER
import app.openscanner.core.domain.rules.Facts.TAX
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.TagId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class RulePlannerTest {
    private val context = PlanContext(
        folders = setOf(EXPENSES, OTHER),
        destinations = setOf("drive"),
        takenTitles = emptyList(),
        locale = Locale.US,
    )

    private fun plan(action: RuleAction, facts: DocumentFacts = Facts.doc(), ctx: PlanContext = context) =
        RulePlanner.plan(action, facts, ctx)

    // ---------------------------------------------------------------- folders

    @Test
    fun `moving to a folder the document is not in plans a move from where it is`() {
        val step = plan(RuleAction.MoveToFolder(EXPENSES), Facts.doc(folder = OTHER))
        assertThat(step).isEqualTo(PlannedStep.Move(OTHER, EXPENSES))
    }

    @Test
    fun `moving to the folder it is already in changes nothing`() {
        val step = plan(RuleAction.MoveToFolder(EXPENSES), Facts.doc(folder = EXPENSES))
        assertThat(step).isEqualTo(PlannedStep.Unchanged(RuleAction.MoveToFolder(EXPENSES)))
    }

    @Test
    fun `moving to the top level needs no folder to exist`() {
        val step = plan(RuleAction.MoveToFolder(null), Facts.doc(folder = EXPENSES), context.copy(folders = emptySet()))
        assertThat(step).isEqualTo(PlannedStep.Move(EXPENSES, null))
    }

    @Test
    fun `moving to a folder that does not exist is skipped`() {
        val step = plan(RuleAction.MoveToFolder(FolderId("gone")))
        assertThat(step).isEqualTo(PlannedStep.Skipped(RuleAction.MoveToFolder(FolderId("gone")), SkipReason.FOLDER_MISSING))
    }

    // ---------------------------------------------------------------- names

    @Test
    fun `a rename renders the template from the extracted date and issuer`() {
        val step = plan(RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}"))
        val rename = step as PlannedStep.Rename
        assertThat(rename.from).isEqualTo("Scan 1")
        assertThat(rename.to).contains("Croma")
        assertThat(rename.to).contains("2026-10-05")
    }

    @Test
    fun `a rename to the name the document already has changes nothing`() {
        val facts = Facts.doc(title = "Croma")
        assertThat(plan(RuleAction.Rename("{issuer}"), facts)).isEqualTo(PlannedStep.Unchanged(RuleAction.Rename("{issuer}")))
    }

    @Test
    fun `a rename of a title the person set is skipped`() {
        val step = plan(RuleAction.Rename("Receipt {issuer}"), Facts.doc(titleLocked = true))
        assertThat(step).isEqualTo(PlannedStep.Skipped(RuleAction.Rename("Receipt {issuer}"), SkipReason.TITLE_LOCKED))
    }

    @Test
    fun `a counter steps past a title already in use`() {
        val taken = context.copy(takenTitles = listOf("Croma 1"))
        val rename = plan(RuleAction.Rename("{issuer} {counter}"), ctx = taken) as PlannedStep.Rename
        assertThat(rename.to).isNotEqualTo("Croma 1")
        assertThat(rename.to).startsWith("Croma")
    }

    @Test
    fun `an unread type names nothing, so the type token falls through`() {
        val facts = Facts.doc(docType = DocumentType.UNKNOWN, fields = mapOf("ISSUER" to ExtractedValue("Croma", 0.9f)))
        val rename = plan(RuleAction.Rename("{type|issuer}"), facts) as PlannedStep.Rename
        assertThat(rename.to).isEqualTo("Croma")
    }

    @Test
    fun `naming facts come from the extracted values and the first line of text`() {
        val facts = Facts.doc(text = "\n  \nCROMA BEREICH\nTotal")
        val named = RulePlanner.namingFacts(facts)
        assertThat(named.date).isEqualTo(LocalDate.of(2026, 10, 5))
        assertThat(named.issuer).isEqualTo("Croma")
        assertThat(named.firstLine).isEqualTo("CROMA BEREICH")
        assertThat(named.type).isEqualTo("receipt")
    }

    @Test
    fun `an extracted date that is not a date gives no date`() {
        val facts = Facts.doc(fields = mapOf("DATE" to ExtractedValue("5 Oct", 0.9f)))
        assertThat(RulePlanner.namingFacts(facts).date).isNull()
    }

    // ---------------------------------------------------------------- tags, colour, pin, send

    @Test
    fun `adding tags plans only the ones the document lacks`() {
        val other = TagId("t-other")
        val step = plan(RuleAction.AddTags(listOf(TAX, other, TAX)), Facts.doc(tags = setOf(TAX)))
        assertThat(step).isEqualTo(PlannedStep.AddTags(listOf(other)))
    }

    @Test
    fun `a tag deleted since the rule was saved is not planned, and the tags that still exist are`() {
        // R13a-011: the dry run listed a deleted tag as added, while the run skipped it and logged it anyway.
        val gone = TagId("t-gone")

        val step = plan(RuleAction.AddTags(listOf(gone, TAX)), Facts.doc(), context.copy(liveTags = setOf(TAX)))

        assertThat(step).isEqualTo(PlannedStep.AddTags(listOf(TAX)))
    }

    @Test
    fun `a rule whose only tag was deleted changes nothing`() {
        val step = plan(RuleAction.AddTags(listOf(TagId("t-gone"))), Facts.doc(), context.copy(liveTags = emptySet()))

        assertThat(step).isInstanceOf(PlannedStep.Unchanged::class.java)
    }

    @Test
    fun `adding a tag the document already has changes nothing`() {
        val step = plan(RuleAction.AddTags(listOf(TAX)), Facts.doc(tags = setOf(TAX)))
        assertThat(step).isInstanceOf(PlannedStep.Unchanged::class.java)
    }

    @Test
    fun `removing plans only the tags the document carries`() {
        val other = TagId("t-other")
        val step = plan(RuleAction.RemoveTags(listOf(TAX, other)), Facts.doc(tags = setOf(TAX)))
        assertThat(step).isEqualTo(PlannedStep.RemoveTags(listOf(TAX)))
    }

    @Test
    fun `removing a tag the document lacks changes nothing`() {
        assertThat(plan(RuleAction.RemoveTags(listOf(TAX)), Facts.doc())).isInstanceOf(PlannedStep.Unchanged::class.java)
    }

    @Test
    fun `a colour is planned from the current colour, and the same colour changes nothing`() {
        assertThat(plan(RuleAction.SetColor(DocumentColor.SAGE), Facts.doc(color = DocumentColor.CLAY)))
            .isEqualTo(PlannedStep.SetColor(DocumentColor.CLAY, DocumentColor.SAGE))
        assertThat(plan(RuleAction.SetColor(DocumentColor.SAGE), Facts.doc(color = DocumentColor.SAGE)))
            .isInstanceOf(PlannedStep.Unchanged::class.java)
    }

    @Test
    fun `clearing a colour that is not set changes nothing`() {
        assertThat(plan(RuleAction.SetColor(null), Facts.doc())).isInstanceOf(PlannedStep.Unchanged::class.java)
    }

    @Test
    fun `pinning plans a change only when the state differs`() {
        assertThat(plan(RuleAction.SetPinned(true), Facts.doc())).isEqualTo(PlannedStep.SetPinned(false, true))
        assertThat(plan(RuleAction.SetPinned(false), Facts.doc())).isInstanceOf(PlannedStep.Unchanged::class.java)
    }

    @Test
    fun `a send to a destination that is on is planned`() {
        assertThat(plan(RuleAction.SendTo("drive"))).isEqualTo(PlannedStep.Send("drive"))
    }

    @Test
    fun `a send to a destination that is off is skipped`() {
        assertThat(plan(RuleAction.SendTo("email"))).isEqualTo(
            PlannedStep.Skipped(RuleAction.SendTo("email"), SkipReason.DESTINATION_UNAVAILABLE),
        )
    }

    @Test
    fun `a list of actions is planned in order, one step each`() {
        val steps = RulePlanner.plan(
            listOf(RuleAction.AddTags(listOf(TAX)), RuleAction.SetPinned(true)),
            Facts.doc(),
            context,
        )
        assertThat(steps).hasSize(2)
        assertThat(steps[0]).isEqualTo(PlannedStep.AddTags(listOf(TAX)))
        assertThat(steps[1]).isEqualTo(PlannedStep.SetPinned(false, true))
    }

    @Test
    fun `steps are planned on the document as the steps before them leave it (A11e)`() {
        val steps = RulePlanner.planSteps(
            listOf(
                AutomationStep.AddTags(listOf(TAX)),
                AutomationStep.AddTags(listOf(TAX)),
                AutomationStep.MoveToFolder(EXPENSES),
                AutomationStep.MoveToFolder(EXPENSES),
            ),
            Facts.doc(),
            context,
        )
        // The second tag and the second move change nothing, as the run finds them already done.
        assertThat(steps[1]).isEqualTo(PlannedStep.Unchanged(RuleAction.AddTags(listOf(TAX))))
        assertThat(steps[3]).isEqualTo(PlannedStep.Unchanged(RuleAction.MoveToFolder(EXPENSES)))
    }

    @Test
    fun `a tag added and then removed is planned as removed`() {
        val steps = RulePlanner.planSteps(
            listOf(AutomationStep.AddTags(listOf(TAX)), AutomationStep.RemoveTags(listOf(TAX))),
            Facts.doc(),
            context,
        )
        assertThat(steps[1]).isEqualTo(PlannedStep.RemoveTags(listOf(TAX)))
    }
}
