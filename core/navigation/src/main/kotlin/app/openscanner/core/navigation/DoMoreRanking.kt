// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode

/**
 * The ranking table behind the document's "Do more" sheet (R.6, T2): which actions lead for which kind of document.
 *
 * One table, keyed by [DocumentAction.id], so every module's action gets its rank from here and the table is tested on the JVM
 * in one place. The first two [TOP] actions become tiles; the rest of what applies follows as rows; [ADVANCED] actions sit under
 * the sheet's Advanced row, last. An action whose [DocumentAction.isAvailable] is false is never ranked.
 *
 * The document's shape comes from fields a [Document] already has. There is no form-field or encryption flag on a document, so
 * "a PDF with form fields" is read as "a PDF" (Fill and sign and Make fillable lead), and "a locked PDF" is not detected: Remove
 * password is a normal row on every PDF.
 */
object DoMoreRanking {
    /** A document this long (20 pages, or 10 MB) leads with Make smaller and Split PDF. */
    const val LONG_PAGES: Int = 20
    const val LONG_BYTES: Long = 10L * 1024 * 1024

    /** The shape of a document the table reads. */
    enum class Shape {
        RECEIPT,
        EVIDENCE,
        IDENTITY,
        LONG,
        PDF,
        SCAN,
    }

    /** The shape [document] is ranked as. Receipts, evidence and identity papers first, then long documents, PDFs, and other scans. */
    fun shapeOf(document: Document): Shape = when {
        document.docType == DocumentType.RECEIPT || document.sourceMode == SourceMode.RECEIPT -> Shape.RECEIPT

        document.sourceMode == SourceMode.EVIDENCE -> Shape.EVIDENCE

        document.docType == DocumentType.ID_CARD || document.docType == DocumentType.PASSPORT ||
            document.sourceMode == SourceMode.ID_CARD || document.sourceMode == SourceMode.PASSPORT -> Shape.IDENTITY

        isLong(document) -> Shape.LONG

        document.kind == DocumentKind.PDF -> Shape.PDF

        else -> Shape.SCAN
    }

    /** True for a document with at least [LONG_PAGES] pages or [LONG_BYTES] bytes. */
    fun isLong(document: Document): Boolean = document.pageCount >= LONG_PAGES || document.sizeBytes >= LONG_BYTES

    /** The actions that lead for [shape], in the order they lead. Only the first two become tiles on the sheet. */
    fun topIds(shape: Shape): List<String> = when (shape) {
        Shape.RECEIPT -> listOf(READ_RECEIPT, ADD_EXPENSE)
        Shape.EVIDENCE -> listOf(CHECK_EVIDENCE)
        Shape.IDENTITY -> listOf(ADD_CARD, PROTECT)
        Shape.LONG -> listOf(COMPRESS, SPLIT)
        Shape.PDF -> listOf(FILL_SIGN, MAKE_FILLABLE)
        Shape.SCAN -> listOf(MAKE_SEARCHABLE, WORKBENCH)
    }

    /** The actions that sit under Advanced for every shape. */
    val advancedIds: Set<String> = setOf(EXPERT_COMPRESS, BOOKMARKS, PAGE_LABELS)

    /**
     * The rank of the action [actionId] for [document], ignoring whether it applies: [Rank.TOP] when the shape leads with it,
     * [Rank.ADVANCED] when it is folded, otherwise [Rank.NORMAL].
     */
    fun rankOf(actionId: String, document: Document): Rank {
        val shape = shapeOf(document)
        return when {
            actionId in advancedIds -> Rank.ADVANCED
            actionId in topIds(shape) -> Rank.TOP
            else -> Rank.NORMAL
        }
    }

    const val READ_RECEIPT: String = "money.read-receipt"
    const val ADD_EXPENSE: String = "money.add-expense"
    const val CHECK_EVIDENCE: String = "document.verify"
    const val ADD_CARD: String = "shelves.add-card"
    const val PROTECT: String = "pdf.protect"
    const val COMPRESS: String = "pdf.compress"
    const val SPLIT: String = "pdf.split"
    const val FILL_SIGN: String = "pdf.fill-sign"
    const val MAKE_FILLABLE: String = "pdf.form-designer"
    const val MAKE_SEARCHABLE: String = "pdf.searchable"
    const val WORKBENCH: String = "pdf.workbench"
    const val EXPERT_COMPRESS: String = "pdf.expert-compress"
    const val BOOKMARKS: String = "pdf.outline"
    const val PAGE_LABELS: String = "pdf.page-labels"
}
