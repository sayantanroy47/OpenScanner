// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.imaging.Deskew
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfComposer
import app.openscanner.engine.pdf.PdfComposition
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfImageExtraction
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.RasterizedPage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The page workbench as use cases (phase 5.1): every write goes to a temporary file first and is adopted only when it is whole.
 *
 * - An assembly and a composition are written to a scratch file. A new document takes the file as its own. A replacement (FR-PDF-008)
 *   takes a version snapshot of the document first, then writes the document's work file and adopts it, the same order the page tools use.
 * - A composition of an encrypted source is refused for a replacement, because the writer does not hold the owner password and a rewrite
 *   would drop the protection. A new document from it is written without the protection, which is what a copy means here.
 * - Rasterizing and deskewing make a picture per page, then write the pictures as an image-only PDF.
 */
class PdfWorkbenchActions(
    private val repository: DocumentRepository,
    private val editor: PdfEditor,
    private val composer: PdfComposer,
    private val rasterizer: DocumentRasterizer,
    private val exporter: PdfExporter,
    private val imageOps: ImageOps,
    private val dispatchers: AppDispatchers,
    /** Where writes are made before they are adopted by the library. */
    private val scratchDirectory: File,
) : PdfWorkbenchApi {
    override fun pdfDocuments(): Flow<List<Document>> =
        repository.observeLive().map { documents -> documents.filter { it.kind == DocumentKind.PDF } }

    override suspend fun open(documentId: DocumentId, password: String?): WorkbenchOpen = withContext(dispatchers.io) {
        val file = repository.pdfFile(documentId) ?: return@withContext WorkbenchOpen.Failed(PdfToolActions.REASON_MISSING)
        when (val opened = editor.inspect(file.absolutePath, password)) {
            is PdfOpenResult.Opened -> WorkbenchOpen.Opened(WorkbenchSource(documentId, file.absolutePath, password, opened.info))
            PdfOpenResult.PasswordRequired -> WorkbenchOpen.PasswordRequired
            PdfOpenResult.WrongPassword -> WorkbenchOpen.WrongPassword
            is PdfOpenResult.Unreadable -> WorkbenchOpen.Failed(opened.reasonKey)
        }
    }

    override suspend fun write(job: WorkbenchJob, destination: WorkbenchDestination): OsResult<WorkbenchOutcome> =
        withContext(dispatchers.io) {
            val plan = WorkbenchPlanner.plan(job)
            if (plan is WorkbenchPlan.Failed) return@withContext fail(plan.reasonKey)
            val replaced = (destination as? WorkbenchDestination.Replace)?.documentId
            if (replaced != null) {
                val allFromIt = job.pages.all { it.documentId == null || it.documentId == replaced }
                if (!allFromIt) return@withContext fail(REASON_REPLACE_OTHER)
                val source = job.sources.firstOrNull { it.documentId == replaced }
                if (source != null && source.info.encrypted) return@withContext fail(PdfToolActions.REASON_ENCRYPTED_REWRITE)
            }
            val target = if (replaced != null) repository.pdfWorkFile(replaced) else scratchFile("workbench")
            val written = when (plan) {
                is WorkbenchPlan.Assembly -> editor.assemble(
                    PdfAssembly(destination = target.absolutePath, title = job.title, sources = plan.sources),
                )

                is WorkbenchPlan.Composition -> composer.compose(
                    PdfComposition(
                        destination = target.absolutePath,
                        title = job.title,
                        sources = plan.sources,
                        pieces = plan.pieces,
                        pages = plan.pages,
                    ),
                )

                is WorkbenchPlan.Failed -> error("a failed plan returned above")
            }
            val pageCount = when (plan) {
                is WorkbenchPlan.Assembly -> plan.pageCount
                is WorkbenchPlan.Composition -> plan.pages.size
                is WorkbenchPlan.Failed -> 0
            }
            when (written) {
                is PdfWriteResult.Failed -> fail(written.reasonKey)
                is PdfWriteResult.Written -> adopt(job, replaced, File(written.path), pageCount)
            }
        }

    /** Makes the written file the result: a new document, or the document it replaces after a snapshot. */
    private suspend fun adopt(job: WorkbenchJob, replaced: DocumentId?, written: File, pageCount: Int): OsResult<WorkbenchOutcome> {
        if (replaced == null) {
            val document = repository.createToolDocument(job.title, written, pageCount).getOrNull()
                ?: return fail(PdfToolActions.REASON_WRITE)
            return OsResult.success(WorkbenchOutcome(document, pageCount))
        }
        if (!repository.snapshotPdf(replaced, PdfToolActions.REASON_EDIT).isSuccess) return fail(PdfToolActions.REASON_SNAPSHOT)
        val replacedOk = repository.replacePdfFile(replaced, written, pageCount).isSuccess
        if (!replacedOk) return fail(PdfToolActions.REASON_WRITE)
        val document = repository.document(replaced) ?: return fail(PdfToolActions.REASON_MISSING)
        return OsResult.success(WorkbenchOutcome(document, pageCount))
    }

    override suspend fun rasterize(
        source: WorkbenchSource,
        pages: List<Int>,
        dpi: Int,
        deskew: Boolean,
    ): OsResult<WorkbenchOutcome> = withContext(dispatchers.io) {
        if (pages.isEmpty()) return@withContext fail(PdfToolActions.REASON_EDIT_INVALID)
        if (dpi !in MIN_DPI..MAX_DPI) return@withContext fail(REASON_DPI)
        if (source.info.encrypted) return@withContext fail(REASON_RASTER_ENCRYPTED)
        if (pages.size > MAX_RASTER_PAGES) return@withContext fail(REASON_RASTER_TOO_MANY)
        val file = File(source.path)
        val title = repository.document(source.documentId)?.title ?: return@withContext fail(PdfToolActions.REASON_MISSING)
        val images = ArrayList<PdfPageImage>(pages.size)
        for (index in pages) {
            val rendered = rasterizer.render(file, index, dpi, MAX_LONG_EDGE_PX) ?: return@withContext fail(REASON_RENDER)
            val picture = if (deskew) straightened(rendered.jpeg, rendered.widthPx, rendered.heightPx) else rendered
            images += PdfPageImage.Jpeg(
                bytes = picture.jpeg,
                widthPx = picture.widthPx,
                heightPx = picture.heightPx,
                widthPt = picture.widthPx * POINTS_PER_INCH / dpi,
                heightPt = picture.heightPx * POINTS_PER_INCH / dpi,
            )
        }
        val target = scratchFile("rasterize")
        when (val written = exporter.write(target.absolutePath, title, images)) {
            is PdfWriteResult.Failed -> fail(written.reasonKey)
            is PdfWriteResult.Written -> {
                val document = repository.createToolDocument("$title ($LABEL_RASTERIZED)", File(written.path), pages.size).getOrNull()
                    ?: return@withContext fail(PdfToolActions.REASON_WRITE)
                OsResult.success(WorkbenchOutcome(document, pages.size))
            }
        }
    }

    /**
     * The picture turned by the small angle that levels its text lines (FR-EDT-003, the same deskew the scanner uses). A page with no
     * text lines to measure, or one already level, is returned as it is.
     */
    private suspend fun straightened(
        jpeg: ByteArray,
        widthPx: Int,
        heightPx: Int,
    ): RasterizedPage {
        val analysis = imageOps.analyse(jpeg)
        val luma = LumaImage(width = analysis.width, height = analysis.height, luminance = analysis.luminance)
        val angle = Deskew.estimate(luma) ?: return RasterizedPage(jpeg, widthPx, heightPx)
        val turned = imageOps.straighten(jpeg, angle)
        return RasterizedPage(turned.jpeg, turned.widthPx, turned.heightPx)
    }

    override suspend fun extractImagesZip(
        source: WorkbenchSource,
        pages: List<Int>,
        output: OutputStream,
    ): OsResult<Int> = withContext(dispatchers.io) {
        if (pages.isEmpty()) return@withContext fail(PdfToolActions.REASON_EDIT_INVALID)
        val entries = ArrayList<Pair<String, ByteArray>>()
        val extraction = composer.extractImages(source.path, source.password, pages) { image ->
            entries += Pair(imageName(image.page, image.index, image.filter), image.bytes)
        }
        when (extraction) {
            is PdfImageExtraction.Failed -> return@withContext fail(extraction.reasonKey)
            PdfImageExtraction.PasswordRequired -> return@withContext fail(PdfToolActions.REASON_PASSWORD_REQUIRED)
            is PdfImageExtraction.Extracted -> Unit
        }
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        OsResult.success(entries.size)
    }

    private fun scratchFile(purpose: String): File {
        scratchDirectory.mkdirs()
        return File(scratchDirectory, "$purpose-${UUID.randomUUID()}.pdf")
    }

    private fun <T> fail(reasonKey: String): OsResult<T> = OsResult.failure(OsError.Failed(reasonKey))

    companion object {
        const val REASON_REPLACE_OTHER = "pdf_workbench_replace_other"
        const val REASON_RASTER_ENCRYPTED = "pdf_rasterize_encrypted"
        const val REASON_RASTER_TOO_MANY = "pdf_rasterize_too_many"
        const val REASON_RENDER = "pdf_render_failed"
        const val REASON_DPI = "pdf_rasterize_dpi"
        const val LABEL_RASTERIZED = "pictures"

        /** Rasterizing is held in memory page by page, so a long document is refused rather than run out of memory. */
        const val MAX_RASTER_PAGES = 150
        const val MIN_DPI = 72
        const val MAX_DPI = 600
        const val MAX_LONG_EDGE_PX = 4000
        private const val POINTS_PER_INCH = 72f

        /** The name of an image inside the ZIP: its page and its place in the page, with the extension its filter implies. */
        fun imageName(page: Int, index: Int, filter: String): String {
            val extension = when {
                filter == "DCTDecode" -> "jpg"
                filter == "JPXDecode" -> "jp2"
                else -> "bin"
            }
            return "page-${page + 1}-image-${index + 1}.$extension"
        }
    }
}
