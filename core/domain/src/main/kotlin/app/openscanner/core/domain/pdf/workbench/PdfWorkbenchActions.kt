// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.pdf.PageProgress
import app.openscanner.core.domain.pdf.PdfFileLocks
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfComposer
import app.openscanner.engine.pdf.PdfComposition
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageExtraction
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.withLock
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
 * - Rasterizing, straightening and the text layer are [PageRasterWriter]'s, which writes one page at a time.
 * - Removing images rewrites the file in full with the images of the chosen pages taken out (FR-PDF-017).
 */
class PdfWorkbenchActions(
    private val repository: DocumentRepository,
    private val editor: PdfEditor,
    private val composer: PdfComposer,
    private val raster: PageRasterWriter,
    private val dispatchers: AppDispatchers,
    /** Where writes are made before they are adopted by the library. */
    private val scratchDirectory: File,
) : PdfWorkbenchApi {
    override fun pdfDocuments(): Flow<List<Document>> =
        repository.observeLive().map { documents -> documents.filter { it.kind == DocumentKind.PDF } }

    override suspend fun newestVersionId(documentId: DocumentId): String? =
        withContext(dispatchers.io) { repository.documentVersions.list(documentId.value).firstOrNull()?.id }

    override suspend fun restoreVersion(documentId: DocumentId, versionId: String): Boolean = withContext(dispatchers.io) {
        repository.documentVersions.restore(documentId.value, versionId) { file ->
            (editor.inspect(file.absolutePath, null) as? PdfOpenResult.Opened)?.info?.pageCount
        }
    }

    override suspend fun open(documentId: DocumentId, password: String?): WorkbenchOpen = withContext(dispatchers.io) {
        val file = repository.pdfFile(documentId) ?: return@withContext WorkbenchOpen.Failed(missingReason(documentId))
        when (val opened = editor.inspect(file.absolutePath, password)) {
            is PdfOpenResult.Opened -> WorkbenchOpen.Opened(WorkbenchSource(documentId, file.absolutePath, password, opened.info))
            PdfOpenResult.PasswordRequired -> WorkbenchOpen.PasswordRequired
            PdfOpenResult.WrongPassword -> WorkbenchOpen.WrongPassword
            is PdfOpenResult.Unreadable -> WorkbenchOpen.Failed(opened.reasonKey)
        }
    }

    override suspend fun write(
        job: WorkbenchJob,
        destination: WorkbenchDestination,
        onProgress: PageProgress?,
    ): OsResult<WorkbenchOutcome> {
        // A replacement writes the document's file, so it waits for every other write of that file (see PdfFileLocks), as the page tools do.
        val replacedFile = (destination as? WorkbenchDestination.Replace)?.let { repository.pdfFile(it.documentId) }
        return if (replacedFile == null) {
            writeLocked(job, destination, onProgress)
        } else {
            PdfFileLocks.of(replacedFile).withLock { writeLocked(job, destination, onProgress) }
        }
    }

    private suspend fun writeLocked(
        job: WorkbenchJob,
        destination: WorkbenchDestination,
        onProgress: PageProgress?,
    ): OsResult<WorkbenchOutcome> =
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
            val pageCount = when (plan) {
                is WorkbenchPlan.Assembly -> plan.pageCount
                is WorkbenchPlan.Composition -> plan.pages.size
                is WorkbenchPlan.Failed -> 0
            }
            onProgress?.invoke(0, pageCount)
            try {
                val written = when (plan) {
                    is WorkbenchPlan.Assembly -> editor.assemble(
                        PdfAssembly(
                            destination = target.absolutePath,
                            title = job.title,
                            sources = plan.sources,
                            bookmarks = plan.bookmarks,
                            onPage = onProgress,
                        ),
                    )

                    is WorkbenchPlan.Composition -> composer.compose(
                        PdfComposition(
                            destination = target.absolutePath,
                            title = job.title,
                            sources = plan.sources,
                            pieces = plan.pieces,
                            pages = plan.pages,
                            onPage = onProgress,
                            bookmarks = plan.bookmarks,
                        ),
                    )

                    is WorkbenchPlan.Failed -> error("a failed plan returned above")
                }
                when (written) {
                    is PdfWriteResult.Failed -> fail(written.reasonKey)
                    is PdfWriteResult.Written -> adopt(job, replaced, File(written.path), pageCount)
                }
            } finally {
                // A write that did not finish leaves no half-made file behind; a finished one has been moved into the library.
                target.delete()
            }
        }

    /** Makes the written file the result: a new document, or the document it replaces after a snapshot. */
    private suspend fun adopt(job: WorkbenchJob, replaced: DocumentId?, written: File, pageCount: Int): OsResult<WorkbenchOutcome> {
        if (replaced == null) {
            val document = repository.createToolDocument(job.title, written, pageCount).getOrNull()
                ?: return fail(PdfToolActions.REASON_WRITE)
            return OsResult.success(WorkbenchOutcome(document, pageCount))
        }
        if (repository.documentVersions.snapshotPdf(replaced.value, PdfToolActions.REASON_EDIT) ==
            null
        )
            return fail(PdfToolActions.REASON_SNAPSHOT)
        // The file is moved over the original and its counts recorded as one step, so a Stop cannot leave them apart (A6b-030).
        val replacedOk = withContext(NonCancellable) { repository.replacePdfFile(replaced, written, pageCount) }.isSuccess
        if (!replacedOk) return fail(PdfToolActions.REASON_WRITE)
        val document = repository.document(replaced) ?: return fail(PdfToolActions.REASON_MISSING)
        return OsResult.success(WorkbenchOutcome(document, pageCount))
    }

    override suspend fun classifyPages(source: WorkbenchSource, pages: List<Int>, detectSeparators: Boolean): OsResult<List<PageKind>> =
        withContext(dispatchers.io) {
            if (pages.isEmpty()) return@withContext fail(PdfToolActions.REASON_EDIT_INVALID)
            if (source.info.encrypted) return@withContext fail(REASON_RASTER_ENCRYPTED)
            val kinds = raster.classify(File(source.path), pages, detectSeparators)
                ?: return@withContext fail(REASON_SEPARATORS_UNAVAILABLE)
            OsResult.success(kinds)
        }

    override suspend fun rasterize(
        source: WorkbenchSource,
        pages: List<Int>,
        dpi: Int,
        deskew: Boolean,
        ocr: Boolean,
        pictureLabel: String,
        onProgress: PageProgress?,
    ): OsResult<WorkbenchOutcome> = withContext(dispatchers.io) {
        if (pages.isEmpty()) return@withContext fail(PdfToolActions.REASON_EDIT_INVALID)
        if (dpi !in MIN_DPI..MAX_DPI) return@withContext fail(REASON_DPI)
        if (source.info.encrypted) return@withContext fail(REASON_RASTER_ENCRYPTED)
        val title = repository.document(source.documentId)?.title ?: return@withContext fail(PdfToolActions.REASON_MISSING)
        val target = scratchFile("rasterize")
        val options = RasterOptions(dpi, deskew, ocr)
        try {
            val written = raster.write(File(source.path), pages, options, target.absolutePath, title, source.info.pages, onProgress)
            when (written) {
                is PdfWriteResult.Failed -> {
                    fail(written.reasonKey)
                }

                is PdfWriteResult.Written -> {
                    val document = repository.createToolDocument("$title ($pictureLabel)", File(written.path), pages.size)
                        .getOrNull() ?: return@withContext fail(PdfToolActions.REASON_WRITE)
                    OsResult.success(WorkbenchOutcome(document, pages.size))
                }
            }
        } finally {
            target.delete()
        }
    }

    override suspend fun removeImages(source: WorkbenchSource, pages: List<Int>, withoutImagesLabel: String): OsResult<WorkbenchOutcome> =
        withContext(dispatchers.io) {
            if (pages.isEmpty()) return@withContext fail(PdfToolActions.REASON_EDIT_INVALID)
            if (source.info.encrypted) return@withContext fail(PdfToolActions.REASON_ENCRYPTED_REWRITE)
            val title = repository.document(source.documentId)?.title ?: return@withContext fail(PdfToolActions.REASON_MISSING)
            val target = scratchFile("remove-images")
            try {
                when (val written = composer.removeImages(source.path, source.password, pages, target.absolutePath, title)) {
                    is PdfWriteResult.Failed -> {
                        fail(written.reasonKey)
                    }

                    is PdfWriteResult.Written -> {
                        val document = repository.createToolDocument(
                            "$title ($withoutImagesLabel)",
                            File(written.path),
                            source.info.pageCount,
                        )
                            .getOrNull() ?: return@withContext fail(PdfToolActions.REASON_WRITE)
                        OsResult.success(WorkbenchOutcome(document, source.info.pageCount))
                    }
                }
            } finally {
                target.delete()
            }
        }

    override suspend fun extractImagesZip(
        source: WorkbenchSource,
        pages: List<Int>,
        output: OutputStream,
    ): OsResult<ImagesExtracted> = withContext(dispatchers.io) {
        // The stream the save dialog opened is closed whatever happens, a refusal included, so the file it made is finished.
        output.use { stream ->
            if (pages.isEmpty()) return@withContext fail(PdfToolActions.REASON_EDIT_INVALID)
            // The ZIP is built in a scratch file and copied out only when it is whole: a refusal part way through would otherwise leave a
            // half-written ZIP in the folder the person chose.
            val target = scratchFile("images")
            try {
                var skipped = 0
                val written = target.outputStream().use { file ->
                    // The ZIP is closed on every path, a refusal included, so its compressor is released. finish() is safe to call twice.
                    ZipOutputStream(file).use { zip ->
                        var count = 0
                        // Each picture goes into the ZIP as it is read, so a long scan never holds all its images in memory at once.
                        val extraction = composer.extractImages(source.path, source.password, pages) { image ->
                            zip.putNextEntry(ZipEntry(imageName(image.page, image.index, image.filter, image.png)))
                            zip.write(image.bytes)
                            zip.closeEntry()
                            count++
                        }
                        when (extraction) {
                            is PdfImageExtraction.Failed -> return@withContext fail(extraction.reasonKey)
                            PdfImageExtraction.PasswordRequired -> return@withContext fail(PdfToolActions.REASON_PASSWORD_REQUIRED)
                            is PdfImageExtraction.Extracted -> skipped = extraction.skipped
                        }
                        zip.finish()
                        count
                    }
                }
                // Nothing is copied out when there is no image: an empty ZIP would be saved and reported as a success.
                // When the pages have images but none could be decoded, that is said, not that there are none (R10a-009).
                if (written == 0) return@withContext fail(if (skipped > 0) REASON_IMAGES_UNDECODABLE else REASON_NO_IMAGES)
                target.inputStream().use { it.copyTo(stream) }
                OsResult.success(ImagesExtracted(written, skipped))
            } finally {
                target.delete()
            }
        }
    }

    private fun scratchFile(purpose: String): File {
        scratchDirectory.mkdirs()
        return File(scratchDirectory, "$purpose-${UUID.randomUUID()}.pdf")
    }

    private fun <T> fail(reasonKey: String): OsResult<T> = OsResult.failure(OsError.Failed(reasonKey))

    /**
     * Why a document has no PDF file. A scan has none until its PDF copy is made, so the person is told to make the copy, not that the
     * file is missing (A4c-013).
     */
    private suspend fun missingReason(documentId: DocumentId): String =
        if (repository.document(documentId)?.kind == DocumentKind.SCAN) PdfToolActions.REASON_NEEDS_COPY else PdfToolActions.REASON_MISSING

    companion object {
        const val REASON_REPLACE_OTHER = "pdf_workbench_replace_other"
        const val REASON_RASTER_ENCRYPTED = "pdf_rasterize_encrypted"
        const val REASON_SEPARATORS_UNAVAILABLE = "pdf_separators_unavailable"
        const val REASON_DPI = "pdf_rasterize_dpi"

        /** The pages named have no images to extract: nothing is written. */
        const val REASON_NO_IMAGES = "pdf_no_images"

        /** The pages have images, but none of them could be decoded: nothing is written. */
        const val REASON_IMAGES_UNDECODABLE = "pdf_images_undecodable"
        const val MIN_DPI = 72
        const val MAX_DPI = 600

        /**
         * The name of an image inside the ZIP: its page and its place in the page, with the extension of its bytes: `png` when the engine
         * decoded it ([png]), otherwise the one its filter implies.
         */
        fun imageName(page: Int, index: Int, filter: String, png: Boolean = false): String {
            val extension = when {
                png -> "png"
                filter == "DCTDecode" -> "jpg"
                filter == "JPXDecode" -> "jp2"
                else -> "bin"
            }
            return "page-${page + 1}-image-${index + 1}.$extension"
        }
    }
}
