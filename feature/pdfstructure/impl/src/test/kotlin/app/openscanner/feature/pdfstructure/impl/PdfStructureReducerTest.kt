// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pdfstructure.impl

import app.openscanner.engine.pdf.structure.OutlineEntry
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The bookmark edits the editor applies before anything is saved, and the names the route uses for its tabs. */
class PdfStructureReducerTest {
    private val sample = listOf(
        OutlineEntry("Intro", 0, 0),
        OutlineEntry("Detail", 1, 1),
        OutlineEntry("Method", 2, 0),
    )

    @Test
    fun renaming_changes_only_the_title_of_that_bookmark() {
        val result = applyBookmarkEdit(sample, BookmarkEdit.Rename(2, "  Approach "))

        assertThat(result.map { it.title }).containsExactly("Intro", "Detail", "Approach").inOrder()
        assertThat(result.map { it.pageIndex }).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun a_blank_rename_leaves_the_list_alone() {
        assertThat(applyBookmarkEdit(sample, BookmarkEdit.Rename(0, "   "))).isEqualTo(sample)
    }

    @Test
    fun nesting_the_second_top_level_entry_puts_it_under_the_first() {
        val result = applyBookmarkEdit(sample, BookmarkEdit.Nest(2))

        assertThat(result.map { it.depth }).containsExactly(0, 1, 1).inOrder()
    }

    @Test
    fun deleting_a_bookmark_keeps_its_children_one_level_up() {
        val result = applyBookmarkEdit(sample, BookmarkEdit.Delete(0))

        assertThat(result.map { it.title }).containsExactly("Detail", "Method").inOrder()
        assertThat(result.map { it.depth }).containsExactly(0, 0).inOrder()
    }

    @Test
    fun moving_a_bookmark_past_its_sibling_swaps_their_places_with_their_subtrees() {
        val result = applyBookmarkEdit(sample, BookmarkEdit.MoveDown(0))

        assertThat(result.map { it.title }).containsExactly("Method", "Intro", "Detail").inOrder()
    }

    @Test
    fun an_edit_that_cannot_apply_returns_the_same_list() {
        assertThat(applyBookmarkEdit(sample, BookmarkEdit.MoveUp(0))).isEqualTo(sample)
        assertThat(applyBookmarkEdit(sample, BookmarkEdit.Outdent(0))).isEqualTo(sample)
    }

    @Test
    fun an_unknown_section_name_opens_the_searchable_tab() {
        assertThat(PdfStructureSection.fromName("LABELS")).isEqualTo(PdfStructureSection.LABELS)
        assertThat(PdfStructureSection.fromName("nonsense")).isEqualTo(PdfStructureSection.SEARCHABLE)
    }
}
