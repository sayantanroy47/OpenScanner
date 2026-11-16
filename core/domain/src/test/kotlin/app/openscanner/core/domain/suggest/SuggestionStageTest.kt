// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.extract.ocrLine
import app.openscanner.core.domain.fields.FieldKind
import app.openscanner.core.domain.fields.ValueSource
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

class SuggestionStageTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }

    /** A letterhead with an unlabelled date low on the page: the date is read at 0.6, the sender at 0.8. */
    private val unlabelled = listOf(
        ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
        ocrLine("14/03/2026", top = 0.5f, height = 0.025f),
    )

    private fun stage() = world.stage(
        listOf(
            ExtractionSuggestions(),
            CorrespondentSuggestions(world.correspondents),
            CustomFieldSuggestions(world.fields),
        ),
    )

    /** What the pipeline does before the stage: the naming stage reads the values and may write the name's own suggestion. */
    private suspend fun readAndName(doc: DocumentId) {
        world.naming().run(doc)
    }

    private suspend fun pendingKinds(doc: DocumentId): List<String> =
        world.suggestions.forDocument(doc).filter { it.status == SuggestionStatus.PENDING }.map { it.kind }

    // ------------------------------------------------------------------ what waits for a tap

    @Test
    fun `a low-confidence date, the sender and the name are waiting in the inbox, each under its own kind`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        readAndName(doc)
        // The stage reports the suggestions it wrote; the name is the naming stage's, so it is in the inbox but not counted here.
        val count = stage().run(doc)
        assertThat(count).isEqualTo(2)
        assertThat(pendingKinds(doc)).containsExactly(SuggestionKinds.NAME, SuggestionKinds.DATE, SuggestionKinds.CORRESPONDENT)
        // Nothing was applied: the title and the sender are as they were.
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
        assertThat(world.correspondents.correspondentOf(doc)).isNull()
    }

    @Test
    fun `each waiting suggestion carries its evidence, so the inbox can crop the page to it`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        readAndName(doc)
        stage().run(doc)
        val date = world.suggestions.forDocument(doc).single { it.kind == SuggestionKinds.DATE }
        assertThat(date.evidence).isNotNull()
        assertThat(date.evidence?.pageIndex).isEqualTo(0)
        assertThat(date.reason.code).isEqualTo(Reason.DATE_UNLABELLED)
        assertThat(date.reason.detail).isEqualTo("14/03/2026")
    }

    @Test
    fun `running the stage again leaves the same suggestions with the same ids`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        readAndName(doc)
        stage().run(doc)
        val first = world.suggestions.forDocument(doc).map { it.id }.toSet()
        stage().run(doc)
        val second = world.suggestions.forDocument(doc).map { it.id }.toSet()
        assertThat(second).isEqualTo(first)
    }

    @Test
    fun `a rejected suggestion does not come back on the next run`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        readAndName(doc)
        stage().run(doc)
        val date = world.suggestions.forDocument(doc).single { it.kind == SuggestionKinds.DATE }
        world.actions.reject(date.id)
        stage().run(doc)
        assertThat(pendingKinds(doc)).doesNotContain(SuggestionKinds.DATE)
        assertThat(world.suggestions.get(date.id)?.status).isEqualTo(SuggestionStatus.REJECTED)
    }

    @Test
    fun `the stage does not delete the name's suggestion, which the naming stage owns`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        readAndName(doc)
        assertThat(pendingKinds(doc)).contains(SuggestionKinds.NAME)
        stage().run(doc)
        assertThat(pendingKinds(doc)).contains(SuggestionKinds.NAME)
    }

    @Test
    fun `a suggestion the text no longer supports goes away on the next run`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        readAndName(doc)
        stage().run(doc)
        assertThat(pendingKinds(doc)).contains(SuggestionKinds.DATE)
        // The text is read again and the date is gone from it: the pending date must not stay in the inbox.
        world.extracted.replace(doc, emptyList())
        stage().run(doc)
        assertThat(pendingKinds(doc)).doesNotContain(SuggestionKinds.DATE)
    }

    @Test
    fun `a correspondent the document already has is not suggested again`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.assign(doc, acme.id)
        readAndName(doc)
        stage().run(doc)
        assertThat(pendingKinds(doc)).doesNotContain(SuggestionKinds.CORRESPONDENT)
    }

    // ------------------------------------------------------------------ what applies on its own

    @Test
    fun `an IBAN in the issuer's block assigns the correspondent it is held by on its own, and records it`() = runTest {
        // The letterhead names the issuer and the bank line sits under it, as a payment block does (A9e-017: the issuer's own block).
        val doc = world.document(
            listOf(
                ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
                ocrLine("Please pay GB82 WEST 1234 5698 7654 32 by Friday", top = 0.12f),
            ),
            title = "Scan 14:03",
        )
        val acme = world.correspondents.ensure("Acme Ltd", iban = "GB82WEST12345698765432")!!
        readAndName(doc)
        stage().run(doc)
        assertThat(world.correspondents.correspondentOf(doc)).isEqualTo(acme.id)
        assertThat(pendingKinds(doc)).doesNotContain(SuggestionKinds.CORRESPONDENT)
        val change = world.suggestions.observeHistory().first().single { it.kind == SuggestionKinds.CORRESPONDENT }
        assertThat(change.source).isEqualTo(ChangeSource.AUTO)
    }

    @Test
    fun `an IBAN in a footer that a known correspondent holds waits in the inbox, and does not file the document`() = runTest {
        // The customer's account at the foot of a letter from someone else: the held IBAN is not the issuer's, so nothing is filed on it.
        val lines = listOf(ocrLine("Acme Ltd", top = 0.03f, height = 0.045f)) +
            (1..6).map { ocrLine("Item $it, quantity one", top = 0.1f + it * 0.08f) } +
            listOf(ocrLine("Your account GB82 WEST 1234 5698 7654 32", top = 0.9f))
        val doc = world.document(lines, title = "Scan 14:03")
        val acme = world.correspondents.ensure("Acme Ltd", iban = "GB82WEST12345698765432")!!
        readAndName(doc)
        stage().run(doc)
        assertThat(world.correspondents.correspondentOf(doc)).isNull()
        val waiting = world.suggestions.forDocument(doc).single {
            it.kind == SuggestionKinds.CORRESPONDENT &&
                it.status == SuggestionStatus.PENDING
        }
        assertThat(waiting.targetId).isEqualTo(acme.id)
        assertThat(waiting.reason).isEqualTo(Reason(Reason.IDENTIFIER_IBAN, "GB82WEST12345698765432"))
    }

    @Test
    fun `an identifier the document shows is kept on its correspondent when the correspondent has none`() = runTest {
        // The bank line sits under the issuer's name, as a payment block does.
        val doc = world.document(
            listOf(
                ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
                ocrLine("Pay GB82 WEST 1234 5698 7654 32 now", top = 0.12f),
            ),
            title = "Scan 14:03",
        )
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.assign(doc, acme.id)
        readAndName(doc)
        stage().run(doc)
        assertThat(world.correspondents.findByIdentifier(iban = "GB82WEST12345698765432", taxId = null)?.id).isEqualTo(acme.id)
    }

    @Test
    fun `an account number far below the issuer's name is the customer's, and is not kept on the correspondent`() = runTest {
        val lines = listOf(ocrLine("Acme Ltd", top = 0.03f, height = 0.045f)) +
            (1..6).map { ocrLine("Item $it, quantity one", top = 0.1f + it * 0.08f) } +
            listOf(ocrLine("Your account GB82 WEST 1234 5698 7654 32", top = 0.9f))
        val doc = world.document(lines, title = "Scan 14:03")
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.assign(doc, acme.id)
        readAndName(doc)
        stage().run(doc)
        assertThat(world.correspondents.findByIdentifier(iban = "GB82WEST12345698765432", taxId = null)).isNull()
    }

    @Test
    fun `a custom field the text fills is filled on its own, as the app's, and is not offered`() = runTest {
        val doc = world.document(listOf(ocrLine("Policy no. 4411-22", top = 0.2f)), title = "Scan 14:03")
        world.documents.setDocumentType(doc, DocumentType.RECEIPT, confidence = null)
        val definition = world.fields.addDef("receipt", "Policy no", FieldKind.TEXT)!!
        readAndName(doc)
        stage().run(doc)
        val stored = world.fields.valuesOf(doc)[definition.id]
        assertThat(stored?.value).isEqualTo("4411-22")
        assertThat(stored?.source).isEqualTo(ValueSource.AUTO)
        assertThat(pendingKinds(doc)).doesNotContain(SuggestionKinds.field(definition.id))
    }

    // ------------------------------------------------------------------ what is left alone

    @Test
    fun `with on-device AI turned off by the organisation, nothing is suggested, applied or shown`() = runTest {
        // A11d-026: the managed disable_ai setting was shown as enforced while suggestions kept running.
        val doc = world.document(unlabelled, title = "Scan 14:03")
        val off = world.stage(listOf(ExtractionSuggestions(), CorrespondentSuggestions(world.correspondents)), aiAllowed = { false })
        assertThat(off.run(doc)).isEqualTo(0)
        assertThat(world.suggestions.forDocument(doc)).isEmpty()

        // Suggestions written before the policy came are hidden from the inbox, and the naming stage's writes are dropped.
        stage().run(doc)
        val store = world.suggestStore
        val gated = SuggestionRepository(store.suggestions, store.history, world.dispatchers, aiAllowed = { false })
        assertThat(gated.observePending().first()).isEmpty()
        assertThat(gated.observePendingCount().first()).isEqualTo(0)
        val before = world.suggestions.forDocument(doc)
        gated.replacePendingExcept(doc, SuggestionKinds.NAME, emptyList())
        assertThat(world.suggestions.forDocument(doc)).isEqualTo(before)
    }

    @Test
    fun `a draft is not read, and no suggestion is written for it`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03", draft = true)
        assertThat(stage().run(doc)).isEqualTo(0)
        assertThat(world.suggestions.forDocument(doc)).isEmpty()
    }

    @Test
    fun `a document with no text has nothing to suggest`() = runTest {
        val doc = world.document(emptyList(), title = "Scan 14:03")
        readAndName(doc)
        assertThat(stage().run(doc)).isEqualTo(0)
    }

    @Test
    fun `a field the metadata names is only a field here, not a document-wide value`() = runTest {
        // A regression guard: the stage never applies the document's title, which is the naming stage's decision.
        val doc = world.document(unlabelled, title = "Scan 14:03")
        readAndName(doc)
        stage().run(doc)
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
        assertThat(world.extracted.valueOf(doc, MetadataField.DATE)?.value).isEqualTo("2026-03-14")
    }
}
