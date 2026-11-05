// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import android.content.Context
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.MakePdfCopy
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * The library as the page tools' pickers see it (A6-017).
 *
 * A scan keeps pages, not a PDF file, so a picker that offered only PDFs left every scan out: Merge said there were no other documents
 * while six scans were in the library (device pass D2). A scan is listed here. A tool that works on a PDF file (Merge, Split, Make smaller,
 * the workbench, the writing tools) takes the PDF copy the scan stands for: [pdfFor] makes it, or reuses the current copy, and the copy
 * stays in the library as a PDF beside the scan (the copy step's own rule, A14-007; A6-010).
 */
interface PdfLibrary {
    /** The live documents a picker offers: see [pickableDocuments]. */
    fun pickable(): Flow<List<Document>>

    /** The PDF document a picked [document] stands for: the document itself, or its PDF copy, made or reused. */
    suspend fun pdfFor(document: Document): OsResult<Document>
}

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class CopyingPdfLibrary(
    private val context: Context,
    private val repository: DocumentRepository,
    private val makePdfCopy: MakePdfCopy,
) : PdfLibrary {
    override fun pickable(): Flow<List<Document>> = repository.observeLive().map(::pickableDocuments)

    override suspend fun pdfFor(document: Document): OsResult<Document> {
        if (document.kind == DocumentKind.PDF) return OsResult.success(document)
        val title = context.getString(R.string.os_feature_pagetools_impl_pdf_copy_name, document.title)
        return makePdfCopy.copyOf(document.id, title)
    }
}

/**
 * The live documents a picker offers: every PDF and every scan, except a PDF that is the copy of a scan which is itself live. That scan
 * stands for the copy, since picking it reuses the copy, so the copy is not listed twice. A copy whose scan has gone is listed as a PDF.
 */
internal fun pickableDocuments(live: List<Document>): List<Document> {
    val liveScans = live.asSequence().filter { it.kind == DocumentKind.SCAN }.map { it.id }.toSet()
    return live.filterNot { document ->
        document.kind == DocumentKind.PDF && document.pdfCopyOf != null && document.pdfCopyOf in liveScans
    }
}
