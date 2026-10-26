// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.domain.rules.Facts.EXPENSES
import app.openscanner.core.domain.rules.Facts.TAX
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationOptions
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.CopyQueued
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ExpenseAdded
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.RuleChange
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TotalsRead
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import java.util.Locale

/**
 * The one engine running from the automation table (Milestone R, R.7): the board's receipt automation with its money steps, the
 * copy an automation with a file step makes, "I tap Run" in place, the held match applied with the automation's own steps, and the
 * undo of an Expenses entry.
 */
class AutomationEngineTest {
    private val clock = FixedClock()
    private val store = FakeRuleStore()
    private val d1 = DocumentId("d1")
    private val pdf = DocumentId("pdf")
    private val docs = FakeRuleDocuments(
        docs = mutableMapOf(d1 to Facts.doc(), pdf to Facts.doc(id = "pdf", sourceMode = SourceMode.IMPORT)),
        folderIds = setOf(EXPENSES),
    )
    private val money = FakeAutomationMoney(totals = setOf(d1))
    private val copies = FakeAutomationCopies(pdfs = setOf(pdf))
    private val engine = RuleEngine(
        store = store,
        documents = docs,
        sender = FakeRuleSender(),
        money = money,
        copies = copies,
        clock = { clock.read() },
        locale = { Locale.US },
    )

    private fun automation(
        id: String,
        trigger: AutomationTrigger,
        steps: List<AutomationStep>,
        conditions: RuleCondition = RuleCondition.Group(),
    ) = Automation(id = AutomationId(id), name = "Automation $id", trigger = trigger, conditions = conditions, steps = steps)

    private val receipts = automation(
        "receipts",
        AutomationTrigger.Scanned(SourceMode.RECEIPT),
        listOf(AutomationStep.ReadTotals, AutomationStep.AddToExpenses(ExpenseCategoryId("c-food")), AutomationStep.MoveToFolder(EXPENSES)),
    )

    @Test
    fun `a receipt that is scanned has its totals read, is added to Expenses and is filed, as one entry`() = runBlocking {
        store.save(receipts)

        val run = engine.documentFinished(d1).single()

        val entry = store.entry(run.entryId)!!
        assertThat(entry.status).isEqualTo(RuleLogStatus.APPLIED)
        assertThat(entry.changes[0]).isEqualTo(TotalsRead)
        assertThat(entry.changes[1]).isInstanceOf(ExpenseAdded::class.java)
        assertThat(entry.changes[2]).isEqualTo(RuleChange.FolderSet(null, EXPENSES))
        assertThat(money.filed.values.single()).isEqualTo(d1 to ExpenseCategoryId("c-food"))
        assertThat(docs.facts(d1)!!.folder).isEqualTo(EXPENSES)
    }

    @Test
    fun `undo takes the Expenses entry out again and refiles nothing`() = runBlocking {
        store.save(receipts)
        val run = engine.documentFinished(d1).single()

        val result = engine.undo(run.entryId)

        assertThat(result).isEqualTo(UndoResult.Undone(reverted = 2, kept = 0))
        assertThat(money.filed).isEmpty()
        assertThat(docs.facts(d1)!!.folder).isNull()
        assertThat(store.entry(run.entryId)!!.status).isEqualTo(RuleLogStatus.UNDONE)
    }

    @Test
    fun `a receipt already in Expenses is not filed twice, and nothing is logged for that step`() = runBlocking {
        store.save(receipts.copy(steps = listOf(AutomationStep.AddToExpenses(null))))
        engine.documentFinished(d1)

        clock.now += 1
        // A second run over the same receipt (I tap Run) finds it filed already: nothing changes, so nothing is logged.
        val again = engine.runNow(store.automations().single(), listOf(d1)).single()

        assertThat(money.filed).hasSize(1)
        assertThat(again.entryId).isEqualTo(-1L)
        assertThat(store.entriesSnapshot).hasSize(1)
    }

    @Test
    fun `a receipt with no total is said to have none`() = runBlocking {
        money.totals = emptySet()
        store.save(receipts.copy(steps = listOf(AutomationStep.ReadTotals, AutomationStep.AddToExpenses(null))))

        val run = engine.documentFinished(d1).single()

        assertThat(store.entry(run.entryId)!!.changes).containsExactly(
            RuleChange.Skipped(SkipReason.NOTHING_TO_READ.name),
            RuleChange.Skipped(SkipReason.NO_TOTAL.name),
        ).inOrder()
    }

    @Test
    fun `without the money steps in the build, they are logged as unavailable, never dropped`() = runBlocking<Unit> {
        val bare = RuleEngine(store, docs, FakeRuleSender(), clock = { clock.read() }, locale = { Locale.US })
        store.save(receipts.copy(steps = listOf(AutomationStep.ReadTotals)))

        val run = bare.documentFinished(d1).single()

        assertThat(store.entry(run.entryId)!!.changes).containsExactly(RuleChange.Skipped(SkipReason.MONEY_UNAVAILABLE.name))
    }

    @Test
    fun `an automation with a file step queues a copy of an imported PDF and leaves the original alone`() = runBlocking {
        val searchable = automation(
            "searchable",
            AutomationTrigger.Imported,
            listOf(AutomationStep.FileStep("make-searchable", JsonObject(emptyMap())), AutomationStep.AddTags(listOf(TAX))),
        )
        store.save(searchable)

        val run = engine.documentFinished(pdf).single()

        assertThat(copies.queued).containsExactly(AutomationId("searchable") to pdf)
        assertThat(store.entry(run.entryId)!!.changes).containsExactly(CopyQueued("run-1"))
        assertThat(store.entry(run.entryId)!!.undoable).isFalse()
        // The tag goes on the copy, inside the copy run; the original is not touched.
        assertThat(docs.facts(pdf)!!.tags).isEmpty()
    }

    @Test
    fun `a scheduled automation that makes copies copies each PDF once, not once every period`() = runBlocking {
        store.save(
            automation(
                "monthly-copy",
                AutomationTrigger.Scheduled(),
                listOf(AutomationStep.FileStep("make-searchable", JsonObject(emptyMap()))),
            ),
        )

        engine.runScheduled()
        clock.now += 40L * 24 * 60 * 60 * 1000
        engine.runScheduled()

        // The second period would publish the same PDF again; the copy is keyed to the document, so it is queued once.
        assertThat(copies.queued).containsExactly(AutomationId("monthly-copy") to pdf)
        assertThat(store.entriesSnapshot).hasSize(1)
    }

    @Test
    fun `a scan is not a PDF, so an automation that makes copies leaves it alone and logs nothing`() = runBlocking {
        store.save(automation("smaller", AutomationTrigger.Finished, listOf(AutomationStep.FileStep("compress"))))

        assertThat(engine.documentFinished(d1)).isEmpty()
        assertThat(store.entriesSnapshot).isEmpty()
        assertThat(engine.dryRun(store.automations().single(), listOf(d1)).lines.single().outcome)
            .isEqualTo(DryRunOutcome.NOT_A_PDF)
    }

    @Test
    fun `I tap Run is not an event, and runs in place on the documents chosen`() = runBlocking {
        val manual = automation("pin", AutomationTrigger.Manual, listOf(AutomationStep.SetPinned(true)))
        store.save(manual)
        assertThat(engine.documentFinished(d1)).isEmpty()

        val runs = engine.runNow(manual, listOf(d1, d1, pdf))

        assertThat(runs).hasSize(2)
        assertThat(docs.facts(d1)!!.pinned).isTrue()
        assertThat(docs.facts(pdf)!!.pinned).isTrue()
        assertThat(runs.all { store.entry(it.entryId)!!.undoable }).isTrue()
    }

    @Test
    fun `a held match is applied with the automation's own steps, money steps included`() = runBlocking {
        docs.docs[d1] = Facts.doc(typeConfidence = 0.5f)
        store.save(
            receipts.copy(
                trigger = AutomationTrigger.Finished,
                conditions = RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, 0.8f),
                options = AutomationOptions(holdWhenUnsure = true),
            ),
        )
        val held = engine.documentFinished(d1).single()
        assertThat(held.status).isEqualTo(RuleLogStatus.HELD)

        val applied = engine.applyHeld(held.entryId)!!

        assertThat(applied.changes.first()).isEqualTo(TotalsRead)
        assertThat(money.filed).hasSize(1)
    }

    @Test
    fun `the dry run plans the money steps and a copy without doing either`() = runBlocking {
        val report = engine.dryRun(receipts, listOf(d1))

        assertThat(report.lines.single().steps).containsExactly(
            PlannedStep.ReadTotals,
            PlannedStep.AddToExpenses(ExpenseCategoryId("c-food")),
            PlannedStep.Move(null, EXPENSES),
        ).inOrder()
        assertThat(money.read).isEmpty()

        val copy = automation("c", AutomationTrigger.Manual, listOf(AutomationStep.FileStep("compress")))
        assertThat(engine.dryRun(copy, listOf(pdf)).lines.single().steps).containsExactly(PlannedStep.MakeCopy(listOf("compress")))
        assertThat(copies.queued).isEmpty()
    }

    @Test
    fun `the trigger kinds fire for the documents they name`() {
        assertThat(AutomationTriggers.fires(AutomationTrigger.Scanned(null), SourceMode.RECEIPT)).isTrue()
        assertThat(AutomationTriggers.fires(AutomationTrigger.Scanned(SourceMode.BOOK), SourceMode.RECEIPT)).isFalse()
        assertThat(AutomationTriggers.fires(AutomationTrigger.Scanned(null), SourceMode.IMPORT)).isFalse()
        assertThat(AutomationTriggers.fires(AutomationTrigger.Imported, SourceMode.IMPORT)).isTrue()
        assertThat(AutomationTriggers.fires(AutomationTrigger.Finished, SourceMode.IMPORT)).isTrue()
        assertThat(AutomationTriggers.fires(AutomationTrigger.Manual, SourceMode.DOCUMENT)).isFalse()
        assertThat(AutomationTriggers.fires(AutomationTrigger.OtherApp, SourceMode.DOCUMENT)).isFalse()
    }
}
