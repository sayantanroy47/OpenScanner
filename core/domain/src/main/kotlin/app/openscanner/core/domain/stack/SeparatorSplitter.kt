// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId

/**
 * Cuts a saved document into several at the separator sheets in it (M1 1.16-04): the same reading and the same split the camera
 * makes when a session is finished, done afterwards from the document screen. An interface here because reading a page needs the
 * barcode reader and the picture decoder, which live with the camera.
 */
fun interface SeparatorSplitter {
    /**
     * What [documentId] became; no documents when it has no separator sheet (and nothing was changed). The separator pages are
     * removed and each part is named by [titleTemplate] (the title, the part, the count).
     */
    suspend fun split(documentId: DocumentId, titleTemplate: String): OsResult<SeparatorCut>
}

/** The documents a cut made, in order - the first is the document that was cut - and how to put it back as it was. */
class SeparatorCut(val documents: List<DocumentId>, val undo: (suspend () -> Unit)?) {
    companion object {
        val NONE = SeparatorCut(emptyList(), null)
    }
}

/**
 * The cut itself, once the pages have been read (M1 1.16-04), made of steps that each have an undo, so the whole cut has one:
 * the separator pages are deleted (their rows only; the files stay until nothing points at them), the first part stays in the
 * document under a part title, and every later part is split off into a document of its own ([PageMoves.splitOff]). Undo runs
 * the steps backwards: the parts come back, the separators go back where they were, and the title and labels are restored.
 */
class SeparatorCutter(
    private val repository: DocumentRepository,
    private val moves: PageMoves,
    private val operations: PageOperations,
) {
    suspend fun cut(
        documentId: DocumentId,
        readings: List<Pair<PageId, PageReading>>,
        titleTemplate: String,
    ): OsResult<SeparatorCut> {
        val document = repository.document(documentId) ?: return OsResult.success(SeparatorCut.NONE)
        if (!SessionSplit.hasSeparator(readings.map { it.second })) return OsResult.success(SeparatorCut.NONE)
        val groups = SessionSplit.split(readings)
        if (groups.isEmpty()) return OsResult.success(SeparatorCut.NONE)
        fun title(index: Int) =
            String.format(java.util.Locale.getDefault(), titleTemplate, document.title, index, groups.size)

        val undos = ArrayList<suspend () -> Unit>()
        suspend fun rollBack() = undos.asReversed().forEach { runCatching { it() } }
        for ((pageId, reading) in readings) {
            if (!reading.separator) continue
            val token = operations.delete(pageId).getOrNull() ?: return failed(::rollBack)
            undos += { token.undo() }
        }
        val made = ArrayList<DocumentId>()
        made += documentId
        repository.rename(documentId, title(1)).getOrNull() ?: return failed(::rollBack)
        undos += { repository.rename(documentId, document.title) }
        val first = groups.first()
        if (first.asn != null || first.barcode != null) {
            repository.setLabels(documentId, first.asn, first.barcode, first.barcodeFormat).getOrNull() ?: return failed(::rollBack)
            undos += { repository.setLabels(documentId, document.asn, document.barcode, document.barcodeFormat) }
        }
        groups.drop(1).forEachIndexed { i, group ->
            val part = moves.splitOff(group.pages, title(i + 2)).getOrNull() ?: return failed(::rollBack)
            undos += part.undo
            // A label that did not save is a part that lost its number, so it fails the cut like the first part's label does.
            if (group.asn != null ||
                group.barcode != null
            ) {
                repository.setLabels(part.document, group.asn, group.barcode, group.barcodeFormat).getOrNull()
                    ?: return failed(::rollBack)
            }
            made += part.document
        }
        return OsResult.success(SeparatorCut(made) { rollBack() })
    }

    private suspend fun failed(rollBack: suspend () -> Unit): OsResult<SeparatorCut> {
        rollBack()
        return OsResult.failure(app.openscanner.core.common.OsError.Failed("error_split_session"))
    }
}
