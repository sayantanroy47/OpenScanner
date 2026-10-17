// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage

/** A library PDF that pages are inserted from: its file, the password it needs (none for an inserted document), and its layout. */
data class InsertedFile(val path: String, val password: String?, val info: PdfInfo)

/**
 * Turns an ordered list of pages from several files into the sources the writer takes (phase 3.5).
 *
 * The writer appends each source's pages in turn, so an order that alternates between files is kept by cutting the list into runs:
 * every run of consecutive pages from one file is one source, and the same file may appear in several runs. A blank page is a run
 * of its own, under the edited document's file, which the writer never reads for it.
 */
object AssemblyRuns {
    /**
     * @param ownPath the file of the document being edited, opened with [ownPassword].
     * @param inserted the other files the pages come from, by document id.
     */
    fun runs(
        pages: List<OutputPage>,
        ownPath: String,
        ownPassword: String?,
        inserted: Map<DocumentId, InsertedFile>,
    ): List<PdfSource> {
        val runs = ArrayList<PdfSource>()
        var currentKey: String? = null
        var currentPath = ownPath
        var currentPassword: String? = ownPassword
        var current = ArrayList<PdfSourcePage>()
        fun flush() {
            if (current.isNotEmpty()) runs += PdfSource(currentPath, currentPassword, current)
            current = ArrayList()
        }
        for (page in pages) {
            val key = when {
                page.isBlank -> BLANK_KEY
                page.document == null -> OWN_KEY
                else -> "doc:${page.document.value}"
            }
            if (key != currentKey) {
                flush()
                currentKey = key
                when {
                    page.isBlank || page.document == null -> {
                        currentPath = ownPath
                        currentPassword = ownPassword
                    }

                    else -> {
                        val file = inserted.getValue(page.document)
                        currentPath = file.path
                        currentPassword = file.password
                    }
                }
            }
            current += PdfSourcePage(index = page.sourceIndex, rotation = page.rotation)
        }
        flush()
        return runs
    }

    private const val OWN_KEY = "own"
    private const val BLANK_KEY = "blank"
}
