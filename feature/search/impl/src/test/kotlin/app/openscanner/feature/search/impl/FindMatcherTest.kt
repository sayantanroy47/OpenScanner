// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Find's action matches and its recent searches (Milestone R, N2): pure rules, tested without a screen. */
class FindMatcherTest {
    private val compress = FindCandidate(
        title = "Make a PDF smaller",
        subtitle = "Shrink a document to share it",
        words = listOf("compress", "smaller", "shrink"),
        value = "compress",
    )
    private val merge = FindCandidate(
        title = "Merge documents",
        subtitle = "Join several PDFs into one",
        words = listOf("merge", "combine"),
        value = "merge",
    )
    private val wifi = FindCandidate(
        title = "Wi-Fi sharing",
        subtitle = "Send to a computer on this network",
        words = emptyList<String>(),
        value = "wifi",
    )
    private val all = listOf(compress, merge, wifi)

    @Test
    fun a_blank_query_matches_nothing() {
        assertThat(FindMatcher.match("", all)).isEmpty()
        assertThat(FindMatcher.match("   ", all)).isEmpty()
    }

    @Test
    fun an_accent_is_ignored_and_a_vowel_sign_stays_inside_its_word() {
        val summary = FindCandidate(title = "Résumé cards", subtitle = null, words = emptyList<String>(), value = "x")

        assertThat(FindMatcher.match("resume", listOf(summary))).containsExactly(summary)
        assertThat(FindMatcher.tokens("काल")).containsExactly("काल")
    }

    @Test
    fun a_word_that_answers_to_a_tool_finds_it_even_when_its_name_does_not_say_it() {
        assertThat(FindMatcher.match("compress", all)).containsExactly(compress)
        assertThat(FindMatcher.match("smaller", all)).containsExactly(compress)
    }

    @Test
    fun every_word_typed_must_start_a_word_of_the_candidate() {
        assertThat(FindMatcher.match("make pdf", all)).containsExactly(compress)
        assertThat(FindMatcher.match("make merge", all)).isEmpty()
    }

    @Test
    fun a_prefix_of_a_word_is_enough() {
        assertThat(FindMatcher.match("mer", all)).containsExactly(merge)
        assertThat(FindMatcher.match("wi", all)).containsExactly(wifi)
    }

    @Test
    fun matches_are_case_and_punctuation_blind() {
        assertThat(FindMatcher.match("WI-FI", all)).containsExactly(wifi)
        assertThat(FindMatcher.match("  Merge  ", all)).containsExactly(merge)
    }

    @Test
    fun a_title_match_ranks_before_a_match_only_in_the_words() {
        val titled = FindCandidate(title = "Compress a scan", subtitle = null, words = emptyList<String>(), value = "t")
        val worded = FindCandidate(title = "Make smaller", subtitle = null, words = listOf("compress"), value = "w")

        val found = FindMatcher.match("compress", listOf(worded, titled))

        assertThat(found).containsExactly(titled, worded).inOrder()
    }

    @Test
    fun an_advanced_tool_ranks_after_the_everyday_tool_it_lives_in() {
        val everyday = FindCandidate(title = "Make a PDF smaller", subtitle = null, words = listOf("compress"), value = "make")
        val expert = FindCandidate(
            title = "Expert compression",
            subtitle = null,
            words = emptyList<String>(),
            value = "expert",
            advanced = true,
        )

        // "Expert compression" matches the typed word in its title, which would rank it first; the advanced flag puts it after.
        val found = FindMatcher.match("compress", listOf(expert, everyday))

        assertThat(found).containsExactly(everyday, expert).inOrder()
    }

    @Test
    fun the_number_of_matches_is_capped() {
        val many = (1..10).map { FindCandidate(title = "Scan $it", subtitle = null, words = emptyList<String>(), value = it) }

        assertThat(FindMatcher.match("scan", many, limit = 4)).hasSize(4)
        assertThat(FindMatcher.match("scan", many)).hasSize(FindMatcher.DEFAULT_LIMIT)
    }

    @Test
    fun tokens_are_lower_case_words_each_once() {
        assertThat(FindMatcher.tokens("Make a PDF, make it smaller!")).containsExactly("make", "a", "pdf", "it", "smaller").inOrder()
    }

    @Test
    fun recent_searches_put_the_newest_first_and_drop_the_older_copy() {
        val list = listOf("tenancy", "invoice")

        assertThat(RecentSearches.withQuery(list, "Invoice")).containsExactly("Invoice", "tenancy").inOrder()
        assertThat(RecentSearches.withQuery(list, "  iban  ")).containsExactly("iban", "tenancy", "invoice").inOrder()
    }

    @Test
    fun a_blank_query_is_not_a_recent_search() {
        val list = listOf("tenancy")

        assertThat(RecentSearches.withQuery(list, "   ")).containsExactly("tenancy")
    }

    @Test
    fun recent_searches_keep_only_the_newest_few() {
        var list = emptyList<String>()
        for (n in 1..10) list = RecentSearches.withQuery(list, "query $n")

        assertThat(list).hasSize(RecentSearches.LIMIT)
        assertThat(list.first()).isEqualTo("query 10")
    }

    @Test
    fun an_accent_does_not_stop_a_plain_word_finding_its_tool() {
        val candidates = listOf(FindCandidate("Résumé", null, emptyList(), "resume"))

        assertThat(FindMatcher.match("resume", candidates).map { it.value }).containsExactly("resume")
        assertThat(FindMatcher.match("RÉSUMÉ", candidates).map { it.value }).containsExactly("resume")
    }
}
