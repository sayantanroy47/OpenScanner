// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.extract.ocrLine
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The letterhead as one more correspondent signal: proposed when it looks like one held, never filed on its own, and learned when it is new. */
class CorrespondentLogoTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }

    private fun facts(letterhead: Long?) = DocumentFacts(
        documentId = DocumentId("doc-logo"),
        docType = "receipt",
        fields = emptyMap(),
        pages = emptyList(),
        text = "",
        tokens = emptyList(),
        assigned = emptySet(),
        customValues = emptySet(),
        letterheadHash = letterhead,
    )

    @Test
    fun `a letterhead like one a correspondent already holds proposes that correspondent, unvalidated, with the distance`() = runTest {
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.attachLogo(acme.id, 0L)
        val proposal = CorrespondentSuggestions(world.correspondents).propose(facts(letterhead = 0L)).single()
        assertThat(proposal.kind).isEqualTo(SuggestionKinds.CORRESPONDENT)
        assertThat(proposal.targetId).isEqualTo(acme.id)
        assertThat(proposal.reason).isEqualTo(Reason(Reason.LOGO_MATCH, "0"))
        assertThat(proposal.validated).isFalse()
        assertThat(proposal.confidence).isEqualTo(0.75f)
    }

    @Test
    fun `a letterhead farther than the threshold from every held one proposes nothing`() = runTest {
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.attachLogo(acme.id, 0L)
        assertThat(CorrespondentSuggestions(world.correspondents).propose(facts(letterhead = -1L))).isEmpty()
    }

    @Test
    fun `a document with no letterhead picture gets no logo proposal`() = runTest {
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.attachLogo(acme.id, 0L)
        assertThat(CorrespondentSuggestions(world.correspondents).propose(facts(letterhead = null))).isEmpty()
    }

    @Test
    fun `a correspondent with no letterhead held yet cannot be matched by one`() = runTest {
        world.correspondents.ensure("Acme Ltd")
        assertThat(CorrespondentSuggestions(world.correspondents).propose(facts(letterhead = 0L))).isEmpty()
    }

    @Test
    fun `a logo match waits in the inbox and never files the document on its own`() = runTest {
        val doc = world.document(listOf(ocrLine("Hello", top = 0.5f)), title = "Scan 14:03")
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.attachLogo(acme.id, 0L)
        world.stage(listOf(CorrespondentSuggestions(world.correspondents)), letterhead = { 0L }).run(doc)
        assertThat(world.correspondents.correspondentOf(doc)).isNull()
        val waiting = world.suggestions.forDocument(doc).single { it.kind == SuggestionKinds.CORRESPONDENT }
        assertThat(waiting.status).isEqualTo(SuggestionStatus.PENDING)
        assertThat(waiting.reason.code).isEqualTo(Reason.LOGO_MATCH)
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `the letterhead of a document is kept on its correspondent when that correspondent has none, so the next one is recognised`() = runTest {
        val doc = world.document(listOf(ocrLine("Hello", top = 0.5f)), title = "Scan 14:03")
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.assign(doc, acme.id)
        world.stage(emptyList(), letterhead = { 7L }).run(doc)
        assertThat(world.correspondents.withLogos().map { it.second }).containsExactly(7L)
    }

    @Test
    fun `a correspondent this run applies on the IBAN also learns the letterhead of the document`() = runTest {
        // The IBAN sits in the issuer's block, under the letterhead, so it applies on its own (A9e-017).
        val doc = world.document(
            listOf(
                ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
                ocrLine("Please pay GB82 WEST 1234 5698 7654 32 by Friday", top = 0.12f),
            ),
            title = "Scan 14:03",
        )
        val acme = world.correspondents.ensure("Acme Ltd", iban = "GB82WEST12345698765432")!!
        world.naming().run(doc)
        world.stage(listOf(CorrespondentSuggestions(world.correspondents)), letterhead = { 7L }).run(doc)
        assertThat(world.correspondents.correspondentOf(doc)).isEqualTo(acme.id)
        assertThat(world.correspondents.withLogos().map { it.second }).containsExactly(7L)
    }

    @Test
    fun `a correspondent that already has a letterhead keeps it, and a second one does not replace it`() = runTest {
        val acme = world.correspondents.ensure("Acme Ltd")!!
        world.correspondents.attachLogo(acme.id, 5L)
        world.correspondents.attachLogo(acme.id, 9L)
        assertThat(world.correspondents.withLogos().map { it.second }).containsExactly(5L)
    }
}
