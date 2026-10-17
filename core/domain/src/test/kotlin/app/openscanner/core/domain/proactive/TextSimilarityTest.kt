// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TextSimilarityTest {
    @Test
    fun tokens_are_lower_case_words_of_three_or_more_characters() {
        assertThat(TextSimilarity.tokens("The Invoice is 42 EUR")).containsExactly("the", "invoice", "eur")
    }

    @Test
    fun a_text_with_accents_keeps_its_letters() {
        assertThat(TextSimilarity.tokens("Rechnung für Café")).containsExactly("rechnung", "für", "café")
    }

    @Test
    fun the_same_text_is_completely_alike() {
        val words = TextSimilarity.tokens("invoice total payment due")

        assertThat(TextSimilarity.jaccard(words, words)).isEqualTo(1f)
    }

    @Test
    fun texts_with_no_words_in_common_are_not_alike() {
        assertThat(TextSimilarity.jaccard(setOf("alpha"), setOf("bravo"))).isEqualTo(0f)
    }

    @Test
    fun the_share_is_shared_words_over_all_the_words_of_both() {
        // {alpha, bravo, charlie} against {bravo, charlie, delta}: two shared, four in all.
        assertThat(TextSimilarity.jaccard(setOf("alpha", "bravo", "charlie"), setOf("bravo", "charlie", "delta")))
            .isEqualTo(0.5f)
    }

    @Test
    fun an_empty_text_is_not_alike_to_anything_even_itself() {
        assertThat(TextSimilarity.jaccard(emptySet(), setOf("alpha"))).isEqualTo(0f)
        assertThat(TextSimilarity.jaccard(emptySet(), emptySet())).isEqualTo(0f)
    }

    @Test
    fun word_order_does_not_change_the_similarity() {
        val a = TextSimilarity.tokens("payment due on the first")
        val b = TextSimilarity.tokens("first the on due payment")

        assertThat(TextSimilarity.jaccard(a, b)).isEqualTo(1f)
    }

    @Test
    fun distinctive_words_are_the_most_frequent_ones_that_are_not_filler() {
        val text = "invoice invoice invoice payment payment total total rent"

        // "total" is filler, "rent" is too short; "invoice" is seen most, then "payment".
        assertThat(TextSimilarity.distinctive(text, 2)).containsExactly("invoice", "payment").inOrder()
    }

    @Test
    fun distinctive_words_break_ties_alphabetically_so_the_same_text_always_gives_the_same_words() {
        val text = "garden kitchen garden kitchen"

        assertThat(TextSimilarity.distinctive(text, 1)).containsExactly("garden")
    }

    @Test
    fun distinctive_words_never_include_digits() {
        assertThat(TextSimilarity.distinctive("2026 2026 2026 invoice", 3)).containsExactly("invoice")
    }

    @Test
    fun a_text_with_only_filler_has_no_distinctive_words() {
        assertThat(TextSimilarity.distinctive("thank you for your total amount", 3)).isEmpty()
    }
}
