// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnotateSummaryTest {
    private val labels = SummaryLabels(
        page = { "Page $it" },
        status = { it.name.lowercase() },
        replies = { "$it replies" },
        untitled = "(no text)",
    )

    private fun note(
        id: Int,
        page: Int,
        author: String,
        text: String,
        status: ReviewStatus = ReviewStatus.NONE,
        inReplyTo: Int = 0,
    ) = PdfAnnotation(
        id = id,
        page = page,
        kind = AnnotationKind.NOTE,
        rect = PdfRect(0f, 0f, 1f, 1f),
        contents = text,
        author = author,
        status = status,
        inReplyTo = inReplyTo,
    )

    @Test
    fun a_thread_is_one_line_with_its_page_reviewer_comment_status_and_reply_count() {
        val threads = CommentThreads.build(listOf(note(1, 0, "Ada", "Check the date", ReviewStatus.ACCEPTED)))
        assertThat(CommentSummary.text("Lease", threads, labels))
            .isEqualTo("Lease\nPage 1 - Ada: Check the date (accepted, 0 replies)\n")
    }

    @Test
    fun replies_are_indented_under_their_thread_with_the_replier_named() {
        val threads = CommentThreads.build(listOf(note(1, 0, "Ada", "Check"), note(2, 0, "Ben", "Done", inReplyTo = 1)))
        assertThat(CommentSummary.text("Lease", threads, labels))
            .isEqualTo("Lease\nPage 1 - Ada: Check (none, 1 replies)\n  Ben: Done\n")
    }

    @Test
    fun an_empty_comment_and_no_reviewer_use_the_untitled_text_and_no_dash() {
        val threads = CommentThreads.build(listOf(note(1, 2, "", "")))
        assertThat(CommentSummary.text("Lease", threads, labels))
            .isEqualTo("Lease\nPage 3: (no text) (none, 0 replies)\n")
    }

    @Test
    fun a_reply_with_no_replier_is_indented_without_a_name() {
        val threads = CommentThreads.build(listOf(note(1, 0, "Ada", "Check"), note(2, 0, "", "Noted", inReplyTo = 1)))
        assertThat(CommentSummary.text("Lease", threads, labels)).contains("\n  Noted\n")
    }

    @Test
    fun no_threads_gives_only_the_title() {
        assertThat(CommentSummary.text("Lease", emptyList(), labels)).isEqualTo("Lease\n")
    }

    @Test
    fun the_threads_are_written_in_the_order_given() {
        val threads = CommentThreads.build(listOf(note(1, 4, "Ada", "Later"), note(2, 0, "Ben", "First")))
        val text = CommentSummary.text("Lease", CommentThreads.sort(threads, ThreadSort.PAGE), labels)
        assertThat(text.indexOf("First")).isLessThan(text.indexOf("Later"))
    }
}
