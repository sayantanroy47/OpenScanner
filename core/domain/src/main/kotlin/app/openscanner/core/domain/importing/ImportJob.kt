// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.DeviceTier
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.recipeWrites
import app.openscanner.core.domain.imaging.StillPageDetector
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Quad
import app.openscanner.core.model.QualityFlag
import app.openscanner.core.model.SourceMode
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Brings files in as scan pages (M1 1.12-03, 1.12-04, 1.12-06).
 *
 * **What becomes what.** The pictures in a request - however many, in whatever formats - become the pages of one document, in
 * the order they were chosen, because that is what choosing five photographs of one contract means. Each PDF or TIFF becomes
 * a document of its own, named after the file, one page per page: it is a document already, and merging two PDFs into one is
 * not something choosing them says. When the request names a [ImportRequest.target] document everything is appended to it.
 *
 * **A PDF is a PDF document (M3 3.1, FR-CAP-012).** Chosen on its own, it becomes a document of kind PDF that keeps the file as it
 * was given; the viewer opens it, and no page is drawn from it. Chosen into an existing scan, its pages are drawn at 300 dpi
 * (less on a small device) and stored as the page's originals, exactly like photographs, so the scan's pipeline reads them.
 *
 * **One bad file does not stop the others.** A file that cannot be read is reported by name and the rest are imported; a
 * document that ended with no pages is not created at all.
 */
class ImportJob(
    private val repository: DocumentRepository,
    private val persistence: CapturePersistence,
    private val images: ImageImporter,
    private val documents: DocumentRasterizer,
    private val requester: ProcessingRequester,
    private val dispatchers: AppDispatchers,
    private val tier: () -> DeviceTier = { DeviceTier.T1_STANDARD },
    private val now: () -> Long = { System.currentTimeMillis() },
    /**
     * Finds the page in a picture, as the camera does when it takes one (M1 1.12-06); null imports pictures uncropped.
     * Used for pictures only: a PDF page already is a page, edge to edge.
     */
    private val detector: StillPageDetector? = null,
    /**
     * The word a library title of pictures starts with ("Imported", then the time). The app passes its own language's word; the
     * default is English, for tests and for a caller that does not.
     */
    private val pictureTitlePrefix: String = "Imported",
    /**
     * Reads a kept PDF's own text into the search index and names it from it (A9-D02), page by page as part of the import; null keeps
     * a PDF findable by its title only, as in a test that is not about search.
     */
    private val pdfText: PdfTextIndex? = null,
) {
    /** Imports [request]; [onProgress] is told `(pages done, pages expected)` as it goes. */
    suspend fun run(request: ImportRequest, onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }): ImportOutcome =
        withContext(dispatchers.io) {
            // What an earlier run of this same import did, if it was stopped: this run carries on from there (R02-011).
            val ledger = ImportLedger.open(request)
            try {
                val outcome = import(request, onProgress, ledger)
                finish(request, ledger)
                outcome
            } catch (cancelled: CancellationException) {
                // Stopped (by the system, which runs the work again, or by the person, see [abandon]). The pages already in are
                // handed to the pipeline as a finished run's are (R02-005); the ledger and the files not yet handled stay for the
                // next run, which goes on where this one stopped.
                ledger.queue(requester)
                throw cancelled
            } catch (failure: Throwable) {
                // A failure nothing will run again: what is in stays in, and the rest of the copies go.
                ledger.queue(requester)
                finish(request, ledger)
                throw failure
            }
        }

    /**
     * Forgets [request] for good: the person cancelled it, so it will not run again. Its remaining staged copies and its ledger go.
     * Not a suspend function: it is called as the cancelled run unwinds.
     */
    fun abandon(request: ImportRequest) {
        ImportLedger.fileFor(request)?.delete()
        ImportStager.discard(request.files)
    }

    /** The import is over: its ledger goes, then any copies still staged and their staging folder, or every import left one behind. */
    private fun finish(request: ImportRequest, ledger: ImportLedger) {
        ledger.delete()
        ImportStager.discard(request.files)
    }

    private suspend fun import(request: ImportRequest, onProgress: (Int, Int) -> Unit, ledger: ImportLedger): ImportOutcome {
        val limits = ImportLimits.of(tier())
        val classified = request.files.map { staged -> staged to sniff(staged.file) }

        // A file is handled once: whatever came of it, the ledger says so and its staged copy goes at once, never in a finally over
        // the whole set, so a run stopped part way leaves exactly the files still to do (R02-011).
        fun handled(index: Int) {
            ledger.done(index)
            request.files[index].file.delete()
        }

        // A file that is not a picture or a document was not imported, and is said to have failed once, in the run that saw it.
        classified.forEachIndexed { index, (staged, format) ->
            if (format == ImportFormat.UNKNOWN && !ledger.isDone(index)) {
                ledger.failed(staged.displayName)
                handled(index)
            }
        }

        // How many pages there will be, so progress is a fraction and not a spinner. Counting a PDF opens it once.
        val pagesOf = classified.mapIndexed { index, (staged, format) ->
            staged to when {
                ledger.isDone(index) -> 0

                format.isDocument -> documents.pageCount(staged.file).also {
                    if (it == 0) {
                        ledger.failed(staged.displayName)
                        // Nothing is read from a file that needs a password, so it is named as protected rather than as damaged (DT2-022).
                        if (documents.openFailure(staged.file).needsPassword()) ledger.protectedName(staged.displayName)
                        handled(index)
                    }
                }

                else -> 0
            }
        }.toMap()
        // A PDF that becomes a PDF document is one unit of work, not one per page: its pages are never drawn here.
        val counts = classified.associate { (staged, format) ->
            staged to when {
                format.isPicture -> 1

                // Keeping the file is one step; reading its text is one more for each page, so a long PDF's progress moves.
                keptAsPdf(format, request) -> if (pagesOf.getValue(staged) >
                    0
                )
                    1 + (if (pdfText != null) pagesOf.getValue(staged) else 0)
                else
                    0

                else -> pagesOf.getValue(staged)
            }
        }
        val total = counts.values.sum()
        var done = 0
        onProgress(0, total)

        var gallery: DocumentId? = request.target

        // Bookkeeping for a page that is in its document: its crop, for a picture, then the ledger. Run again for a page a stopped run
        // added but did not record, which is harmless: the crop is written again and the ledger keeps each page once.
        suspend fun kept(documentId: DocumentId, pageId: PageId, path: String, detect: Boolean) {
            if (detect) cropToPage(pageId, path)
            ledger.added(documentId, pageId, check = detect)
        }

        /**
         * Adds [jpeg] to [documentId] as step ([fileIndex], [step]) of the import, once. A run stopped between the page's row and its
         * ledger line left an intent behind; the page is then found at the end of the document and not added a second time.
         */
        suspend fun addOnce(
            fileIndex: Int,
            step: Int,
            documentId: DocumentId,
            jpeg: ByteArray,
            width: Int,
            height: Int,
            detect: Boolean,
        ): Boolean {
            if (ledger.intended(fileIndex, step)) {
                val already = repository.pages(documentId).lastOrNull()?.takeIf { sameBytes(it.originalPath, jpeg) }
                if (already != null) {
                    kept(documentId, already.id, already.originalPath, detect)
                    return true
                }
            }
            ledger.intend(fileIndex, step)
            val page = persistence.persistPage(documentId, { ByteArrayInputStream(jpeg) }, width, height).getOrNull() ?: return false
            kept(documentId, page.id, page.originalPath, detect)
            return true
        }

        // Pictures first, in the order given: they are the pages of the one document the person chose them for. One picture
        // is named after its file, as a PDF is; several are "Imported" and the time, since no one file names them all.
        val pictures = classified.filter { it.second.isPicture }
        val namedTitle = request.title ?: pictures.singleOrNull()?.let { stemOf(it.first.displayName) }
        val pictureTitle = namedTitle ?: galleryTitle()
        for ((index, entry) in classified.withIndex()) {
            val (staged, format) = entry
            if (!format.isPicture) continue
            if (!ledger.isDone(index)) {
                val picture = images.import(staged.file, limits.pictureLongEdgePx)
                if (picture == null) {
                    ledger.failed(staged.displayName)
                } else {
                    // "Imported" and the time is the app's stand-in, not a name anyone chose, so automatic naming may replace it.
                    // A document made from one picture alone carries that picture's hash, so importing it again warns (A9-D01).
                    // A retry finds the document an earlier run made in the ledger and goes on filling it.
                    val hash = staged.sha256.takeIf { pictures.size == 1 }
                    val document = gallery
                        ?: documentOnce(ledger.gallery, { ledger.planGallery(it) }) { id ->
                            newDocument(pictureTitle, request.sourceApp, lockTitle = namedTitle != null, contentSha256 = hash, id = id)
                        }.also { gallery = it }
                    if (!addOnce(index, 0, document, picture.jpeg, picture.widthPx, picture.heightPx, detect = true)) {
                        ledger.failed(staged.displayName)
                    }
                }
                handled(index)
            }
            onProgress(++done, total)
        }

        // A PDF with nowhere to go but a new document is kept as the PDF it is, and the viewer opens it (M3 3.1, FR-CAP-012).
        // Inserted into a scan, it is drawn page by page as before, because a scan's pages are pictures.
        for ((index, entry) in classified.withIndex()) {
            val (staged, format) = entry
            if (!keptAsPdf(format, request) || ledger.isDone(index)) continue
            val pages = pagesOf.getValue(staged)
            if (pages > 0) {
                val cover = documents.render(staged.file, 0, COVER_DPI, COVER_LONG_EDGE_PX)?.jpeg
                val title = request.title ?: stemOf(staged.displayName)
                // The id is chosen and written down first, so a run stopped as the document was made finds it rather than making two.
                val planned = ledger.openedFor(index)
                // A planned row counts as made only when its file is there. A run stopped during the copy leaves the row with no file, and
                // the import would then report a document that cannot be opened: that row is taken away and made again (R14a-005).
                val existing = planned?.let { repository.document(it) }
                val kept = existing?.takeIf { repository.pdfFile(it.id) != null }
                val cleared = existing == null || kept != null || repository.purge(existing.id).isSuccess
                val created = when {
                    !cleared -> null

                    kept != null -> kept

                    else -> repository.createPdfDocument(
                        title,
                        staged.file,
                        pages,
                        cover,
                        sourceApp = request.sourceApp,
                        contentSha256 = staged.sha256,
                        // A name the person chose (or typed for the import) is kept; `scan_0012` may be replaced by one read from the text.
                        lockTitle = request.title != null || !GeneratedNames.looksGenerated(title),
                        id = planned ?: Ids.document().also { ledger.opened(index, it) },
                    )
                }
                if (created == null) {
                    ledger.failed(staged.displayName)
                    // The pages of a file that was not kept are not read: the count moves on past them.
                    if (pdfText != null) done += pages
                } else {
                    ledger.keptPdf(created.id, pages)
                }
                // Kept is handled: the document holds its own copy, and a stopped text read is caught up at the next start.
                handled(index)
                onProgress(++done, total)
                if (created != null && pdfText != null) {
                    val before = done
                    readText(pdfText, created.id, pages) { read -> onProgress(before + read, total) }
                    done += pages
                    onProgress(done, total)
                }
            }
        }

        for ((index, entry) in classified.withIndex()) {
            val (staged, format) = entry
            if (!format.isDocument || keptAsPdf(format, request) || ledger.isDone(index)) continue
            val pages = counts.getValue(staged)
            if (pages == 0) continue
            // A retry goes on in the document the stopped run made, after the pages it handled.
            var document: DocumentId? = request.target
            val start = ledger.pagesDoneOf(index).coerceIn(0, pages)
            done += start
            if (start > 0) onProgress(done, total)
            // One reader for the file's whole loop: a rasterizer that reopens the file for every page would parse a 200-page PDF 200 times.
            documents.withPages(staged.file) { renderer ->
                for (page in start until pages) {
                    val drawn = renderer.render(page, limits.dpi, limits.pageLongEdgePx)
                    if (drawn == null) {
                        ledger.failed("${staged.displayName} (${page + 1})")
                    } else {
                        val into = document
                            ?: documentOnce(ledger.openedFor(index), { ledger.opened(index, it) }) { id ->
                                newDocument(
                                    request.title ?: stemOf(staged.displayName),
                                    request.sourceApp,
                                    contentSha256 = staged.sha256,
                                    id = id,
                                )
                            }.also { document = it }
                        if (!addOnce(index, page, into, drawn.jpeg, drawn.widthPx, drawn.heightPx, detect = false)) {
                            ledger.failed("${staged.displayName} (${page + 1})")
                        }
                    }
                    ledger.pageDone(index, page + 1)
                    onProgress(++done, total)
                }
            }
            handled(index)
        }

        // A PDF document has no pages for the pipeline to read, so only scans are queued.
        ledger.queue(requester)
        // The files that could not be copied in are named as failed, the same as a file that cannot be read once it is in. When
        // copying stopped because the phone was full they are not unreadable, and the outcome says the phone is full instead. The
        // rest are every file that failed in this run or in an earlier run of this import, and nothing a stopped run left half done.
        val failed = (if (request.noSpace) emptyList() else request.unreadable) + ledger.failed
        val summary = "${request.files.size} files, ${ledger.imported} pages into ${ledger.touched.size} documents, " +
            "${failed.size} failed${if (ledger.resumed) ", resumed" else ""}"
        OsLog.i("Import", summary)
        return ImportOutcome(
            documents = ledger.touched.toList(),
            pagesImported = ledger.imported,
            failed = failed,
            noSpace = request.noSpace,
            checkPages = ledger.checkPages.toList(),
            protectedFiles = ledger.protectedNames.toList(),
        )
    }

    /** True when the file at [path] holds exactly [bytes]: the page a stopped run added is the one this run was about to add. */
    private fun sameBytes(path: String, bytes: ByteArray): Boolean {
        val file = File(path)
        return file.isFile && file.length() == bytes.size.toLong() &&
            runCatching { file.readBytes() }.getOrNull()?.contentEquals(bytes) == true
    }

    /**
     * Reads a kept PDF's text into the index and names it from it (A9-D02), telling [onRead] each page read. A PDF whose text cannot be
     * read stays a PDF that is found by its title; that never fails the import. A cancellation stops the import here, and the text is
     * read again at the next start ([PdfTextIndex.catchUp]).
     */
    private suspend fun readText(index: PdfTextIndex, id: DocumentId, pages: Int, onRead: (Int) -> Unit) {
        try {
            index.index(id) { read, _ -> onRead(read.coerceAtMost(pages)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.w("Import", "a PDF's text was not indexed: ${failure.javaClass.simpleName}")
        }
    }

    /**
     * Sets a picture's crop to the page found in it, when one is found with confidence.
     *
     * A page the detector cannot find keeps no crop, which is the whole picture; the person can still draw one in the
     * review screen. A failure here never fails the import: a page without a crop is a page. An outline that is probably not the
     * page is marked, so the review asks for a look at it rather than the page being kept on the wrong object (S1-D03).
     */
    private suspend fun cropToPage(pageId: PageId, path: String) {
        // A scan or a screenshot is already the page: a detected outline inside it would only cut into it or skew it.
        if (orNull { detector?.fillsFrame(path) } == true) return
        val found = orNull { detector?.detectChecked(path) } ?: return
        val quad = found.detection.quad
        // The page runs to the picture's border (PageBorder, S10): the picture is the page, kept as a scan is.
        if (quad == Quad.FULL && !found.doubtful) return
        // Read and written under the shared recipe lock, as every other change to a page's recipe is: a turn the pipeline settles
        // meanwhile must not be written back over with the recipe read here.
        recipeWrites.withLock {
            val page = repository.page(pageId) ?: return@withLock
            repository.updateRecipe(pageId, page.recipe.copy(quad = quad, capturedQuad = quad))
        }
        if (found.doubtful) repository.setQuality(pageId, QualityFlag.CROP_DOUBTFUL)
    }

    /** [block]'s result, or null when it fails; a cancellation is not a failure and still stops the import. */
    private inline fun <T> orNull(block: () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        null
    }

    /**
     * The document [planned] names when an earlier run of this import made it; otherwise one made by [make] under [planned], or under a
     * new id that [plan] writes down before the document exists. A run stopped as the document was made thus never makes a second.
     */
    private suspend fun documentOnce(
        planned: DocumentId?,
        plan: (DocumentId) -> Unit,
        make: suspend (DocumentId) -> DocumentId,
    ): DocumentId {
        if (planned != null && repository.document(planned) != null) return planned
        val id = planned ?: Ids.document().also(plan)
        return make(id)
    }

    private suspend fun newDocument(
        title: String,
        sourceApp: String?,
        lockTitle: Boolean = true,
        /** The hash of the one file the document is made from (A9-D01), or null when it is made from several or appended to. */
        contentSha256: String? = null,
        id: DocumentId = Ids.document(),
    ): DocumentId =
        // A title that is the file's own name was chosen by the person when they saved it: automatic naming leaves it alone.
        repository.create(
            title = title,
            sourceMode = SourceMode.IMPORT,
            isDraft = false,
            lockTitle = lockTitle,
            sourceApp = sourceApp,
            contentSha256 = contentSha256,
            id = id,
        ).id

    private fun sniff(file: File): ImportFormat = runCatching {
        file.inputStream().use { input ->
            val head = ByteArray(ImportSniffer.HEAD_BYTES)
            val read = input.read(head)
            ImportSniffer.detect(if (read < head.size) head.copyOf(maxOf(read, 0)) else head)
        }
    }.getOrDefault(ImportFormat.UNKNOWN)

    private fun galleryTitle(): String {
        // In the phone's own way of writing a day and a time, as a scan's title is, not "2026-10-26 16:57" (critique 2026-10-26).
        val stamp = app.openscanner.core.common.OsDates.dayMonthClock(app.openscanner.core.common.OsDates.at(now()))
        return "$pictureTitlePrefix $stamp"
    }

    private fun stemOf(name: String): String = name.substringBeforeLast('.').ifBlank { name }

    /** Whether a PDF becomes a PDF document: only when it is not inserted into a scan and the person kept PDFs as they are. */
    private fun keptAsPdf(format: ImportFormat, request: ImportRequest): Boolean =
        format == ImportFormat.PDF && request.target == null && request.pdfs == PdfImportMode.DOCUMENT

    companion object {
        /** The picture on a PDF document's library card: the first page, small enough to draw in a list. Also used for tool results. */
        const val COVER_DPI = 150
        const val COVER_LONG_EDGE_PX = 720
    }
}

/** What to import: files that have already been copied into the app, and where they go. */
data class ImportRequest(
    val files: List<StagedFile>,
    /** An existing document to append to ("Insert from file"), or null to make new ones. */
    val target: DocumentId? = null,
    /** The title for the document made from the pictures, or null for "Imported" and the time. */
    val title: String? = null,
    /** What a PDF becomes: a PDF document (the default), or a scan made of its pages (FR-CAP-012). Ignored for pictures. */
    val pdfs: PdfImportMode = PdfImportMode.DEFAULT,
    /** The label of the app that shared the files in, or null when the person picked them here (Milestone R, R.5). */
    val sourceApp: String? = null,
    /** The names of files the person chose that could not be copied in; they are reported as failed, by name, with the rest. */
    val unreadable: List<String> = emptyList(),
    /** True when copying the files in stopped because the phone ran out of storage: [unreadable] are then not reported as failed. */
    val noSpace: Boolean = false,
)

/**
 * A file copied into the app's own storage, so the import does not depend on a grant that may be revoked. [sha256] is the hash of its
 * bytes, taken while it was copied (A9-D01), or null when it is not known; it is recorded on the document made from this file alone.
 */
data class StagedFile(val file: File, val displayName: String, val sha256: String? = null)

/** How an import went. */
data class ImportOutcome(
    /** The documents that gained pages, in the order they were first touched. */
    val documents: List<DocumentId>,
    val pagesImported: Int,
    /** What could not be imported, by the name the person knows it by. */
    val failed: List<String>,
    /** True when files were left out because the phone ran out of storage, so the screen says the phone is full. */
    val noSpace: Boolean = false,
    /**
     * The pages made from pictures, in order: the import screen opens the crop check on them, as the camera does after a shot
     * (the owner's demand after the 2026-10-31 device pass, where an import went straight to "Imported" with no look at the crop).
     * Pages drawn from a PDF are not here: they are pages edge to edge.
     */
    val checkPages: List<PageId> = emptyList(),
    /** The [failed] files a password protects: the import screen says so beside their names (DT2-022). */
    val protectedFiles: List<String> = emptyList(),
) {
    val isTotalFailure: Boolean get() = pagesImported == 0
}

/** True when a PDF refused for want of a password, or for the one it was given. */
private fun PdfOpenFailure?.needsPassword(): Boolean =
    this == PdfOpenFailure.PASSWORD_REQUIRED || this == PdfOpenFailure.WRONG_PASSWORD

/**
 * How large an imported page may be, by the size of the device (M1 1.12-04).
 *
 * A PDF page is drawn at [dpi], but never beyond [pageLongEdgePx] on its long side: a 300 dpi A4 is 3508 pixels and a poster
 * is far more, and the cap is what a small phone can hold while the pipeline renders, thumbnails and reads it.
 */
data class ImportLimits(val dpi: Int, val pageLongEdgePx: Int, val pictureLongEdgePx: Int) {
    companion object {
        fun of(tier: DeviceTier): ImportLimits = when (tier) {
            DeviceTier.T0_LITE -> ImportLimits(dpi = 300, pageLongEdgePx = 3000, pictureLongEdgePx = 4000)
            DeviceTier.T1_STANDARD -> ImportLimits(dpi = 300, pageLongEdgePx = 3600, pictureLongEdgePx = 6000)
            DeviceTier.T2_FLAGSHIP -> ImportLimits(dpi = 300, pageLongEdgePx = 4800, pictureLongEdgePx = 8000)
        }
    }
}
