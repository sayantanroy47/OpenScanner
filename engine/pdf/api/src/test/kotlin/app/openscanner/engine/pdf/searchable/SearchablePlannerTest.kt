// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.searchable

import app.openscanner.engine.pdf.text.TextLayerState
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which pages "Make searchable" reads, per mode (M3 5.2, FR-OCR-015), and how the result is written. */
class SearchablePlannerTest {
    private val states = listOf(
        TextLayerState.USABLE,
        TextLayerState.ABSENT,
        TextLayerState.GARBLED,
        TextLayerState.ABSENT,
    )

    @Test
    fun skip_reads_only_the_pages_that_have_no_text_and_keeps_the_rest_incrementally() {
        val plan = SearchablePlanner.plan(SearchableMode.SKIP_PAGES_WITH_TEXT, states)

        assertThat(plan.pages).containsExactly(1, 3).inOrder()
        assertThat(plan.keptPages(states.size)).containsExactly(0, 2).inOrder()
        assertThat(plan.strategy).isEqualTo(SearchableStrategy.INCREMENTAL)
    }

    @Test
    fun redo_also_reads_a_garbled_page_but_still_keeps_a_usable_one() {
        val plan = SearchablePlanner.plan(SearchableMode.REDO_BAD_LAYER, states)

        assertThat(plan.pages).containsExactly(1, 2, 3).inOrder()
        assertThat(plan.keptPages(states.size)).containsExactly(0)
        assertThat(plan.strategy).isEqualTo(SearchableStrategy.INCREMENTAL)
    }

    @Test
    fun force_reads_every_page_and_draws_the_document_again() {
        val plan = SearchablePlanner.plan(SearchableMode.FORCE, states)

        assertThat(plan.pages).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(plan.keptPages(states.size)).isEmpty()
        assertThat(plan.strategy).isEqualTo(SearchableStrategy.REWRITE)
    }

    @Test
    fun a_document_with_text_on_every_page_has_nothing_to_read_in_skip_mode() {
        val plan = SearchablePlanner.plan(SearchableMode.SKIP_PAGES_WITH_TEXT, List(3) { TextLayerState.USABLE })

        assertThat(plan.pages).isEmpty()
    }

    @Test
    fun an_unknown_mode_name_is_the_default_mode() {
        assertThat(SearchableMode.fromName("bogus")).isEqualTo(SearchableMode.SKIP_PAGES_WITH_TEXT)
        assertThat(SearchableMode.fromName("FORCE")).isEqualTo(SearchableMode.FORCE)
    }
}
