// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.domain.extract.ocrLine
import app.openscanner.core.domain.fields.CustomFieldRules
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.fields.ValueSource
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

class SuggestionActionsTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }

    private val invoice = listOf(
        ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
        ocrLine("Invoice INV-1042", top = 0.1f, height = 0.03f),
        ocrLine("14/03/2026", top = 0.5f, height = 0.025f),
    )

    /** Puts [proposal] in the inbox for [documentId] as the stage would, and returns its id. */
    private suspend fun suggest(documentId: DocumentId, proposal: Proposal): String {
        val row = world.suggestions.pendingFrom(documentId, proposal)
        world.suggestions.replacePendingExcept(documentId, kind = "NOTHING", proposals = listOf(row))
        return row.id
    }

    private fun title(kind: String, value: String, targetId: String? = null, learned: Boolean = false) = Proposal(
        kind = kind,
        value = value,
        confidence = 0.6f,
        reason = Reason(Reason.TITLE_LINE, value),
        targetId = targetId,
        learned = learned,
    )

    // ------------------------------------------------------------------ names and titles

    @Test
    fun `accepting a title suggestion renames the document and records the title it replaced`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(doc, title(SuggestionKinds.TITLE, "Invoice INV-1042"))
        val result = world.actions.accept(id)
        assertThat(result.isSuccess).isTrue()
        assertThat(world.documents.document(doc)?.title).isEqualTo("Invoice INV-1042")
        assertThat(world.documents.document(doc)?.titleLocked).isTrue()
        val change = world.suggestions.change(result.getOrNull()!!)!!
        assertThat(change.kind).isEqualTo(SuggestionKinds.TITLE)
        assertThat(change.source).isEqualTo(ChangeSource.ACCEPTED)
        assertThat(change.oldValue).isEqualTo("Scan 14:03")
        assertThat(change.newValue).isEqualTo("Invoice INV-1042")
        assertThat(change.suggestionId).isEqualTo(id)
        assertThat(world.suggestions.get(id)?.status).isEqualTo(SuggestionStatus.ACCEPTED)
    }

    @Test
    fun `an edited value is the one applied, not the one suggested`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(doc, title(SuggestionKinds.NAME, "Invoice INV-1042"))
        assertThat(world.actions.accept(id, editedValue = "Acme invoice 1042").isSuccess).isTrue()
        assertThat(world.documents.document(doc)?.title).isEqualTo("Acme invoice 1042")
        assertThat(world.suggestions.get(id)?.value).isEqualTo("Acme invoice 1042")
    }

    @Test
    fun `an undone rename puts the old title back, locks it, and keeps the entry in the history`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(doc, title(SuggestionKinds.TITLE, "Invoice INV-1042"))
        val changeId = world.actions.accept(id).getOrNull()!!
        assertThat(world.actions.undo(changeId).isSuccess).isTrue()
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
        assertThat(world.documents.document(doc)?.titleLocked).isTrue()
        val change = world.suggestions.change(changeId)!!
        assertThat(change.isUndone).isTrue()
        assertThat(world.suggestions.observeHistory().first().map { it.id }).contains(changeId)
    }

    @Test
    fun `an automatic rename can be undone the same way`() = runTest {
        // The date is labelled, so it is read at 0.9 and the name applies on its own.
        val labelled = listOf(
            ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
            ocrLine("Invoice date: 14/03/2026", top = 0.16f, height = 0.025f),
        )
        val doc = world.document(labelled, title = "Scan 14:03")
        assertThat(world.naming().run(doc)).isTrue()
        val auto = world.suggestions.observeHistory().first().single { it.kind == SuggestionKinds.NAME }
        assertThat(auto.source).isEqualTo(ChangeSource.AUTO)
        assertThat(auto.oldValue).isEqualTo("Scan 14:03")
        assertThat(world.actions.undo(auto.id).isSuccess).isTrue()
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
    }

    // ------------------------------------------------------------------ rejecting and refusing

    @Test
    fun `rejecting a suggestion changes nothing and it stays rejected`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(doc, title(SuggestionKinds.TITLE, "Invoice INV-1042"))
        assertThat(world.actions.reject(id).isSuccess).isTrue()
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
        assertThat(world.suggestions.get(id)?.status).isEqualTo(SuggestionStatus.REJECTED)
        assertThat(world.actions.reject(id).isSuccess).isFalse()
    }

    @Test
    fun `a suggestion cannot be accepted twice, and a missing one is refused`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(doc, title(SuggestionKinds.TITLE, "Invoice INV-1042"))
        assertThat(world.actions.accept(id).isSuccess).isTrue()
        assertThat(world.actions.accept(id).isSuccess).isFalse()
        assertThat(world.actions.accept("no-such-suggestion").isSuccess).isFalse()
    }

    @Test
    fun `an undo of a change that is already undone is refused`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(doc, title(SuggestionKinds.TITLE, "Invoice INV-1042"))
        val changeId = world.actions.accept(id).getOrNull()!!
        assertThat(world.actions.undo(changeId).isSuccess).isTrue()
        assertThat(world.actions.undo(changeId).isSuccess).isFalse()
    }

    @Test
    fun `a blank edited name is refused and the suggestion stays pending`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(doc, title(SuggestionKinds.TITLE, "Invoice INV-1042"))
        assertThat(world.actions.accept(id, editedValue = "   ").isSuccess).isFalse()
        assertThat(world.suggestions.get(id)?.status).isEqualTo(SuggestionStatus.PENDING)
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
    }

    // ------------------------------------------------------------------ filing, and what it teaches

    @Test
    fun `accepting a folder moves the document and teaches the classifier the filing, and undo takes both back`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id =
            suggest(doc, Proposal(SuggestionKinds.FOLDER, "Tax", 0.7f, Reason(Reason.LEARNED_LABEL, "Tax"), "folder-1", learned = true))
        val changeId = world.actions.accept(id).getOrNull()!!
        assertThat(world.documents.document(doc)?.folder).isEqualTo(FolderId("folder-1"))
        assertThat(world.classifier.examples(SuggestionKinds.FOLDER).map { it.label }).containsExactly("folder-1")

        assertThat(world.actions.undo(changeId).isSuccess).isTrue()
        assertThat(world.documents.document(doc)?.folder).isNull()
        assertThat(world.classifier.examples(SuggestionKinds.FOLDER)).isEmpty()
    }

    @Test
    fun `undoing a later filing teaches the earlier folder again, rather than forgetting it`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val bills =
            suggest(doc, Proposal(SuggestionKinds.FOLDER, "Bills", 0.7f, Reason(Reason.LEARNED_LABEL, "Bills"), "folder-1", learned = true))
        world.actions.accept(bills)
        val tax =
            suggest(doc, Proposal(SuggestionKinds.FOLDER, "Tax", 0.7f, Reason(Reason.LEARNED_LABEL, "Tax"), "folder-2", learned = true))
        val taxChange = world.actions.accept(tax).getOrNull()!!
        assertThat(world.classifier.examples(SuggestionKinds.FOLDER).map { it.label }).containsExactly("folder-2")

        assertThat(world.actions.undo(taxChange).isSuccess).isTrue()

        assertThat(world.documents.document(doc)?.folder).isEqualTo(FolderId("folder-1"))
        assertThat(world.classifier.examples(SuggestionKinds.FOLDER).map { it.label }).containsExactly("folder-1")
    }

    @Test
    fun `accepting a tag attaches it, and undo takes off only the tag the change added`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val tag = world.tags.create("Tax").getOrThrow()
        val id = suggest(doc, Proposal(SuggestionKinds.TAG, "Tax", 0.7f, Reason(Reason.LEARNED_LABEL, "Tax"), tag.id.value, learned = true))
        val changeId = world.actions.accept(id).getOrNull()!!
        assertThat(world.tags.observeOf(doc).first().map { it.id }).contains(tag.id)
        world.actions.undo(changeId)
        assertThat(world.tags.observeOf(doc).first().map { it.id }).doesNotContain(tag.id)
    }

    @Test
    fun `a tag the document already had is left on it when the change is undone`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val tag = world.tags.create("Tax").getOrThrow()
        world.tags.assign(listOf(doc), listOf(tag.id))
        val id = suggest(doc, Proposal(SuggestionKinds.TAG, "Tax", 0.7f, Reason(Reason.LEARNED_LABEL, "Tax"), tag.id.value, learned = true))
        val changeId = world.actions.accept(id).getOrNull()!!
        world.actions.undo(changeId)
        assertThat(world.tags.observeOf(doc).first().map { it.id }).contains(tag.id)
    }

    @Test
    fun `an edited correspondent name creates that correspondent and assigns it, and undo removes the assignment`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(
            doc,
            Proposal(SuggestionKinds.CORRESPONDENT, "Acme Ltd", 0.8f, Reason(Reason.LETTERHEAD_CORRESPONDENT, "Acme Ltd")),
        )
        val changeId = world.actions.accept(id, editedValue = "Beta Corp").getOrNull()!!
        val assigned = world.correspondents.correspondentOf(doc)
        assertThat(assigned).isNotNull()
        assertThat(world.correspondents.findByName("Beta Corp")?.id).isEqualTo(assigned)
        world.actions.undo(changeId)
        assertThat(world.correspondents.correspondentOf(doc)).isNull()
    }

    @Test
    fun `a type suggestion sets the document type, and a type that does not exist is refused`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val id = suggest(doc, Proposal(SuggestionKinds.TYPE, "receipt", 0.7f, Reason(Reason.LEARNED_LABEL, "receipt"), learned = true))
        val changeId = world.actions.accept(id).getOrNull()!!
        assertThat(world.documents.document(doc)?.docType).isEqualTo(DocumentType.RECEIPT)
        world.actions.undo(changeId)
        assertThat(world.documents.document(doc)?.docType).isEqualTo(DocumentType.UNKNOWN)

        val bad = suggest(doc, Proposal(SuggestionKinds.TYPE, "no-such-type", 0.7f, Reason(Reason.LEARNED_LABEL), learned = true))
        assertThat(world.actions.accept(bad).isSuccess).isFalse()
    }

    // ------------------------------------------------------------------ dates

    @Test
    fun `accepting a date settles it at full confidence, and undo puts back the value and confidence it had`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        world.extracted.replace(
            doc,
            listOf(ExtractedField(MetadataField.DATE, "2026-03-14", 0.6f, "p1", 0, PageBox(0.1f, 0.1f, 0.5f, 0.2f), "14/03/2026")),
        )
        val id = suggest(doc, Proposal(SuggestionKinds.DATE, "2026-03-14", 0.6f, Reason(Reason.DATE_UNLABELLED, "14/03/2026")))
        val changeId = world.actions.accept(id).getOrNull()!!
        assertThat(world.extracted.valueOf(doc, MetadataField.DATE)?.confidence).isEqualTo(1f)
        world.actions.undo(changeId)
        assertThat(world.extracted.valueOf(doc, MetadataField.DATE)?.confidence).isWithin(1e-6f).of(0.6f)
        assertThat(world.extracted.valueOf(doc, MetadataField.DATE)?.value).isEqualTo("2026-03-14")
    }

    @Test
    fun `an edited date that is not a date is refused and nothing changes`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        world.extracted.replace(
            doc,
            listOf(ExtractedField(MetadataField.DATE, "2026-03-14", 0.6f, "p1", 0, PageBox(0.1f, 0.1f, 0.5f, 0.2f), "14/03/2026")),
        )
        val id = suggest(doc, Proposal(SuggestionKinds.DATE, "2026-03-14", 0.6f, Reason(Reason.DATE_UNLABELLED, "14/03/2026")))
        assertThat(world.actions.accept(id, editedValue = "next week").isSuccess).isFalse()
        assertThat(world.extracted.valueOf(doc, MetadataField.DATE)?.confidence).isWithin(1e-6f).of(0.6f)
    }

    // ------------------------------------------------------------------ custom fields

    @Test
    fun `an accepted custom field value is stored in its canonical form, as the person's, and undo clears it`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val definition = world.fields.addDef("receipt", "Expiry date", FieldKind.DATE)!!
        val id =
            suggest(
                doc,
                Proposal(
                    SuggestionKinds.field(definition.id),
                    "2026-03-14",
                    0.85f,
                    Reason(Reason.CUSTOM_LABELLED, "Expiry date"),
                    validated = true,
                ),
            )
        val changeId = world.actions.accept(id, editedValue = "14.03.2026").getOrNull()!!
        val stored = world.fields.valuesOf(doc)[definition.id]!!
        assertThat(stored.value).isEqualTo("2026-03-14")
        assertThat(stored.source).isEqualTo(ValueSource.PERSON)
        world.actions.undo(changeId)
        assertThat(world.fields.valuesOf(doc)).doesNotContainKey(definition.id)
    }

    @Test
    fun `a custom field value that does not parse as the field's kind is refused`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val definition = world.fields.addDef("receipt", "Quantity", FieldKind.NUMBER)!!
        val id = suggest(doc, Proposal(SuggestionKinds.field(definition.id), "12", 0.85f, Reason(Reason.CUSTOM_LABELLED, "Quantity")))
        assertThat(world.actions.accept(id, editedValue = "twelve").isSuccess).isFalse()
        assertThat(world.fields.valuesOf(doc)).isEmpty()
        assertThat(CustomFieldRules.normalise(FieldKind.NUMBER, "twelve")).isNull()
    }

    // ------------------------------------------------------------------ automatic application

    @Test
    fun `an automatic correspondent needs a correspondent to attach, and records the change as automatic`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val acme = world.correspondents.ensure("Acme Ltd")!!
        val noTarget = Proposal(SuggestionKinds.CORRESPONDENT, "Acme Ltd", 0.9f, Reason(Reason.IDENTIFIER_IBAN, "X"), validated = true)
        assertThat(world.actions.applyAutomatically(doc, noTarget)).isFalse()

        val withTarget = noTarget.copy(targetId = acme.id)
        assertThat(world.actions.applyAutomatically(doc, withTarget)).isTrue()
        assertThat(world.correspondents.correspondentOf(doc)).isEqualTo(acme.id)
        val change = world.suggestions.observeHistory().first().single()
        assertThat(change.source).isEqualTo(ChangeSource.AUTO)
        assertThat(change.kind).isEqualTo(SuggestionKinds.CORRESPONDENT)
        assertThat(change.suggestionId).isNull()
    }

    @Test
    fun `an automatic correspondent does not overwrite one the person filed the document under since the proposal was made`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val acme = world.correspondents.ensure("Acme Ltd")!!
        val chosen = world.correspondents.ensure("Other Bank")!!
        // The person files the document first; the pipeline's proposal for Acme was made before that and still arrives.
        world.correspondents.assign(doc, chosen.id)
        val proposal = Proposal(
            SuggestionKinds.CORRESPONDENT,
            "Acme Ltd",
            0.9f,
            Reason(Reason.IDENTIFIER_IBAN, "X"),
            targetId = acme.id,
            validated = true,
        )

        assertThat(world.actions.applyAutomatically(doc, proposal)).isFalse()
        assertThat(world.correspondents.correspondentOf(doc)).isEqualTo(chosen.id)
        assertThat(world.suggestions.observeHistory().first()).isEmpty()
    }

    @Test
    fun `an automatic custom field is filled, and a field kind that is not a field is not`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val definition = world.fields.addDef("receipt", "Policy no", FieldKind.TEXT)!!
        val filled =
            Proposal(SuggestionKinds.field(definition.id), "4411-22", 0.85f, Reason(Reason.CUSTOM_LABELLED, "Policy no"), validated = true)
        assertThat(world.actions.applyAutomatically(doc, filled)).isTrue()
        assertThat(world.fields.valuesOf(doc)[definition.id]?.source).isEqualTo(ValueSource.AUTO)
        assertThat(world.actions.applyAutomatically(doc, filled.copy(kind = SuggestionKinds.TITLE))).isFalse()
    }

    @Test
    fun `the classifier learns from an accepted correspondent's name and not from a rejected one`() = runTest {
        val doc = world.document(invoice, title = "Scan 14:03")
        val first =
            suggest(doc, Proposal(SuggestionKinds.CORRESPONDENT, "Acme Ltd", 0.7f, Reason(Reason.LETTERHEAD_CORRESPONDENT, "Acme Ltd")))
        world.actions.reject(first)
        assertThat(world.classifier.examples(SuggestionKinds.CORRESPONDENT)).isEmpty()

        // A different value makes a different suggestion: the rejected one keeps its id and stays rejected.
        val second =
            suggest(
                doc,
                Proposal(SuggestionKinds.CORRESPONDENT, "Acme Limited", 0.7f, Reason(Reason.LETTERHEAD_CORRESPONDENT, "Acme Limited")),
            )
        assertThat(world.actions.accept(second).isSuccess).isTrue()
        assertThat(world.classifier.examples(SuggestionKinds.CORRESPONDENT)).hasSize(1)
    }
}
