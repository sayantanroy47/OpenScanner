// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.ReviewStatus
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnotateReviewRulesTest {
    @Test
    fun the_line_ends_show_for_the_line_and_arrow_tools_and_for_a_selected_line() {
        assertThat(showsLineEnds(AnnotateTool.LINE, null)).isTrue()
        assertThat(showsLineEnds(AnnotateTool.ARROW, null)).isTrue()
        assertThat(showsLineEnds(AnnotateTool.SELECT, AnnotationKind.LINE)).isTrue()
    }

    @Test
    fun the_line_ends_stay_hidden_for_other_tools_and_selections() {
        assertThat(showsLineEnds(AnnotateTool.RECTANGLE, null)).isFalse()
        assertThat(showsLineEnds(AnnotateTool.SELECT, AnnotationKind.RECTANGLE)).isFalse()
        assertThat(showsLineEnds(AnnotateTool.SELECT, null)).isFalse()
    }

    @Test
    fun the_dashed_choice_shows_for_every_bordered_tool() {
        val bordered = listOf(
            AnnotateTool.RECTANGLE,
            AnnotateTool.CLOUD,
            AnnotateTool.ELLIPSE,
            AnnotateTool.LINE,
            AnnotateTool.ARROW,
            AnnotateTool.INK,
            AnnotateTool.POLYLINE,
            AnnotateTool.POLYGON,
        )
        bordered.forEach { tool -> assertThat(showsDashed(tool, null)).isTrue() }
    }

    @Test
    fun the_dashed_choice_stays_hidden_for_tools_without_a_border() {
        val unbordered = listOf(
            AnnotateTool.HIGHLIGHT,
            AnnotateTool.NOTE,
            AnnotateTool.TEXT,
            AnnotateTool.STAMP,
            AnnotateTool.ERASER,
            AnnotateTool.SELECT,
        )
        unbordered.forEach { tool -> assertThat(showsDashed(tool, null)).isFalse() }
    }

    @Test
    fun a_selected_bordered_annotation_shows_the_dashed_choice_whatever_the_tool() {
        assertThat(showsDashed(AnnotateTool.SELECT, AnnotationKind.RECTANGLE)).isTrue()
        assertThat(showsDashed(AnnotateTool.SELECT, AnnotationKind.HIGHLIGHT)).isFalse()
        assertThat(showsDashed(AnnotateTool.SELECT, null)).isFalse()
    }

    @Test
    fun the_line_ends_offered_are_the_six_the_rows_show_in_order() {
        assertThat(LINE_ENDINGS).containsExactly(
            PdfLineEnding.NONE,
            PdfLineEnding.OPEN_ARROW,
            PdfLineEnding.CLOSED_ARROW,
            PdfLineEnding.CIRCLE,
            PdfLineEnding.SQUARE,
            PdfLineEnding.DIAMOND,
        ).inOrder()
    }

    @Test
    fun every_line_end_the_rows_offer_is_named_in_words_of_its_own() {
        assertThat(LINE_ENDINGS.map { lineEndLabelResource(it) }.distinct()).hasSize(LINE_ENDINGS.size)
    }

    @Test
    fun a_status_is_added_to_the_filter_when_it_is_absent_and_taken_out_when_it_is_there() {
        val accepted = toggleStatus(emptySet(), ReviewStatus.ACCEPTED)
        assertThat(accepted).containsExactly(ReviewStatus.ACCEPTED)
        val both = toggleStatus(accepted, ReviewStatus.REJECTED)
        assertThat(both).containsExactly(ReviewStatus.ACCEPTED, ReviewStatus.REJECTED)
        assertThat(toggleStatus(both, ReviewStatus.ACCEPTED)).containsExactly(ReviewStatus.REJECTED)
    }

    @Test
    fun the_status_filter_offers_every_status_and_unreviewed_comments_have_their_own_word() {
        // R07a-013: a comment nobody reviewed is a status the filter can show, named "Unreviewed" there.
        assertThat(FILTER_STATUSES).containsExactlyElementsIn(ReviewStatus.entries)
        assertThat(filterLabelResource(ReviewStatus.NONE)).isNotEqualTo(statusLabelResource(ReviewStatus.NONE))
        assertThat(filterLabelResource(ReviewStatus.ACCEPTED)).isEqualTo(statusLabelResource(ReviewStatus.ACCEPTED))
    }

    @Test
    fun every_review_status_is_named_in_words_of_its_own() {
        assertThat(ReviewStatus.entries.map { statusLabelResource(it) }.distinct()).hasSize(ReviewStatus.entries.size)
    }

    @Test
    fun every_order_is_named_in_words_of_its_own() {
        assertThat(ThreadSort.entries.map { sortLabelResource(it) }.distinct()).hasSize(ThreadSort.entries.size)
    }

    @Test
    fun every_standard_stamp_and_starter_text_is_named_in_words() {
        val names = StampCatalogue.standard + StampCatalogue.starterText
        names.forEach { name -> assertThat(stampLabelResource(name)).isNotNull() }
        assertThat(names.map { stampLabelResource(it) }.distinct()).hasSize(names.size)
    }

    @Test
    fun a_custom_stamp_text_with_no_words_of_its_own_has_no_label_and_is_shown_as_typed() {
        assertThat(stampLabelResource("Reviewed by {author}")).isNull()
    }

    @Test
    fun the_elapsed_time_reads_as_a_clock() {
        assertThat(formatElapsed(0)).isEqualTo("0:00")
        assertThat(formatElapsed(5)).isEqualTo("0:05")
        assertThat(formatElapsed(65)).isEqualTo("1:05")
        assertThat(formatElapsed(600)).isEqualTo("10:00")
    }

    @Test
    fun a_negative_elapsed_time_reads_as_none() {
        assertThat(formatElapsed(-3)).isEqualTo("0:00")
    }
}
