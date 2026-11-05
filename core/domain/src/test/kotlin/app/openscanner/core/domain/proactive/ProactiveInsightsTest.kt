// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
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
        ProactiveInsights(store, TestDispatchers(eager = true)) { query -> withWords[query].orEmpty() }

    // Four page hashes whose pairwise distances are all 32 bits, so no two of them match.
    private val h1 = 0x0000000000000000L
    private val h2 = 0x00000000FFFFFFFFL
    private val h3 = -0x100000000L
    private val h4 = 0x0F0F0F0F0F0F0F0FL

    // Three hashes that are 32 bits from each of h1 to h4 and from each other.
    private val x1 = 0x3333333333333333L
    private val x2 = 0x5555555555555555L
    private val x3 = -0x5555555555555556L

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
    fun a_limit_keeps_only_the_best_few(): Unit = runBlocking {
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

    // ------------------------------------------------------------------ duplicates, page by page

    @Test
    fun two_documents_whose_pages_match_in_order_and_read_the_same_are_duplicates() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(h1, h2))
        store.seed(b, text = words(10), hashes = listOf(h1, h2))

        val duplicates = insights(store).duplicatesOf(a)

        assertThat(duplicates.map { it.documentId }).containsExactly(b)
        assertThat(duplicates.single().matchedPages).isEqualTo(2)
        assertThat(duplicates.single().comparedPages).isEqualTo(2)
        assertThat(duplicates.single().textSimilarity).isEqualTo(1f)
    }

    @Test
    fun a_duplicate_is_not_listed_again_as_see_also() = runBlocking<Unit> {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), issuer = "Acme", hashes = listOf(h1, h2))
        store.seed(b, text = words(10), issuer = "Acme", hashes = listOf(h1, h2))
        store.seed(c, issuer = "Acme")

        val report = insights(store).report(a, pageTexts = listOf("", ""), issuer = "Acme")

        assertThat(report.duplicates.map { it.documentId }).containsExactly(b)
        assertThat(report.related.map { it.documentId }).containsExactly(c)
    }

    @Test
    fun a_copy_with_its_pages_in_another_order_is_still_a_duplicate() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(h1, h2, h3))
        store.seed(b, text = words(10), hashes = listOf(h3, h1, h2))

        val duplicates = insights(store).duplicatesOf(a)

        assertThat(duplicates.map { it.documentId }).containsExactly(b)
        assertThat(duplicates.single().matchedPages).isEqualTo(3)
    }

    @Test
    fun a_partly_rescanned_copy_with_most_of_its_pages_matching_is_a_duplicate() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(h1, h2, h3, h4))
        // Three of four pages match; the fourth was rescanned and no longer looks like its original.
        store.seed(b, text = words(10), hashes = listOf(h1, h2, h3, x1))

        val duplicates = insights(store).duplicatesOf(a)

        assertThat(duplicates.map { it.documentId }).containsExactly(b)
        assertThat(duplicates.single().matchedPages).isEqualTo(3)
        assertThat(duplicates.single().comparedPages).isEqualTo(4)
    }

    @Test
    fun a_document_that_shares_only_a_few_pages_with_another_is_not_a_duplicate() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(h1, h2, h3, h4))
        store.seed(b, text = words(10), hashes = listOf(h1, x1, x2, x3))

        assertThat(insights(store).duplicatesOf(a)).isEmpty()
    }

    @Test
    fun pages_that_match_but_read_differently_are_not_a_duplicate() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(h1, h2))
        store.seed(b, text = "lorem ipsum dolor sit amet", hashes = listOf(h1, h2))

        assertThat(insights(store).duplicatesOf(a)).isEmpty()
    }

    @Test
    fun two_pages_of_a_longer_document_are_not_enough_to_make_it_a_duplicate() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(h1, h2))
        store.seed(b, text = words(10), hashes = listOf(h1, h2, x1, x2))

        assertThat(insights(store).duplicatesOf(a)).isEmpty()
    }

    @Test
    fun blank_pages_are_left_out_so_documents_with_blank_pages_do_not_match_by_accident() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(h1, h2), blank = listOf(true, true))
        store.seed(b, text = words(10), hashes = listOf(h1, h2), blank = listOf(true, true))

        assertThat(insights(store).duplicatesOf(a)).isEmpty()
    }

    @Test
    fun a_document_with_no_fingerprints_has_no_duplicates() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10))
        store.seed(b, text = words(10), hashes = listOf(h1))

        assertThat(insights(store).duplicatesOf(a)).isEmpty()
    }

    @Test
    fun duplicates_are_ranked_by_how_many_pages_match_then_by_text() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), hashes = listOf(h1, h2, h3, h4))
        store.seed(b, text = words(10), hashes = listOf(h1, h2, h3, x1))
        store.seed(c, text = words(10), hashes = listOf(h1, h2, h3, h4))

        val found = insights(store).duplicatesOf(a).map { it.documentId }

        assertThat(found).containsExactly(c, b).inOrder()
    }

    @Test
    fun the_duplicate_rule_needs_most_of_the_pages_and_most_of_the_text() {
        assertThat(DuplicateRules.isDuplicate(matchedFraction = 0.6f, textSimilarity = 0.5f)).isTrue()
        assertThat(DuplicateRules.isDuplicate(matchedFraction = 0.59f, textSimilarity = 0.9f)).isFalse()
        assertThat(DuplicateRules.isDuplicate(matchedFraction = 1f, textSimilarity = 0.49f)).isFalse()
        assertThat(DuplicateRules.isDuplicate(matchedFraction = 1f, textSimilarity = 1f)).isTrue()
    }

    @Test
    fun a_page_matches_another_when_their_hashes_differ_by_no_more_than_six_bits() {
        assertThat(DuplicateRules.matchedPages(listOf(0L), listOf(0b111111L))).isEqualTo(1)
        assertThat(DuplicateRules.matchedPages(listOf(0L), listOf(0b1111111L))).isEqualTo(0)
    }

    @Test
    fun the_compared_pages_are_the_larger_of_the_two_counts() {
        assertThat(DuplicateRules.comparedPages(listOf(1L, 2L), listOf(1L, 2L, 3L, 4L))).isEqualTo(4)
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
    fun a_document_with_no_links_is_a_chain_of_one(): Unit = runBlocking {
        val chain = insights(FakeProactiveStore()).chainOf(a)

        assertThat(chain).containsExactly(ChainStep(documentId = a, depth = 0, kind = null, forward = true))
    }

    @Test
    fun the_report_gathers_the_page_set_the_duplicates_and_the_related_documents(): Unit = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = words(10), issuer = "Acme", hashes = listOf(h1, h2))
        store.seed(b, text = words(10), issuer = "Acme", hashes = listOf(h1, h2))

        val report = insights(store).report(a, listOf("Page 1 of 2", "Page 2 of 2"), issuer = "Acme")

        assertThat(report.pageSet.missing).isEmpty()
        assertThat(report.duplicates.map { it.documentId }).containsExactly(b)
        // A duplicate is shown once, as a duplicate: it is not listed again under "See also" (a_duplicate_is_not_listed_again_as_see_also).
        assertThat(report.related.map { it.documentId }).isEmpty()
    }

    @Test
    fun the_words_used_to_find_similar_documents_are_the_distinctive_ones() = runBlocking {
        val store = FakeProactiveStore()
        store.seed(a, text = "garden garden invoice invoice payment")
        var asked: String? = null
        val spy = ProactiveInsights(store, TestDispatchers(eager = true)) { query ->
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
        val spy = ProactiveInsights(store, TestDispatchers(eager = true)) {
            asked = true
            emptySet()
        }

        spy.relatedOf(a, issuer = null)

        assertThat(asked).isFalse()
    }
}
