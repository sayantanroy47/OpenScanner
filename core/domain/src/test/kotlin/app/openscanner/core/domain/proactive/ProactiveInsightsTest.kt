// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

class ProactiveInsightsTest {
    private val a = DocumentId("doc-a")
    private val b = DocumentId("doc-b")
    private val c = DocumentId("doc-c")
    private val d = DocumentId("doc-d")
    private val e = DocumentId("doc-e")

    /** A text of [count] words, `alpha1` to `alpha<count>`, so two texts made the same way share every word. */
    private fun words(count: Int, prefix: String = "alpha") = (1..count).joinToString(" ") { "$prefix$it" }

    private fun insights(store: FakeProactiveStore, withWords: Map<String, Set<DocumentId>> = emptyMap()) =
        ProactiveInsights(store) { query -> withWords[query].orEmpty() }

    // ------------------------------------------------------------------ see also

    @Test
    fun related_documents_are_ranked_by_the_strongest_reasons_they_share() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = "invoice payment garden", issuer = "Acme")
        store.seed(b)
        store.seed(c, issuer = "acme")
        store.seed(d)
        store.seed(e, issuer = "Acme")
        store.replaceReferences(a, setOf("INV1042"))
        store.replaceReferences(b, setOf("INV1042"))
        store.replaceReferences(e, setOf("INV1042"))
        val similar = mapOf("garden invoice payment" to setOf(d))

        val ranked = insights(store, similar).relatedOf(a, issuer = "Acme", limit = 10)

        assertThat(ranked.map { it.documentId }).containsExactly(e, b, c, d).inOrder()
        assertThat(ranked.first { it.documentId == e }.reasons)
            .containsExactly(RelatedReason.SHARED_REFERENCE, RelatedReason.SAME_ISSUER)
        assertThat(ranked.first { it.documentId == e }.score).isEqualTo(5)
    }

    @Test
    fun the_document_itself_is_never_its_own_related_document() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = "invoice payment garden", issuer = "Acme")
        store.replaceReferences(a, setOf("INV1042"))
        val similar = mapOf("garden invoice payment" to setOf(a))

        val ranked = insights(store, similar).relatedOf(a, issuer = "Acme")

        assertThat(ranked).isEmpty()
    }

    @Test
    fun a_limit_keeps_only_the_best_few() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, issuer = "Acme")
        store.seed(b, issuer = "Acme")
        store.seed(c, issuer = "Acme")
        store.replaceReferences(a, setOf("X1"))
        store.replaceReferences(b, setOf("X1"))

        val ranked = insights(store).relatedOf(a, issuer = "Acme", limit = 1)

        assertThat(ranked.map { it.documentId }).containsExactly(b)
    }

    @Test
    fun no_issuer_and_no_reference_means_no_shared_reason_except_similar_words() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = "")
        store.seed(b, issuer = "Acme")

        assertThat(insights(store).relatedOf(a, issuer = null)).isEmpty()
    }

    @Test
    fun an_issuer_with_only_spaces_is_no_issuer() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a)
        store.seed(b, issuer = "   ")

        assertThat(insights(store).relatedOf(a, issuer = "   ")).isEmpty()
    }

    @Test
    fun rank_breaks_a_tie_by_id_so_the_order_is_the_same_each_time() {
        val matches = mapOf(
            DocumentId("zeta") to setOf(RelatedReason.SAME_ISSUER),
            DocumentId("alpha") to setOf(RelatedReason.SAME_ISSUER),
        )

        assertThat(RelatedRules.rank(matches).map { it.documentId.value }).containsExactly("alpha", "zeta").inOrder()
    }

    @Test
    fun each_reason_has_a_weight_and_a_shared_reference_weighs_most() {
        assertThat(RelatedRules.weight(RelatedReason.SHARED_REFERENCE)).isGreaterThan(RelatedRules.weight(RelatedReason.SAME_ISSUER))
        assertThat(RelatedRules.weight(RelatedReason.SAME_ISSUER)).isGreaterThan(RelatedRules.weight(RelatedReason.SIMILAR_WORDS))
    }

    // ------------------------------------------------------------------ duplicates

    @Test
    fun a_page_that_looks_the_same_and_reads_the_same_is_a_duplicate() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(0L))
        store.seed(b, text = words(10), hashes = listOf(0L))

        val duplicates = insights(store).duplicatesOf(a)

        assertThat(duplicates.map { it.documentId }).containsExactly(b)
        assertThat(duplicates.single().textSimilarity).isEqualTo(1f)
        assertThat(duplicates.single().hashDistance).isEqualTo(0)
    }

    @Test
    fun a_page_that_looks_the_same_but_reads_differently_is_not_a_duplicate() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(0L))
        store.seed(b, text = "lorem ipsum dolor sit amet", hashes = listOf(0L))

        assertThat(insights(store).duplicatesOf(a)).isEmpty()
    }

    @Test
    fun a_page_that_reads_the_same_but_looks_very_different_is_not_a_duplicate() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(0L))
        store.seed(b, text = words(10), hashes = listOf(0xFFFL))

        assertThat(insights(store).duplicatesOf(a)).isEmpty()
    }

    @Test
    fun the_picture_and_the_text_rules_are_applied_together_as_the_spec_states() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(0L))
        // Four bits off and most of the words shared: a second scan of a page that was photographed a little differently.
        store.seed(b, text = words(10).substringBeforeLast(" ") + " other", hashes = listOf(0b1111L))
        // Eight bits off with identical text: the same words on a page drawn differently is a near-duplicate.
        store.seed(c, text = words(10), hashes = listOf(0xFFL))
        // Eight bits off and no words shared: looks alike, reads like another page, so not a duplicate.
        store.seed(d, text = "one two three four five six seven eight nine ten", hashes = listOf(0xFFL))

        val found = insights(store).duplicatesOf(a).map { it.documentId }

        assertThat(found).containsExactly(c, b).inOrder()
    }

    @Test
    fun a_document_with_no_fingerprint_has_no_duplicates() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10))
        store.seed(b, text = words(10), hashes = listOf(0L))

        assertThat(insights(store).duplicatesOf(a)).isEmpty()
    }

    @Test
    fun the_duplicate_rule_needs_both_the_picture_and_the_text() {
        assertThat(DuplicateRules.isDuplicate(hashDistance = 0, textSimilarity = 0.5f)).isTrue()
        assertThat(DuplicateRules.isDuplicate(hashDistance = 6, textSimilarity = 0.49f)).isFalse()
        assertThat(DuplicateRules.isDuplicate(hashDistance = 7, textSimilarity = 0.5f)).isFalse()
        assertThat(DuplicateRules.isDuplicate(hashDistance = 7, textSimilarity = 0.8f)).isTrue()
        assertThat(DuplicateRules.isDuplicate(hashDistance = 10, textSimilarity = 0.8f)).isTrue()
        assertThat(DuplicateRules.isDuplicate(hashDistance = 11, textSimilarity = 1f)).isFalse()
        assertThat(DuplicateRules.isDuplicate(hashDistance = 0, textSimilarity = 0f)).isFalse()
    }

    // ------------------------------------------------------------------ the page set

    @Test
    fun the_page_set_report_says_what_is_missing_and_which_page_is_blank() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, hashes = listOf(0L, 0L), blank = listOf(false, true))

        val report = insights(store).pageSet(a, listOf("Page 1 of 3", "", "Page 3 of 3"))

        assertThat(report.missing).containsExactly(2)
        assertThat(report.expectedTotal).isEqualTo(3)
        assertThat(report.blankPages).containsExactly(1)
        assertThat(report.hasWarnings).isTrue()
    }

    @Test
    fun a_document_with_no_fingerprints_reports_no_blank_pages() = runBlocking {
        val store = FakeProactiveStore()

        assertThat(insights(store).pageSet(a, listOf("Page 1 of 2", "Page 2 of 2")).blankPages).isEmpty()
    }

    // ------------------------------------------------------------------ link chains

    @Test
    fun a_chain_follows_links_in_either_direction_and_says_which_way_each_points() = runBlocking {
        val store = FakeProactiveStore()
        store.addLink(DocumentLink(from = a, to = b, kind = LinkKind.PAYMENT_FOR), now = 1L)
        store.addLink(DocumentLink(from = c, to = b, kind = LinkKind.WARRANTY_FOR), now = 1L)

        val chain = insights(store).chainOf(a)

        assertThat(chain.map { it.documentId }).containsExactly(a, b, c).inOrder()
        assertThat(chain.map { it.depth }).containsExactly(0, 1, 2).inOrder()
        assertThat(chain[1].kind).isEqualTo(LinkKind.PAYMENT_FOR)
        assertThat(chain[1].forward).isTrue()
        assertThat(chain[2].kind).isEqualTo(LinkKind.WARRANTY_FOR)
        assertThat(chain[2].forward).isFalse()
    }

    @Test
    fun a_chain_stops_at_its_maximum_depth() = runBlocking {
        val store = FakeProactiveStore()
        val docs = listOf(a, b, c, d, e, DocumentId("doc-f"))
        docs.zipWithNext().forEach { (from, to) ->
            store.addLink(DocumentLink(from = from, to = to, kind = LinkKind.RELATED), now = 1L)
        }

        val chain = insights(store).chainOf(a).map { it.documentId }

        assertThat(chain).contains(e)
        assertThat(chain).doesNotContain(DocumentId("doc-f"))
        assertThat(chain.size).isEqualTo(ProactiveInsights.MAX_CHAIN_DEPTH + 1)
    }

    @Test
    fun a_cycle_of_links_does_not_loop_and_each_document_appears_once() = runBlocking {
        val store = FakeProactiveStore()
        store.addLink(DocumentLink(from = a, to = b, kind = LinkKind.AMENDS), now = 1L)
        store.addLink(DocumentLink(from = b, to = a, kind = LinkKind.REPLY_TO), now = 1L)

        val chain = insights(store).chainOf(a)

        assertThat(chain.map { it.documentId }).containsExactly(a, b).inOrder()
    }

    @Test
    fun a_document_with_no_links_is_a_chain_of_one() = runBlocking {
        val chain = insights(FakeProactiveStore()).chainOf(a)

        assertThat(chain).containsExactly(ChainStep(documentId = a, depth = 0, kind = null, forward = true))
    }

    @Test
    fun the_report_gathers_the_page_set_the_duplicates_and_the_related_documents() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), issuer = "Acme", hashes = listOf(0L, 0L))
        store.seed(b, text = words(10), issuer = "Acme", hashes = listOf(0L))

        val report = insights(store).report(a, listOf("Page 1 of 2", "Page 2 of 2"), issuer = "Acme")

        assertThat(report.pageSet.missing).isEmpty()
        assertThat(report.duplicates.map { it.documentId }).containsExactly(b)
        assertThat(report.related.map { it.documentId }).containsExactly(b)
    }

    @Test
    fun the_words_used_to_find_similar_documents_are_the_distinctive_ones() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = "garden garden invoice invoice payment")
        var asked: String? = null
        val spy = ProactiveInsights(store) { query ->
            asked = query
            emptySet()
        }

        spy.relatedOf(a, issuer = null)

        assertThat(asked).isEqualTo("garden invoice payment")
    }

    @Test
    fun a_text_too_short_to_search_by_asks_the_index_nothing() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = "invoice")
        var asked = false
        val spy = ProactiveInsights(store) {
            asked = true
            emptySet()
        }

        spy.relatedOf(a, issuer = null)

        assertThat(asked).isFalse()
    }
}
