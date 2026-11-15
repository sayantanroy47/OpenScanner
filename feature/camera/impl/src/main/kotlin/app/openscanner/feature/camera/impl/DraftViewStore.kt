// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.stack.Duplex
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The part of a camera session that the draft's rows do not hold: the pass of a two-sided stack, the sheets it has taken, how
 * its backs come, the book's start page and the several-documents choice (R01a-013). A process that is killed while a draft has
 * pages keeps the pages, and this keeps what the person was in the middle of, so the resume route picks it up again.
 */
data class DraftView(
    val duplexPhase: DuplexPhase,
    val backOrder: Duplex.BackOrder,
    /** The sheets taken in the pass: the fronts while the fronts are being taken, and the fronts again once the backs begin. */
    val frontPageIds: List<PageId>,
    val bookStartPage: Int,
    val multiDocument: Boolean,
) {
    /** What a session without any of these choices holds. A draft that holds exactly this has no sidecar at all. */
    val isDefault: Boolean
        get() = this == DEFAULT

    companion object {
        val DEFAULT = DraftView(
            duplexPhase = DuplexPhase.OFF,
            backOrder = Duplex.BackOrder.REVERSED,
            frontPageIds = emptyList(),
            bookStartPage = 1,
            multiDocument = false,
        )
    }
}

/**
 * One small text file per draft, in [directory], holding its [DraftView]. A file is written beside the old one and moved over it
 * in one step, so a process killed mid-write leaves the previous view, never half of a new one. Nothing here touches the
 * database: the file goes when the draft does (finished, discarded, or left empty), and a file found without its draft is harmless.
 */
class DraftViewStore(private val directory: File) {
    /** Writes [view] for [documentId]. A failure is logged and the view is simply not kept; the draft itself is unaffected. */
    @Synchronized
    fun save(documentId: DocumentId, view: DraftView) {
        try {
            directory.mkdirs()
            val target = fileOf(documentId)
            val temporary = File(directory, "${target.name}.tmp")
            temporary.writeText(encode(view), Charsets.UTF_8)
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (failure: IOException) {
            OsLog.w("Camera", "draft view not kept (${failure::class.simpleName})")
        }
    }

    /** The view saved for [documentId], or null when none was kept or the file cannot be read. */
    @Synchronized
    fun load(documentId: DocumentId): DraftView? =
        runCatching { fileOf(documentId).takeIf { it.isFile }?.readText(Charsets.UTF_8) }
            .getOrNull()
            ?.let(::decode)

    /** Removes the view for [documentId], if there is one. */
    @Synchronized
    fun remove(documentId: DocumentId) {
        runCatching { fileOf(documentId).delete() }
    }

    private fun fileOf(documentId: DocumentId): File = File(directory, "${documentId.value}.draft")

    internal companion object {
        /** The file's text: one `key=value` line each, and one `front=` line per sheet of the pass. */
        fun encode(view: DraftView): String = buildString {
            appendLine("duplex=${view.duplexPhase.name}")
            appendLine("back=${view.backOrder.name}")
            appendLine("book=${view.bookStartPage}")
            appendLine("multi=${view.multiDocument}")
            view.frontPageIds.forEach { appendLine("front=${it.value}") }
        }

        /**
         * The view [text] holds. A line it does not know is skipped, and a value it cannot read keeps its default, so a file from a
         * newer build still gives what it can.
         */
        fun decode(text: String): DraftView {
            val values = text.lines().mapNotNull { line ->
                val at = line.indexOf('=')
                if (at <= 0) null else line.substring(0, at) to line.substring(at + 1)
            }
            val defaults = DraftView.DEFAULT
            return DraftView(
                duplexPhase = values.lastOrNull { it.first == "duplex" }?.second
                    ?.let { name -> DuplexPhase.entries.firstOrNull { it.name == name } }
                    ?: defaults.duplexPhase,
                backOrder = values.lastOrNull { it.first == "back" }?.second
                    ?.let { name -> Duplex.BackOrder.entries.firstOrNull { it.name == name } }
                    ?: defaults.backOrder,
                frontPageIds = values.filter { it.first == "front" && it.second.isNotBlank() }.map { PageId(it.second) },
                bookStartPage = values.lastOrNull { it.first == "book" }?.second?.toIntOrNull()
                    ?.takeIf { it in 1..BookCounter.MAX_PAGE }
                    ?: defaults.bookStartPage,
                multiDocument = values.lastOrNull { it.first == "multi" }?.second?.toBooleanStrictOrNull()
                    ?: defaults.multiDocument,
            )
        }
    }
}
