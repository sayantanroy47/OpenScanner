// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnotateThreadsTest {
    private fun note(
        id: Int,
        page: Int = 0,
        top: Float = 0f,
        author: String = "",
        inReplyTo: Int = 0,
        status: ReviewStatus = ReviewStatus.NONE,
    ) = PdfAnnotation(
        id = id,
        page = page,
        kind = AnnotationKind.NOTE,
        rect = PdfRect(10f, top, 30f, top + 20f),
        contents = "comment $id",
        author = author,
        inReplyTo = inReplyTo,
        status = status,
    )

    @Test
    fun a_comment_with_no_replies_is_a_thread_of_one() {
        val threads = CommentThreads.build(listOf(note(1, author = "Asha")))
        assertThat(threads).hasSize(1)
        assertThat(threads.single().root.id).isEqualTo(1)
        assertThat(threads.single().replies).isEmpty()
        assertThat(threads.single().size).isEqualTo(1)
    }

    @Test
    fun replies_join_the_thread_of_the_comment_they_answer() {
        val annotations = listOf(note(1), note(2, inReplyTo = 1), note(3, inReplyTo = 1), note(4))
        val threads = CommentThreads.build(annotations)
        assertThat(threads.map { it.root.id }).containsExactly(1, 4).inOrder()
        assertThat(threads[0].replies.map { it.id }).containsExactly(2, 3).inOrder()
        assertThat(threads[0].size).isEqualTo(3)
    }

    @Test
    fun a_reply_to_a_reply_is_flattened_into_the_same_thread_in_document_order() {
        val annotations = listOf(note(1), note(2, inReplyTo = 1), note(3, inReplyTo = 2), note(4, inReplyTo = 1))
        val thread = CommentThreads.build(annotations).single()
        assertThat(thread.replies.map { it.id }).containsExactly(2, 3, 4).inOrder()
    }

    @Test
    fun a_reply_whose_parent_is_not_in_the_list_is_its_own_thread_and_is_not_lost() {
        val threads = CommentThreads.build(listOf(note(5, inReplyTo = 99)))
        assertThat(threads).hasSize(1)
        assertThat(threads.single().root.id).isEqualTo(5)
    }

    @Test
    fun a_comment_that_names_itself_is_a_root() {
        val threads = CommentThreads.build(listOf(note(7, inReplyTo = 7)))
        assertThat(threads.single().root.id).isEqualTo(7)
    }

    @Test
    fun a_cycle_of_replies_loses_no_annotation() {
        val annotations = listOf(note(1, inReplyTo = 2), note(2, inReplyTo = 1))
        val threads = CommentThreads.build(annotations)
        val ids = threads.flatMap { listOf(it.root.id) + it.replies.map { r -> r.id } }
        assertThat(ids.sorted()).containsExactly(1, 2).inOrder()
    }

    @Test
    fun an_unwritten_annotation_is_a_root_even_when_another_names_its_zero_id() {
        val fresh = note(0)
        val threads = CommentThreads.build(listOf(fresh, note(3, inReplyTo = 0)))
        assertThat(threads).hasSize(2)
    }

    @Test
    fun the_status_of_a_thread_is_the_root_status_until_a_reply_sets_one() {
        val open = CommentThreads.build(listOf(note(1, status = ReviewStatus.NONE))).single()
        assertThat(open.status).isEqualTo(ReviewStatus.NONE)
        val accepted = CommentThreads.build(
            listOf(note(1, status = ReviewStatus.REJECTED), note(2, inReplyTo = 1, status = ReviewStatus.ACCEPTED)),
        ).single()
        assertThat(accepted.status).isEqualTo(ReviewStatus.ACCEPTED)
    }

    @Test
    fun a_reply_with_no_status_does_not_change_the_thread_status() {
        val thread = CommentThreads.build(
            listOf(note(1, status = ReviewStatus.COMPLETED), note(2, inReplyTo = 1)),
        ).single()
        assertThat(thread.status).isEqualTo(ReviewStatus.COMPLETED)
    }

    @Test
    fun the_last_status_a_reply_set_wins() {
        val thread = CommentThreads.build(
            listOf(
                note(1),
                note(2, inReplyTo = 1, status = ReviewStatus.ACCEPTED),
                note(3, inReplyTo = 2, status = ReviewStatus.CANCELLED),
            ),
        ).single()
        assertThat(thread.status).isEqualTo(ReviewStatus.CANCELLED)
    }

    @Test
    fun the_filter_keeps_the_threads_with_a_status_in_the_set() {
        val threads = CommentThreads.build(
            listOf(
                note(1, status = ReviewStatus.ACCEPTED),
                note(2, status = ReviewStatus.REJECTED),
                note(3, status = ReviewStatus.NONE),
            ),
        )
        val kept = CommentThreads.filter(threads, statuses = setOf(ReviewStatus.ACCEPTED, ReviewStatus.NONE))
        assertThat(kept.map { it.root.id }).containsExactly(1, 3).inOrder()
    }

    @Test
    fun an_empty_status_filter_keeps_every_thread() {
        val threads = CommentThreads.build(listOf(note(1), note(2, status = ReviewStatus.REJECTED)))
        assertThat(CommentThreads.filter(threads)).hasSize(2)
    }

    @Test
    fun the_filter_by_author_keeps_only_that_reviewers_threads() {
        val threads = CommentThreads.build(listOf(note(1, author = "Asha"), note(2, author = "Ben"), note(3, author = "Asha")))
        val asha = CommentThreads.filter(threads, author = "Asha")
        assertThat(asha.map { it.root.id }).containsExactly(1, 3).inOrder()
        assertThat(CommentThreads.filter(threads, author = "Nobody")).isEmpty()
    }

    @Test
    fun the_filter_combines_status_and_author() {
        val threads = CommentThreads.build(
            listOf(
                note(1, author = "Asha", status = ReviewStatus.ACCEPTED),
                note(2, author = "Asha", status = ReviewStatus.REJECTED),
                note(3, author = "Ben", status = ReviewStatus.ACCEPTED),
            ),
        )
        val kept = CommentThreads.filter(threads, statuses = setOf(ReviewStatus.ACCEPTED), author = "Asha")
        assertThat(kept.map { it.root.id }).containsExactly(1)
    }

    @Test
    fun sorting_by_page_then_by_height_then_by_left_edge() {
        val threads = CommentThreads.build(
            listOf(note(1, page = 1, top = 5f), note(2, page = 0, top = 50f), note(3, page = 0, top = 10f)),
        )
        val sorted = CommentThreads.sort(threads, ThreadSort.PAGE)
        assertThat(sorted.map { it.root.id }).containsExactly(3, 2, 1).inOrder()
    }

    @Test
    fun sorting_by_author_ignores_case_and_then_orders_by_page() {
        val threads = CommentThreads.build(
            listOf(note(1, author = "ben", page = 1), note(2, author = "Asha", page = 2), note(3, author = "Ben", page = 0)),
        )
        val sorted = CommentThreads.sort(threads, ThreadSort.AUTHOR)
        assertThat(sorted.map { it.root.id }).containsExactly(2, 3, 1).inOrder()
    }

    @Test
    fun sorting_by_status_follows_the_review_order() {
        val threads = CommentThreads.build(
            listOf(
                note(1, status = ReviewStatus.COMPLETED),
                note(2, status = ReviewStatus.ACCEPTED),
                note(3, status = ReviewStatus.NONE),
            ),
        )
        val sorted = CommentThreads.sort(threads, ThreadSort.STATUS)
        assertThat(sorted.map { it.root.id }).containsExactly(3, 2, 1).inOrder()
    }

    @Test
    fun the_authors_are_listed_once_in_the_order_they_first_appear() {
        val threads = CommentThreads.build(
            listOf(note(1, author = "Asha"), note(2, author = "Ben"), note(3, author = "Asha")),
        )
        assertThat(CommentThreads.authors(threads)).containsExactly("Asha", "Ben").inOrder()
    }

    @Test
    fun a_reviewer_always_gets_the_same_colour_and_it_comes_from_the_palette() {
        val first = CommentThreads.colorOf("Asha Rao")
        assertThat(CommentThreads.colorOf("  asha rao ")).isEqualTo(first)
        assertThat(RecentStyles.DEFAULT_COLORS).contains(first)
    }

    @Test
    fun an_empty_name_gets_a_colour_from_the_palette_without_failing() {
        val colour: PdfColor = CommentThreads.colorOf("")
        assertThat(RecentStyles.DEFAULT_COLORS).contains(colour)
    }

    @Test
    fun the_thread_keeps_its_root_and_page_for_the_panel() {
        val thread = CommentThreads.build(listOf(note(1, page = 4, author = "Ben"), note(2, inReplyTo = 1, page = 4))).single()
        assertThat(thread.page).isEqualTo(4)
        assertThat(thread.author).isEqualTo("Ben")
    }
}
