// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.ReviewStatus

/**
 * A comment and every reply made to it, the replies in the order the document lists them (FR-ANN-009). [root] is the comment a
 * reviewer started; [replies] are the answers under it, however deep, flattened in document order.
 */
internal data class CommentThread(val root: PdfAnnotation, val replies: List<PdfAnnotation>) {
    /** The status the thread shows: the last status a reply set, or the root's own when no reply set one. */
    val status: ReviewStatus
        get() = replies.lastOrNull { it.status != ReviewStatus.NONE }?.status ?: root.status

    val page: Int get() = root.page

    val author: String get() = root.author

    /** The number of comments in the thread, the root included. */
    val size: Int get() = 1 + replies.size
}

/** How the comments panel orders its threads. */
internal enum class ThreadSort { PAGE, AUTHOR, STATUS }

/**
 * The review model (FR-ANN-009): the comment threads of a document, filtered and sorted for the comments panel. Pure, so the
 * panel's rules are tested on the host.
 *
 * A reply is an annotation whose [PdfAnnotation.inReplyTo] names another annotation's object number. A reply whose parent is not in
 * the list (it is on another page, or was deleted) is shown as a thread of its own rather than lost. A cycle of replies, which a
 * damaged file could contain, is broken at the first annotation of the cycle that the walk meets.
 */
internal object CommentThreads {
    /** The threads of [annotations], in the order their roots are listed. Every annotation is in exactly one thread. */
    fun build(annotations: List<PdfAnnotation>): List<CommentThread> {
        val indexById = HashMap<Int, Int>()
        annotations.forEachIndexed { index, annotation ->
            if (annotation.id > 0) indexById.putIfAbsent(annotation.id, index)
        }
        val children = List(annotations.size) { ArrayList<Int>() }
        val rootIndices = ArrayList<Int>()
        annotations.forEachIndexed { index, annotation ->
            val parent = if (annotation.inReplyTo > 0) indexById[annotation.inReplyTo] else null
            if (parent != null && parent != index) children[parent].add(index) else rootIndices.add(index)
        }
        val placed = BooleanArray(annotations.size)
        val threads = ArrayList<CommentThread>()
        for (root in rootIndices) {
            if (!placed[root]) threads.add(threadOf(root, annotations, children, placed))
        }
        // Any annotation a walk did not reach is part of a reply cycle: it is taken as a root, so nothing is dropped.
        for (index in annotations.indices) {
            if (!placed[index]) threads.add(threadOf(index, annotations, children, placed))
        }
        return threads
    }

    /** The threads whose status is one of [statuses] (any status when empty) and whose root is by [author] (any when null). */
    fun filter(threads: List<CommentThread>, statuses: Set<ReviewStatus> = emptySet(), author: String? = null): List<CommentThread> =
        threads.filter { thread ->
            (statuses.isEmpty() || thread.status in statuses) && (author == null || thread.author == author)
        }

    /** The threads in [by] order; ties keep the document order. */
    fun sort(threads: List<CommentThread>, by: ThreadSort): List<CommentThread> = when (by) {
        ThreadSort.PAGE -> threads.sortedWith(
            compareBy<CommentThread> { it.page }.thenBy { it.root.rect.top }.thenBy { it.root.rect.left },
        )
        ThreadSort.AUTHOR -> threads.sortedWith(
            compareBy<CommentThread> { it.author.lowercase() }.thenBy { it.page }.thenBy { it.root.rect.top },
        )
        ThreadSort.STATUS -> threads.sortedWith(
            compareBy<CommentThread> { it.status.ordinal }.thenBy { it.page }.thenBy { it.root.rect.top },
        )
    }

    /** The authors in [threads], each once, in the order they first appear. */
    fun authors(threads: List<CommentThread>): List<String> = threads.map { it.author }.distinct()

    /**
     * The colour a reviewer's comments are drawn in: the same name always gets the same colour, from the viewer's palette. An empty
     * name gets the first colour.
     */
    fun colorOf(author: String): PdfColor {
        val palette = RecentStyles.DEFAULT_COLORS
        val slot = Math.floorMod(author.trim().lowercase().hashCode(), palette.size)
        return palette[slot]
    }

    private fun threadOf(
        root: Int,
        annotations: List<PdfAnnotation>,
        children: List<List<Int>>,
        placed: BooleanArray,
    ): CommentThread {
        val order = ArrayList<Int>()
        collect(root, children, placed, order)
        return CommentThread(
            root = annotations[order.first()],
            replies = order.drop(1).map { annotations[it] },
        )
    }

    /** The annotation at [start] and its replies, depth first, marking each as placed so a cycle is not walked twice. */
    private fun collect(start: Int, children: List<List<Int>>, placed: BooleanArray, out: MutableList<Int>) {
        if (placed[start]) return
        placed[start] = true
        out += start
        for (child in children[start]) collect(child, children, placed, out)
    }
}

/**
 * The words the comment summary uses, given by the screen so they come from its strings: the page a comment is on, the status it
 * has, the number of replies under it, and the text of a comment that has none.
 */
internal data class SummaryLabels(
    val page: (Int) -> String,
    val status: (ReviewStatus) -> String,
    val replies: (Int) -> String,
    val untitled: String,
)

/**
 * The plain-text summary of comment threads, shared out of the viewer (FR-ANN-009). A thread is one line, its reviewer and the
 * comment, followed by one indented line for each reply in the order the document lists them. Pure, so it is tested on the host.
 */
internal object CommentSummary {
    fun text(title: String, threads: List<CommentThread>, labels: SummaryLabels): String = buildString {
        appendLine(title)
        for (thread in threads) {
            val reviewer = thread.author.trim()
            val head = listOf(labels.page(thread.page + 1), reviewer).filter { it.isNotEmpty() }.joinToString(" - ")
            val comment = thread.root.contents.trim().ifEmpty { labels.untitled }
            appendLine("$head: $comment (${labels.status(thread.status)}, ${labels.replies(thread.replies.size)})")
            for (reply in thread.replies) {
                val replier = reply.author.trim()
                val text = reply.contents.trim().ifEmpty { labels.untitled }
                appendLine(if (replier.isEmpty()) "  $text" else "  $replier: $text")
            }
        }
    }
}
