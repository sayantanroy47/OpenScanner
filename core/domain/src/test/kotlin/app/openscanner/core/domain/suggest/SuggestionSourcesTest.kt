// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.domain.extract.ocrLine
import app.openscanner.core.domain.extract.plainPage
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

class SuggestionSourcesTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }
    private val box = PageBox(0.1f, 0.1f, 0.5f, 0.15f)

    private fun field(
        field: MetadataField,
        value: String,
        confidence: Float,
        literal: String = value,
    ) = ExtractedField(
        field = field,
        value = value,
        confidence = confidence,
        pageId = "p1",
        pageIndex = 0,
        box = box,
        literal = literal,
    )

    private fun facts(
        fields: List<ExtractedField> = emptyList(),
        pages: List<ExtractionPage> = emptyList(),
        docType: String = "receipt",
        tokens: List<String> = emptyList(),
        assigned: Set<String> = emptySet(),
        customValues: Set<String> = emptySet(),
        docId: String = "doc-under-test",
    ) = DocumentFacts(
        documentId = DocumentId(docId),
        docType = docType,
        fields = fields.associateBy { it.field },
        pages = pages,
        text = pages.joinToString("\n") { it.text.text },
        tokens = tokens,
        assigned = assigned,
        customValues = customValues,
        // Tokens are passed in by the test, so each source is tested on the words it is given.
    )

    private fun page(vararg texts: String) = listOf(ExtractionPage("p1", 0, plainPage(*texts)))

    // ------------------------------------------------------------------ extraction

    @Test
    fun `a date read below the threshold is proposed with the text it was read from and where`() {
        val proposals = runBlocking {
            ExtractionSuggestions().propose(facts(fields = listOf(field(MetadataField.DATE, "2026-03-14", 0.6f, "14/03/2026"))))
        }
        assertThat(proposals).hasSize(1)
        val proposal = proposals.single()
        assertThat(proposal.kind).isEqualTo(SuggestionKinds.DATE)
        assertThat(proposal.value).isEqualTo("2026-03-14")
        assertThat(proposal.reason).isEqualTo(Reason(Reason.DATE_UNLABELLED, "14/03/2026"))
        assertThat(proposal.evidence?.pageId).isEqualTo("p1")
        assertThat(proposal.evidence?.box).isEqualTo(box)
    }

    @Test
    fun `a date at the threshold is not a suggestion, because it is shown as read`() {
        val proposals = runBlocking {
            ExtractionSuggestions().propose(facts(fields = listOf(field(MetadataField.DATE, "2026-03-14", SuggestionPolicy.AUTO_APPLY))))
        }
        assertThat(proposals).isEmpty()
    }

    @Test
    fun `a date an undo settled to nothing is not proposed as an empty date`() = runTest {
        val proposals = ExtractionSuggestions().propose(facts(fields = listOf(field(MetadataField.DATE, "", 0f))))
        assertThat(proposals).isEmpty()
    }

    @Test
    fun `a title below the threshold is proposed as a title`() {
        val proposals = runBlocking {
            ExtractionSuggestions().propose(facts(fields = listOf(field(MetadataField.TITLE, "Invoice 7781", 0.6f))))
        }
        assertThat(proposals.map { it.kind }).containsExactly(SuggestionKinds.TITLE)
        assertThat(proposals.single().reason.code).isEqualTo(Reason.TITLE_LINE)
    }

    @Test
    fun `an issuer is not proposed by the extraction source, because the correspondent source proposes it`() {
        val proposals = runBlocking {
            ExtractionSuggestions().propose(facts(fields = listOf(field(MetadataField.ISSUER, "Acme Ltd", 0.7f))))
        }
        assertThat(proposals).isEmpty()
    }

    // ------------------------------------------------------------------ correspondents

    @Test
    fun `a letterhead issuer is proposed as the correspondent it names, and is not validated`() = runTest {
        val proposals = CorrespondentSuggestions(world.correspondents).propose(
            facts(fields = listOf(field(MetadataField.ISSUER, "Acme Ltd", 0.8f))),
        )
        val proposal = proposals.single()
        assertThat(proposal.kind).isEqualTo(SuggestionKinds.CORRESPONDENT)
        assertThat(proposal.value).isEqualTo("Acme Ltd")
        assertThat(proposal.targetId).isNull()
        assertThat(proposal.validated).isFalse()
        assertThat(proposal.reason.code).isEqualTo(Reason.LETTERHEAD_CORRESPONDENT)
    }

    @Test
    fun `an IBAN printed in the issuer's block names the correspondent it is held by, validated at the auto threshold`() = runTest {
        val acme = world.correspondents.ensure("Acme Ltd", iban = "GB82WEST12345698765432")!!
        val proposals = CorrespondentSuggestions(world.correspondents).propose(
            facts(
                fields = listOf(field(MetadataField.ISSUER, "Acme Ltd", 0.8f)),
                pages = page("Acme Ltd\nPlease pay GB82 WEST 1234 5698 7654 32 by Friday"),
            ),
        )
        val proposal = proposals.single { it.kind == SuggestionKinds.CORRESPONDENT && it.reason.code == Reason.IDENTIFIER_IBAN }
        assertThat(proposal.targetId).isEqualTo(acme.id)
        assertThat(proposal.validated).isTrue()
        assertThat(proposal.confidence).isEqualTo(0.9f)
        assertThat(proposal.reason).isEqualTo(Reason(Reason.IDENTIFIER_IBAN, "GB82WEST12345698765432"))
        assertThat(proposal.evidence?.pageIndex).isEqualTo(0)
    }

    @Test
    fun `an IBAN printed in a footer, far from the issuer's name, names the correspondent but waits for a tap`() = runTest {
        val acme = world.correspondents.ensure("Acme Ltd", iban = "GB82WEST12345698765432")!!
        val lines = "Acme Ltd\n" + (1..6).joinToString("\n") { "Item $it, quantity one" } + "\nYour account GB82 WEST 1234 5698 7654 32"
        val proposals = CorrespondentSuggestions(world.correspondents).propose(
            facts(fields = listOf(field(MetadataField.ISSUER, "Acme Ltd", 0.8f)), pages = page(lines)),
        )
        val proposal = proposals.single { it.reason.code == Reason.IDENTIFIER_IBAN }
        assertThat(proposal.targetId).isEqualTo(acme.id)
        assertThat(proposal.validated).isFalse()
        assertThat(proposal.reason).isEqualTo(Reason(Reason.IDENTIFIER_IBAN, "GB82WEST12345698765432"))
    }

    @Test
    fun `an identifier on a document with no issuer read waits for a tap, because no block says whose it is`() = runTest {
        world.correspondents.ensure("Acme Ltd", iban = "GB82WEST12345698765432")
        val proposals = CorrespondentSuggestions(world.correspondents).propose(
            facts(pages = page("Please pay GB82 WEST 1234 5698 7654 32 by Friday")),
        )
        assertThat(proposals.single().validated).isFalse()
    }

    @Test
    fun `an IBAN that no correspondent holds is not proposed as one, because it names no one`() = runTest {
        world.correspondents.ensure("Acme Ltd")
        val proposals = CorrespondentSuggestions(world.correspondents).propose(
            facts(pages = page("Pay GB82 WEST 1234 5698 7654 32")),
        )
        assertThat(proposals).isEmpty()
    }

    @Test
    fun `a tax ID that a correspondent holds names it the same way an IBAN does`() = runTest {
        val acme = world.correspondents.ensure("Acme GmbH", taxId = "DE136695976")!!
        val proposals = CorrespondentSuggestions(world.correspondents).propose(
            facts(pages = page("Invoice. VAT No: DE136695976 Net 100")),
        )
        assertThat(proposals.single().targetId).isEqualTo(acme.id)
        assertThat(proposals.single().reason.code).isEqualTo(Reason.IDENTIFIER_TAX_ID)
    }

    @Test
    fun `an issuer the other documents also name is proposed as repeated, with the count`() = runTest {
        val first = world.document(listOf(ocrLine("Acme Ltd", top = 0.03f)))
        val second = world.document(listOf(ocrLine("Acme Ltd", top = 0.03f)))
        world.extracted.replace(first, listOf(field(MetadataField.ISSUER, "Acme Ltd", 0.8f)))
        world.extracted.replace(second, listOf(field(MetadataField.ISSUER, "ACME Limited", 0.8f)))
        val current = world.document(listOf(ocrLine("Acme Ltd", top = 0.03f)))
        val proposals = CorrespondentSuggestions(world.correspondents).propose(
            facts(fields = listOf(field(MetadataField.ISSUER, "Acme Ltd", 0.6f)), docId = current.value),
        )
        val proposal = proposals.single()
        assertThat(proposal.reason).isEqualTo(Reason(Reason.REPEATED_ISSUER, "2"))
        assertThat(proposal.confidence).isEqualTo(0.7f)
    }

    @Test
    fun `an issuer read on the document itself is not counted as one of the others`() = runTest {
        val current = world.document(listOf(ocrLine("Acme Ltd", top = 0.03f)))
        world.extracted.replace(current, listOf(field(MetadataField.ISSUER, "Acme Ltd", 0.8f)))
        val proposals = CorrespondentSuggestions(world.correspondents).propose(
            facts(fields = listOf(field(MetadataField.ISSUER, "Acme Ltd", 0.8f)), docId = current.value),
        )
        assertThat(proposals.single().reason.code).isEqualTo(Reason.LETTERHEAD_CORRESPONDENT)
    }

    // ------------------------------------------------------------------ learned guesses

    @Test
    fun `a label the classifier has learned is offered as a guess, marked learned and given its name`() = runTest {
        val a = listOf("invoice", "vat", "energy", "meter")
        val b = listOf("prescription", "dosage", "clinic", "doctor")
        world.classifier.learn(DocumentId("a1"), SuggestionKinds.FOLDER, "f1", a)
        world.classifier.learn(DocumentId("a2"), SuggestionKinds.FOLDER, "f1", a)
        world.classifier.learn(DocumentId("b1"), SuggestionKinds.FOLDER, "f2", b)
        world.classifier.learn(DocumentId("b2"), SuggestionKinds.FOLDER, "f2", b)
        val proposals = LearnedSuggestions(world.classifier) { _, label -> "Folder $label" }.propose(facts(tokens = a))
        val proposal = proposals.single { it.kind == SuggestionKinds.FOLDER }
        assertThat(proposal.targetId).isEqualTo("f1")
        assertThat(proposal.value).isEqualTo("Folder f1")
        assertThat(proposal.learned).isTrue()
        assertThat(proposal.confidence).isAtLeast(SuggestionPolicy.LEARN_OFFER)
    }

    @Test
    fun `a kind the document already has is not guessed again`() = runTest {
        val a = listOf("invoice", "vat", "energy", "meter")
        world.classifier.learn(DocumentId("a1"), SuggestionKinds.FOLDER, "f1", a)
        world.classifier.learn(DocumentId("a2"), SuggestionKinds.FOLDER, "f1", a)
        val proposals = LearnedSuggestions(world.classifier) { _, _ -> null }.propose(
            facts(tokens = a, assigned = setOf(SuggestionKinds.FOLDER)),
        )
        assertThat(proposals.map { it.kind }).doesNotContain(SuggestionKinds.FOLDER)
    }

    @Test
    fun `a guess the classifier is only half sure of is not offered`() = runTest {
        // Two labels with the same number of words and the same counts, and a word neither has seen: the classifier is 50 % sure.
        world.classifier.learn(DocumentId("a1"), SuggestionKinds.FOLDER, "f1", listOf("alpha", "beta", "gamma", "delta"))
        world.classifier.learn(DocumentId("a2"), SuggestionKinds.FOLDER, "f1", listOf("alpha", "beta", "gamma", "delta"))
        world.classifier.learn(DocumentId("b1"), SuggestionKinds.FOLDER, "f2", listOf("one", "two", "three", "four"))
        world.classifier.learn(DocumentId("b2"), SuggestionKinds.FOLDER, "f2", listOf("one", "two", "three", "four"))
        val proposals = LearnedSuggestions(world.classifier) { _, _ -> null }.propose(facts(tokens = listOf("zebra")))
        assertThat(proposals.map { it.kind }).doesNotContain(SuggestionKinds.FOLDER)
    }

    @Test
    fun `a document with no words has nothing to guess from`() = runTest {
        world.classifier.learn(DocumentId("a1"), SuggestionKinds.FOLDER, "f1", listOf("invoice"))
        world.classifier.learn(DocumentId("a2"), SuggestionKinds.FOLDER, "f1", listOf("invoice"))
        assertThat(LearnedSuggestions(world.classifier) { _, _ -> null }.propose(facts(tokens = emptyList()))).isEmpty()
    }

    // ------------------------------------------------------------------ custom fields

    @Test
    fun `a date field named as the document's date takes the document's date, validated, at the date's own confidence`() = runTest {
        val definition = world.fields.addDef("receipt", "Invoice date", FieldKind.DATE)!!
        val proposals = CustomFieldSuggestions(world.fields).propose(
            facts(fields = listOf(field(MetadataField.DATE, "2026-03-14", 0.9f))),
        )
        val proposal = proposals.single()
        assertThat(proposal.kind).isEqualTo(SuggestionKinds.field(definition.id))
        assertThat(proposal.value).isEqualTo("2026-03-14")
        assertThat(proposal.confidence).isEqualTo(0.9f)
        assertThat(proposal.validated).isTrue()
        assertThat(proposal.reason).isEqualTo(Reason(Reason.CUSTOM_FROM_DATE, "Invoice date"))
    }

    @Test
    fun `a date field named for another date, such as an expiry, is offered the document's date for a tap and not filled`() = runTest {
        val expiry = world.fields.addDef("receipt", "Expiry date", FieldKind.DATE)!!
        val due = world.fields.addDef("receipt", "Due date", FieldKind.DATE)!!
        val proposals = CustomFieldSuggestions(world.fields).propose(
            facts(fields = listOf(field(MetadataField.DATE, "2026-03-14", 0.9f))),
        )
        assertThat(proposals.map { it.kind }).containsExactly(SuggestionKinds.field(expiry.id), SuggestionKinds.field(due.id))
        assertThat(proposals.map { it.validated }).containsExactly(false, false)
        val expiryProposal = proposals.single { it.kind == SuggestionKinds.field(expiry.id) }
        assertThat(expiryProposal.reason).isEqualTo(Reason(Reason.CUSTOM_FROM_DATE, "Expiry date"))
        assertThat(SuggestionPolicy.route(expiryProposal)).isEqualTo(Route.SUGGEST)
    }

    @Test
    fun `a text field takes the text after its label on the page, at the label's confidence`() = runTest {
        val definition = world.fields.addDef("receipt", "Policy no", FieldKind.TEXT)!!
        val proposals = CustomFieldSuggestions(world.fields).propose(facts(pages = page("Policy no. 4411-22")))
        val proposal = proposals.single()
        assertThat(proposal.kind).isEqualTo(SuggestionKinds.field(definition.id))
        assertThat(proposal.value).isEqualTo("4411-22")
        assertThat(proposal.confidence).isEqualTo(0.85f)
        assertThat(proposal.evidence?.pageId).isEqualTo("p1")
        assertThat(proposal.reason).isEqualTo(Reason(Reason.CUSTOM_LABELLED, "Policy no"))
    }

    @Test
    fun `a number field whose label has words that do not parse as a number is not filled`() = runTest {
        world.fields.addDef("receipt", "Quantity", FieldKind.NUMBER)
        val proposals = CustomFieldSuggestions(world.fields).propose(facts(pages = page("Quantity about twelve")))
        assertThat(proposals).isEmpty()
    }

    @Test
    fun `a field that already has a value is not offered again`() = runTest {
        val definition = world.fields.addDef("receipt", "Policy no", FieldKind.TEXT)!!
        val proposals = CustomFieldSuggestions(world.fields).propose(
            facts(pages = page("Policy no. 4411-22"), customValues = setOf(definition.id)),
        )
        assertThat(proposals).isEmpty()
    }

    @Test
    fun `a field of another document type is not offered for this one`() = runTest {
        world.fields.addDef("invoice", "Policy no", FieldKind.TEXT)
        val proposals = CustomFieldSuggestions(world.fields).propose(facts(pages = page("Policy no. 4411-22"), docType = "receipt"))
        assertThat(proposals).isEmpty()
    }
}
