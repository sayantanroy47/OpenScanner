// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.domain.extract.ocrLine
import app.openscanner.core.domain.naming.NamingPolicy
import app.openscanner.core.domain.naming.NamingTemplate
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The naming stage's share of the suggestion layer (M6 6.1-01, 6.1-02): a name below the threshold waits, an automatic one is recorded. */
class DocumentNamingSuggestionTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }

    /** A date with no label, read at 0.6: below the threshold, so a name built from it waits for a tap. */
    private val unlabelled = listOf(
        ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
        ocrLine("14/03/2026", top = 0.5f, height = 0.025f),
    )

    /** A labelled date, read at 0.9, and a letterhead sender at 0.8: both at the threshold, so the name applies on its own. */
    private val labelled = listOf(
        ocrLine("Acme Ltd", top = 0.03f, height = 0.045f),
        ocrLine("Invoice date: 14/03/2026", top = 0.16f, height = 0.025f),
    )

    @Test
    fun `a name that a less certain value changes waits in the inbox, and the title stays as it was`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        val renamed = world.naming(NamingPolicy(template = "{date:yyyy-MM-dd} {issuer}")).run(doc)
        assertThat(renamed).isFalse()
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
        val name = world.suggestions.forDocument(doc).single { it.kind == SuggestionKinds.NAME }
        assertThat(name.value).isEqualTo("2026-03-14 Acme Ltd")
        assertThat(name.confidence).isWithin(1e-6f).of(0.6f)
        assertThat(world.suggestions.observeHistory().first()).isEmpty()
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `a name built only from values at the threshold is applied, and its change is in the history with the title it replaced`() = runTest {
        val doc = world.document(labelled, title = "Scan 14:03")
        assertThat(world.naming(NamingPolicy(template = "{date:yyyy-MM-dd} {issuer}")).run(doc)).isTrue()
        assertThat(world.documents.document(doc)?.title).isEqualTo("2026-03-14 Acme Ltd")
        val change = world.suggestions.observeHistory().first().single()
        assertThat(change.kind).isEqualTo(SuggestionKinds.NAME)
        assertThat(change.source).isEqualTo(ChangeSource.AUTO)
        assertThat(change.oldValue).isEqualTo("Scan 14:03")
        assertThat(change.newValue).isEqualTo("2026-03-14 Acme Ltd")
        assertThat(world.suggestions.forDocument(doc).none { it.kind == SuggestionKinds.NAME }).isTrue()
    }

    @Test
    fun `a name that is applied and then undone stays undone when the document is read again`() = runTest {
        val doc = world.document(labelled, title = "Scan 14:03")
        world.naming(NamingPolicy(template = "{date:yyyy-MM-dd} {issuer}")).run(doc)
        val changeId = world.suggestions.observeHistory().first().single().id
        assertThat(world.actions.undo(changeId).isSuccess).isTrue()
        // The title is locked by the undo, so the naming stage does not write the name back.
        assertThat(world.naming(NamingPolicy(template = "{date:yyyy-MM-dd} {issuer}")).run(doc)).isFalse()
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
    }

    @Test
    fun `with naming turned off the name's suggestion is taken away, and the title is left alone`() = runTest {
        val doc = world.document(unlabelled, title = "Scan 14:03")
        world.naming(NamingPolicy(template = "{date:yyyy-MM-dd} {issuer}")).run(doc)
        assertThat(world.suggestions.forDocument(doc).any { it.kind == SuggestionKinds.NAME }).isTrue()
        world.naming(NamingPolicy(enabled = false)).run(doc)
        assertThat(world.suggestions.forDocument(doc).any { it.kind == SuggestionKinds.NAME && it.status == SuggestionStatus.PENDING })
            .isFalse()
        assertThat(world.documents.document(doc)?.title).isEqualTo("Scan 14:03")
    }

    @Test
    fun `a title the person chose is never proposed over`() = runTest {
        val doc = world.document(unlabelled, title = "Lease for the flat")
        world.documents.rename(doc, "Lease for the flat")
        assertThat(world.naming(NamingPolicy(template = "{date:yyyy-MM-dd} {issuer}")).run(doc)).isFalse()
        assertThat(world.suggestions.forDocument(doc).none { it.kind == SuggestionKinds.NAME }).isTrue()
    }

    @Test
    fun `the default template is used when the person has not chosen one`() = runTest {
        val doc = world.document(labelled, title = "Scan 14:03")
        assertThat(world.naming(NamingPolicy()).run(doc)).isTrue()
        assertThat(world.documents.document(doc)?.title).isEqualTo("2026-03-14 Acme Ltd")
        assertThat(NamingTemplate.DEFAULT).isEqualTo("{date:yyyy-MM-dd} {issuer|title|firstline}")
    }
}
