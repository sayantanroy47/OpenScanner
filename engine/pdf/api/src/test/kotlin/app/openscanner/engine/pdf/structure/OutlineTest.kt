// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.structure

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The bookmark editor's list operations and the links a writer needs (M3 5.2, FR-PDF-022), and auto bookmarks (FR-AI-017). */
class OutlineTest {
    /** A small tree: A (A1, A2), B (B1 (B1a)). */
    private val sample = listOf(
        OutlineEntry("A", 0, 0),
        OutlineEntry("A1", 1, 1),
        OutlineEntry("A2", 2, 1),
        OutlineEntry("B", 3, 0),
        OutlineEntry("B1", 4, 1),
        OutlineEntry("B1a", 5, 2),
    )

    private fun titles(entries: List<OutlineEntry>) = entries.map { it.title }

    private fun depths(entries: List<OutlineEntry>) = entries.map { it.depth }

    @Test
    fun a_subtree_runs_to_the_next_entry_that_is_not_deeper() {
        assertThat(Outline.subtreeEnd(sample, 0)).isEqualTo(3)
        assertThat(Outline.subtreeEnd(sample, 3)).isEqualTo(6)
        assertThat(Outline.subtreeEnd(sample, 4)).isEqualTo(6)
    }

    @Test
    fun a_previous_sibling_is_the_same_depth_with_nothing_shallower_between() {
        assertThat(Outline.previousSibling(sample, 2)).isEqualTo(1)
        // B follows A at the top level; A1 and A2 sit between them but are deeper, so they do not stop the search.
        assertThat(Outline.previousSibling(sample, 3)).isEqualTo(0)
        assertThat(Outline.previousSibling(sample, 1)).isNull()
        assertThat(Outline.previousSibling(sample, 5)).isNull()
    }

    @Test
    fun a_sibling_is_added_after_the_subtree_of_the_entry_it_follows() {
        val result = Outline.add(sample, afterIndex = 0, title = "New", pageIndex = 7)

        assertThat(titles(result)).containsExactly("A", "A1", "A2", "New", "B", "B1", "B1a").inOrder()
        assertThat(result[3]).isEqualTo(OutlineEntry("New", 7, 0))
    }

    @Test
    fun a_child_is_added_as_the_last_child_of_its_entry() {
        val result = Outline.add(sample, afterIndex = 3, title = "Kid", pageIndex = 4, asChild = true)

        assertThat(titles(result).last()).isEqualTo("Kid")
        assertThat(result.last().depth).isEqualTo(1)
    }

    @Test
    fun a_top_level_entry_is_appended_when_there_is_no_anchor() {
        val result = Outline.add(sample, afterIndex = null, title = "Tail", pageIndex = 9)

        assertThat(result.last()).isEqualTo(OutlineEntry("Tail", 9, 0))
    }

    @Test
    fun a_blank_title_is_refused_and_a_title_is_trimmed() {
        assertThat(Outline.add(sample, null, "   ", 0)).isEqualTo(sample)
        assertThat(Outline.rename(sample, 0, "   ")).isEqualTo(sample)
        assertThat(Outline.rename(sample, 0, "  Chapter   one ").first().title).isEqualTo("Chapter one")
    }

    @Test
    fun a_title_longer_than_the_viewers_limit_is_cut() {
        val long = "x".repeat(Outline.MAX_TITLE_CHARACTERS + 40)

        assertThat(Outline.cleanTitle(long)!!.length).isEqualTo(Outline.MAX_TITLE_CHARACTERS)
    }

    @Test
    fun an_add_past_the_deepest_level_is_refused() {
        var deep = listOf(OutlineEntry("0", 0, 0))
        for (level in 1..Outline.MAX_DEPTH) deep = Outline.add(deep, deep.size - 1, "$level", 0, asChild = true)
        assertThat(deep.last().depth).isEqualTo(Outline.MAX_DEPTH)

        assertThat(Outline.add(deep, deep.size - 1, "too deep", 0, asChild = true)).isEqualTo(deep)
    }

    @Test
    fun an_index_outside_the_list_changes_nothing() {
        assertThat(Outline.rename(sample, 99, "x")).isEqualTo(sample)
        assertThat(Outline.add(sample, 99, "x", 0)).isEqualTo(sample)
        assertThat(Outline.delete(sample, -1)).isEqualTo(sample)
    }

    @Test
    fun retargeting_changes_the_page_and_nothing_else() {
        val result = Outline.retarget(sample, 2, 42)

        assertThat(result[2]).isEqualTo(OutlineEntry("A2", 42, 1))
        assertThat(Outline.retarget(sample, 2, -1)).isEqualTo(sample)
    }

    @Test
    fun nesting_puts_an_entry_under_its_previous_sibling_with_its_subtree() {
        val result = Outline.nest(sample, 2)

        assertThat(depths(result)).containsExactly(0, 1, 2, 0, 1, 2).inOrder()
    }

    @Test
    fun the_first_entry_of_a_level_cannot_be_nested() {
        // A is the first top-level entry and A1 the first child of A: neither has a previous sibling to nest under.
        assertThat(Outline.nest(sample, 0)).isEqualTo(sample)
        assertThat(Outline.nest(sample, 1)).isEqualTo(sample)
    }

    @Test
    fun outdenting_lifts_an_entry_and_its_children_and_refuses_at_the_top() {
        val result = Outline.outdent(sample, 4)

        assertThat(depths(result)).containsExactly(0, 1, 1, 0, 0, 1).inOrder()
        assertThat(Outline.outdent(sample, 0)).isEqualTo(sample)
    }

    @Test
    fun moving_up_takes_the_subtree_above_the_previous_sibling() {
        val result = Outline.moveUp(sample, 3)

        assertThat(titles(result)).containsExactly("B", "B1", "B1a", "A", "A1", "A2").inOrder()
        assertThat(Outline.moveUp(sample, 0)).isEqualTo(sample)
    }

    @Test
    fun moving_down_takes_the_subtree_below_the_next_sibling() {
        val result = Outline.moveDown(sample, 0)

        assertThat(titles(result)).containsExactly("B", "B1", "B1a", "A", "A1", "A2").inOrder()
        assertThat(Outline.moveDown(sample, 3)).isEqualTo(sample)
    }

    @Test
    fun deleting_an_entry_keeps_its_children_one_level_up() {
        val result = Outline.delete(sample, 0, keepChildren = true)

        assertThat(titles(result)).containsExactly("A1", "A2", "B", "B1", "B1a").inOrder()
        assertThat(depths(result)).containsExactly(0, 0, 0, 1, 2).inOrder()
    }

    @Test
    fun deleting_without_keeping_children_removes_the_whole_subtree() {
        val result = Outline.delete(sample, 0, keepChildren = false)

        assertThat(titles(result)).containsExactly("B", "B1", "B1a").inOrder()
    }

    @Test
    fun normalising_repairs_depths_and_drops_blank_titles() {
        val broken = listOf(
            OutlineEntry("X", 0, 2),
            OutlineEntry("Y", 1, 0),
            OutlineEntry("Z", 2, 5),
            OutlineEntry("  ", 3, 0),
        )

        val repaired = Outline.normalise(broken)

        assertThat(titles(repaired)).containsExactly("X", "Y", "Z").inOrder()
        assertThat(depths(repaired)).containsExactly(0, 0, 1).inOrder()
    }

    @Test
    fun links_give_parents_siblings_children_and_counts_for_the_writer() {
        val links = OutlineLinks.of(sample)

        assertThat(links.parent.toList()).containsExactly(-1, 0, 0, -1, 3, 4).inOrder()
        assertThat(links.previous.toList()).containsExactly(-1, -1, 1, 0, -1, -1).inOrder()
        assertThat(links.next.toList()).containsExactly(3, 2, -1, -1, -1, -1).inOrder()
        assertThat(links.first.toList()).containsExactly(1, -1, -1, 4, 5, -1).inOrder()
        assertThat(links.last.toList()).containsExactly(2, -1, -1, 4, 5, -1).inOrder()
        assertThat(links.descendants.toList()).containsExactly(2, 0, 0, 2, 1, 0).inOrder()
        assertThat(links.topFirst).isEqualTo(0)
        assertThat(links.topLast).isEqualTo(3)
        assertThat(links.topCount).isEqualTo(6)
    }

    @Test
    fun an_empty_outline_has_no_links() {
        val links = OutlineLinks.of(emptyList())

        assertThat(links.topFirst).isEqualTo(-1)
        assertThat(links.topCount).isEqualTo(0)
    }

    @Test
    fun auto_bookmarks_nest_by_heading_level_and_drop_what_cannot_be_written() {
        val headings = listOf(
            AutoBookmarks.Heading(0, 1, "Introduction"),
            AutoBookmarks.Heading(1, 2, "Background"),
            AutoBookmarks.Heading(2, 1, "Method"),
            AutoBookmarks.Heading(99, 1, "Past the end"),
            AutoBookmarks.Heading(3, 1, "   "),
        )

        val entries = AutoBookmarks.fromHeadings(headings, pageCount = 10)

        assertThat(entries).containsExactly(
            OutlineEntry("Introduction", 0, 0),
            OutlineEntry("Background", 1, 1),
            OutlineEntry("Method", 2, 0),
        ).inOrder()
    }

    @Test
    fun a_heading_that_starts_deeper_than_the_top_is_brought_up_to_the_top() {
        val entries = AutoBookmarks.fromHeadings(listOf(AutoBookmarks.Heading(0, 3, "Deep")), pageCount = 10)

        assertThat(entries.single().depth).isEqualTo(0)
    }

    @Test
    fun a_short_document_gets_no_generated_outline() {
        assertThat(AutoBookmarks.eligible(AutoBookmarks.MIN_PAGES - 1)).isFalse()
        assertThat(AutoBookmarks.fromHeadings(listOf(AutoBookmarks.Heading(0, 1, "Only")), pageCount = 3)).isEmpty()
    }

    @Test
    fun a_generated_outline_stops_at_its_entry_limit() {
        val headings = List(AutoBookmarks.MAX_ENTRIES + 25) { AutoBookmarks.Heading(it % 10, 1, "H$it") }

        assertThat(AutoBookmarks.fromHeadings(headings, pageCount = 10)).hasSize(AutoBookmarks.MAX_ENTRIES)
    }

    @Test
    fun a_long_title_is_never_cut_through_the_middle_of_an_emoji() {
        val title = "a".repeat(Outline.MAX_TITLE_CHARACTERS - 1) + "📄 rest"
        val cleaned = Outline.cleanTitle(title)!!

        assertThat(cleaned).isEqualTo("a".repeat(Outline.MAX_TITLE_CHARACTERS - 1))
        assertThat(Character.isHighSurrogate(cleaned.last())).isFalse()
    }
}
