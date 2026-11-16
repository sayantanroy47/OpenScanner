// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.extract.ocrLine
import app.openscanner.core.domain.learn.LabelledExample
import app.openscanner.core.domain.learn.NaiveBayes
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The picker's data: the learned alternatives to a folder, tag or type suggestion, the full list, and what accepting one teaches. */
class SuggestionPickerTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }

    private val energy = listOf("invoice", "meter", "kilowatt", "reading", "supplier")
    private val tax = listOf("invoice", "vat", "return", "allowance", "income")
    private val medical = listOf("prescription", "dosage", "clinic", "doctor")
    private val insurance = listOf("policy", "premium", "cover", "claim")

    /** Four folders, each with two filings of its own words. Returns the folder ids in the order they were made. */
    private suspend fun learnFolders(): List<String> {
        val names = listOf("Utilities", "Tax", "Medical", "Insurance")
        val words = listOf(energy, tax, medical, insurance)
        val ids = names.map { world.folders.create(it, parent = null).getOrThrow().id.value }
        ids.forEachIndexed { index, id ->
            repeat(2) { n -> world.classifier.learn(DocumentId("filed-$index-$n"), SuggestionKinds.FOLDER, id, words[index]) }
        }
        return ids
    }

    /** A document whose text is [text], and a pending folder suggestion for it proposing [folderId]. Returns (document, suggestion id). */
    private suspend fun folderSuggestion(text: String, folderId: String): Pair<DocumentId, String> {
        val doc = world.document(listOf(ocrLine(text, top = 0.5f)), title = "Scan 14:03")
        val proposal = Proposal(
            kind = SuggestionKinds.FOLDER,
            value = "Utilities",
            confidence = 0.7f,
            reason = Reason(Reason.LEARNED_LABEL, "Utilities"),
            targetId = folderId,
            learned = true,
        )
        val row = world.suggestions.pendingFrom(doc, proposal)
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(row))
        return doc to row.id
    }

    // ------------------------------------------------------------------ the ranking

    @Test
    fun `the classifier ranks every label, the best first, and the probabilities add up to one`() {
        val model = NaiveBayes.train(
            listOf(
                LabelledExample("A", listOf("alpha", "shared")),
                LabelledExample("A", listOf("alpha", "shared")),
                LabelledExample("B", listOf("beta", "shared")),
                LabelledExample("B", listOf("beta", "shared")),
                LabelledExample("C", listOf("gamma", "shared")),
                LabelledExample("C", listOf("gamma", "shared")),
            ),
        )
        val ranked = model.rank(listOf("alpha"), limit = 10)
        assertThat(ranked.map { it.label }).containsExactly("A", "B", "C").inOrder()
        assertThat(ranked.sumOf { it.probability.toDouble() }).isWithin(1e-4).of(1.0)
    }

    @Test
    fun `a limit of zero ranks nothing, and a model with no labels ranks nothing`() {
        assertThat(NaiveBayes.train(emptyList()).rank(listOf("x"), limit = 3)).isEmpty()
        val model = NaiveBayes.train(listOf(LabelledExample("A", listOf("x")), LabelledExample("A", listOf("x"))))
        assertThat(model.rank(listOf("x"), limit = 0)).isEmpty()
    }

    // ------------------------------------------------------------------ the alternatives

    @Test
    fun `the alternatives are the next most probable learned folders, and never the one proposed`() = runTest {
        val ids = learnFolders()
        val (_, suggestion) = folderSuggestion("Invoice meter kilowatt reading", folderId = ids[0])
        val alternatives = world.actions.alternatives(suggestion)
        assertThat(alternatives).hasSize(3)
        assertThat(alternatives.map { it.targetId }).doesNotContain(ids[0])
        // "invoice" was filed under Tax as well as Utilities, so Tax is the next most likely label.
        assertThat(alternatives.first().targetId).isEqualTo(ids[1])
        assertThat(alternatives.first().label).isEqualTo("Tax")
    }

    @Test
    fun `no alternatives are offered for a kind the picker does not cover, such as a name`() = runTest {
        val (doc, _) = folderSuggestion("Invoice meter kilowatt reading", folderId = "x")
        val name = world.suggestions.pendingFrom(
            doc,
            Proposal(SuggestionKinds.NAME, "2026-03-14 Acme", 0.6f, Reason(Reason.NAME_FROM_TEXT, "")),
        )
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(name))
        assertThat(world.actions.alternatives(name.id)).isEmpty()
    }

    @Test
    fun `there are no alternatives while the classifier has learned nothing`() = runTest {
        val (_, suggestion) = folderSuggestion("Invoice meter kilowatt reading", folderId = "f-x")
        assertThat(world.actions.alternatives(suggestion)).isEmpty()
    }

    // ------------------------------------------------------------------ the full list

    @Test
    fun `choose another lists every folder and every tag by name, and every type but unknown`() = runTest {
        learnFolders()
        world.tags.create("Tax")
        assertThat(world.actions.choices(SuggestionKinds.FOLDER).map { it.label })
            .containsExactly("Utilities", "Tax", "Medical", "Insurance")
        assertThat(world.actions.choices(SuggestionKinds.TAG).map { it.label }).containsExactly("Tax")
        val types = world.actions.choices(SuggestionKinds.TYPE).map { it.targetId }
        assertThat(types).contains(DocumentType.RECEIPT.id)
        assertThat(types).doesNotContain(DocumentType.UNKNOWN.id)
    }

    // ------------------------------------------------------------------ what accepting an alternative does

    @Test
    fun `accepting a chosen alternative files the document there, and teaches the learner that filing`() = runTest {
        val ids = learnFolders()
        val (doc, suggestion) = folderSuggestion("Invoice meter kilowatt reading", folderId = ids[0])
        val chosen = world.actions.alternatives(suggestion).first()
        assertThat(world.actions.accept(suggestion, editedValue = chosen.label, editedTarget = chosen.targetId).isSuccess).isTrue()

        assertThat(world.documents.document(doc)?.folder).isEqualTo(FolderId(ids[1]))
        val taught = world.suggestStore.examplesNow.filter { it.documentId == doc.value && it.labelKind == SuggestionKinds.FOLDER }
        assertThat(taught.map { it.label }).containsExactly(ids[1])
        assertThat(world.suggestions.get(suggestion)?.status).isEqualTo(SuggestionStatus.ACCEPTED)
    }

    @Test
    fun `accepting a chosen type sets the document type from its id`() = runTest {
        val doc = world.document(listOf(ocrLine("Invoice meter kilowatt reading", top = 0.5f)), title = "Scan 14:03")
        val row = world.suggestions.pendingFrom(
            doc,
            Proposal(SuggestionKinds.TYPE, "receipt", 0.7f, Reason(Reason.LEARNED_LABEL, "receipt"), learned = true),
        )
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(row))
        val chosen = world.actions.choices(SuggestionKinds.TYPE).first { it.targetId == DocumentType.DOCUMENT.id }
        assertThat(world.actions.accept(row.id, editedValue = chosen.targetId, editedTarget = null).isSuccess).isTrue()
        assertThat(world.documents.document(doc)?.docType).isEqualTo(DocumentType.DOCUMENT)
    }
}
