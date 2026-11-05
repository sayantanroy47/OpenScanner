// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Did-you-mean (A9-D05): a misspelled word is replaced by the nearest word the index knows, and nothing else changes. */
class SpellingSuggesterTest {
    private val index = listOf("invoice", "invoices", "receipt", "passport", "lease", "electricity")

    /** The index's words within the length bounds, as the search provider reads them. */
    private suspend fun between(min: Int, max: Int): List<String> = index.filter { it.length in min..max }

    @Test
    fun `a misspelled word is replaced by the closest word the index knows`() = runTest {
        assertThat(SpellingSuggester.suggest("invoise", ::between)).isEqualTo("invoice")
        assertThat(SpellingSuggester.suggest("recepit", ::between)).isEqualTo("receipt")
    }

    @Test
    fun `a word the index knows is kept, so a query with no misspelling has no suggestion`() = runTest {
        assertThat(SpellingSuggester.suggest("invoice", ::between)).isNull()
        assertThat(SpellingSuggester.suggest("lease electricity", ::between)).isNull()
    }

    @Test
    fun `only the misspelled word changes in a longer question`() = runTest {
        assertThat(SpellingSuggester.suggest("lease invoise", ::between)).isEqualTo("lease invoice")
    }

    @Test
    fun `a word too short to be a typo is left alone, whatever the index holds`() = runTest {
        assertThat(SpellingSuggester.suggest("leas", ::between)).isNull()
    }

    @Test
    fun `a word with no close word in the index has no suggestion`() = runTest {
        assertThat(SpellingSuggester.suggest("zebrafish", ::between)).isNull()
    }

    @Test
    fun `between equally near words the alphabetically first is offered, so a query always gets the same line`() = runTest {
        val words = listOf("boxer", "boxen")
        val suggestion = SpellingSuggester.suggest("boxez") { min, max -> words.filter { it.length in min..max } }
        assertThat(suggestion).isEqualTo("boxen")
    }

    @Test
    fun `a compound or a code is not a misspelling, so it is never replaced by one of its parts`() = runTest {
        // "e-mail" is two words in the index, and neither is a typo of the whole: no suggestion for a query made of them.
        val parts = listOf("mail", "invoice")
        assertThat(SpellingSuggester.suggest("e-mail") { min, max -> parts.filter { it.length in min..max } }).isNull()
        assertThat(SpellingSuggester.suggest("invoise 2026-11") { min, max -> parts.filter { it.length in min..max } })
            .isEqualTo("invoice 2026-11")
    }

    @Test
    fun `a swap of two adjacent letters is one edit`() {
        assertThat(SpellingSuggester.distance("invoice", "invocie")).isEqualTo(1)
        assertThat(SpellingSuggester.distance("lease", "lease")).isEqualTo(0)
        assertThat(SpellingSuggester.distance("passport", "pasport")).isEqualTo(1)
    }
}
