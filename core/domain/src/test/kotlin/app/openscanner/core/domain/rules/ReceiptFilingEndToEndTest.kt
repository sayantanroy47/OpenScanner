// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.domain.rules.Facts.EXPENSES
import app.openscanner.core.domain.rules.Facts.TAX
import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TextMatcher
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.util.Locale

/**
 * PRD flow F2, end to end over the real engine and the real evaluator, with in-memory stores (FR-WFL-001, FR-WFL-002).
 *
 * "A receipt files and uploads with no taps after capture": the pipeline finishes a receipt and calls the same hook it calls in
 * the app ([DocumentFinishedHook]); the rule renames the receipt, moves it to Expenses, tags it, and sends it to Drive. The person
 * does nothing in between. A receipt the app is not sure of waits in the log instead of uploading.
 */
class ReceiptFilingEndToEndTest {
    private val receiptId = DocumentId("receipt-1")

    /** The rule the PRD names, as the editor would save it. */
    private val receiptsRule = Rule(
        id = RuleId("receipts"),
        name = "Receipts",
        trigger = RuleTrigger.Captured(SourceMode.RECEIPT),
        condition = RuleCondition.Group(
            all = true,
            items = listOf(
                RuleCondition.DocumentTypeIs(DocumentType.RECEIPT, minConfidence = 0.8f),
                RuleCondition.TextContains(matcher = TextMatcher.ANY_WORD, terms = "croma, total"),
                RuleCondition.FieldIs("DATE", CompareOp.AFTER, "2026-01-01"),
            ),
        ),
        actions = listOf(
            RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}"),
            RuleAction.MoveToFolder(EXPENSES),
            RuleAction.AddTags(listOf(TAX)),
            RuleAction.SendTo("drive"),
        ),
        holdWhenUnsure = true,
    )

    private fun harness(
        document: DocumentFacts,
        rules: List<Rule> = listOf(receiptsRule),
    ): Harness {
        val store = FakeRuleStore()
        val docs = FakeRuleDocuments(mutableMapOf(receiptId to document), folderIds = setOf(EXPENSES))
        val sender = FakeRuleSender(offered = setOf("drive"))
        val engine = RuleEngine(store, docs, sender, clock = { 5_000L }, locale = { Locale.US })
        return Harness(store, docs, sender, engine, rules)
    }

    private class Harness(
        val store: FakeRuleStore,
        val docs: FakeRuleDocuments,
        val sender: FakeRuleSender,
        val engine: RuleEngine,
        val rules: List<Rule>,
    ) {
        /** The pipeline's finish: the hook the app gives [DocumentPipeline], which the engine answers. */
        suspend fun pipelineFinishes(id: DocumentId) {
            rules.forEach { store.save(it) }
            val hook: DocumentFinishedHook = engine
            hook.finished(id)
        }
    }

    private fun clearReceipt(): DocumentFacts = Facts.doc(
        id = receiptId.value,
        title = "Scan 3",
        docType = DocumentType.RECEIPT,
        typeConfidence = 0.97f,
        sourceMode = SourceMode.RECEIPT,
        text = "CROMA ELECTRONICS\n05/10/2026\nTotal 1299.00 EUR",
        fields = mapOf(
            "DATE" to ExtractedValue("2026-10-05", 0.92f),
            "ISSUER" to ExtractedValue("Croma", 0.9f),
        ),
    )

    @Test
    fun `a receipt files and uploads with no taps after capture`() = runTest {
        val h = harness(clearReceipt())

        h.pipelineFinishes(receiptId)

        val filed = h.docs.facts(receiptId)!!
        assertThat(filed.title).isEqualTo("Receipt Croma 2026-10-05")
        assertThat(filed.folder).isEqualTo(EXPENSES)
        assertThat(filed.tags).containsExactly(TAX)
        assertThat(h.sender.sent).containsExactly(receiptId to "drive")
        val entry = h.store.entriesSnapshot.single()
        assertThat(entry.status).isEqualTo(RuleLogStatus.APPLIED)
        assertThat(entry.ruleName).isEqualTo("Receipts")
        assertThat(entry.undoable).isTrue()
    }

    @Test
    fun `the same receipt filed by the rule can be taken back, except the upload`() = runTest {
        val h = harness(clearReceipt())
        h.pipelineFinishes(receiptId)
        val entry = h.store.entriesSnapshot.single()

        val result = h.engine.undo(entry.id)

        assertThat(result).isEqualTo(UndoResult.Undone(reverted = 3, kept = 0))
        val back = h.docs.facts(receiptId)!!
        assertThat(back.title).isEqualTo("Scan 3")
        assertThat(back.folder).isNull()
        assertThat(back.tags).isEmpty()
        assertThat(h.sender.sent).hasSize(1)
    }

    @Test
    fun `a receipt read with low confidence waits in the log and uploads nothing`() = runTest {
        val unsure = clearReceipt().copy(typeConfidence = 0.5f)
        val h = harness(unsure)

        h.pipelineFinishes(receiptId)

        val entry = h.store.entriesSnapshot.single()
        assertThat(entry.status).isEqualTo(RuleLogStatus.HELD)
        assertThat(h.sender.sent).isEmpty()
        assertThat(h.docs.facts(receiptId)!!.title).isEqualTo("Scan 3")

        val applied = h.engine.applyHeld(entry.id)

        assertThat(applied!!.status).isEqualTo(RuleLogStatus.APPLIED)
        assertThat(h.sender.sent).containsExactly(receiptId to "drive")
        assertThat(h.docs.facts(receiptId)!!.title).isEqualTo("Receipt Croma 2026-10-05")
    }

    @Test
    fun `a page that is not a receipt is left as it was`() = runTest {
        val letter = clearReceipt().copy(docType = DocumentType.DOCUMENT, typeConfidence = 0.95f, sourceMode = SourceMode.DOCUMENT)
        val h = harness(letter)

        h.pipelineFinishes(receiptId)

        assertThat(h.store.entriesSnapshot).isEmpty()
        assertThat(h.sender.sent).isEmpty()
        assertThat(h.docs.facts(receiptId)!!.title).isEqualTo("Scan 3")
    }

    @Test
    fun `an old receipt does not match the date condition and is not uploaded`() = runTest {
        val old = clearReceipt().copy(
            fields = mapOf(
                "DATE" to ExtractedValue("2019-05-01", 0.92f),
                "ISSUER" to ExtractedValue("Croma", 0.9f),
            ),
        )
        val h = harness(old)

        h.pipelineFinishes(receiptId)

        assertThat(h.sender.sent).isEmpty()
        assertThat(h.store.entriesSnapshot).isEmpty()
    }

    @Test
    fun `an imported receipt does not trigger a rule that is for captures`() = runTest {
        val imported = clearReceipt().copy(sourceMode = SourceMode.IMPORT)
        val h = harness(imported)

        h.pipelineFinishes(receiptId)

        assertThat(h.sender.sent).isEmpty()
    }

    @Test
    fun `when the upload destination is switched off the document is still filed and the send is logged as skipped`() = runTest {
        val h = harness(clearReceipt())
        h.sender.offered = emptySet()

        h.pipelineFinishes(receiptId)

        val entry = h.store.entriesSnapshot.single()
        assertThat(entry.status).isEqualTo(RuleLogStatus.APPLIED)
        assertThat(h.docs.facts(receiptId)!!.folder).isEqualTo(EXPENSES)
        assertThat(h.sender.sent).isEmpty()
        assertThat(entry.changes.last()).isEqualTo(app.openscanner.core.model.RuleChange.Skipped("DESTINATION_UNAVAILABLE"))
    }

    private fun runTest(block: suspend () -> Unit) {
        runBlocking { block() }
    }
}
