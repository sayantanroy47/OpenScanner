// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.pdf.BookmarkRemap
import app.openscanner.core.domain.pdf.CompressFit
import app.openscanner.core.domain.pdf.CompressPlanner
import app.openscanner.core.domain.pdf.PdfSizePredictor
import app.openscanner.core.domain.pdf.SizePredictionException
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.ceil

/**
 * One document of a share of several (A10a-010), with the page count the share counts for it. A share's masks index the pages of all its
 * documents together, in the order given, and the count is what places each document's pages among them.
 */
data class SharedDocument(val document: Document, val pageCount: Int)

/**
 * The export pipeline (ARD 13.1).
 *
 * One entry point for share, save and print, so the artifact a user sees in the share sheet is the
 * same file the save writes and the printer receives. The cache is keyed on the spec, which is what
 * makes a repeated share instant and what lets Phase 11 show a size estimate that is the real size.
 *
 * @param renderers resolves a document's pages. Until Phase 5's renderer exists the implementation
 *   reads the originals, which is why `rendered` is a request rather than a promise.
 * @param pdfEditor writes the pages of a PDF document (A4-D3, A4-D4): a page range of it, or a copy compressed to fit a size cap.
 *   Without one a PDF document is sent as its own file, and a range of it is refused rather than ignored.
 * @param documents records the size of the default PDF export on the document, for the Files app (A10-104). Optional, so a test
 *   of the pipeline needs no repository.
 */
class ExportDocument(
    private val exporters: ExporterRegistry,
    private val fileStore: FileStore,
    private val pageSource: PageSource,
    private val dispatchers: AppDispatchers,
    private val optimizer: SizeOptimizer = SizeOptimizer(dispatchers),
    private val pdfEditor: PdfEditor? = null,
    private val documents: DocumentRepository? = null,
) {
    /**
     * Builds (or reuses) the artifact for [spec].
     *
     * With [ExportSpec.maxBytes] set this is "Fit under X" (M1 1.11-07): the optimizer builds the export at one setting
     * after another - quality, then resolution, then one bit per pixel for a PDF - and stops at the first that fits. Each
     * attempt is cached under its own spec, so the winner is already on disk when the search ends. When nothing fits, the
     * smallest attempt is returned with [ExportArtifact.missedCap] true, so the caller can say how close it got.
     *
     * A page that cannot be drawn fails the export with [ExportException.REASON_PAGES_NOT_DRAWN] and its number
     * ([OsError.pagesNotDrawn]); it is never left out in silence (A4c-010).
     *
     * @param force bypasses the cache.
     */
    suspend fun export(
        document: Document,
        spec: ExportSpec,
        force: Boolean = false,
    ): OsResult<ExportArtifact> {
        val result = if (document.kind == DocumentKind.PDF) pdfDocumentExport(document, spec) else scanExport(document, spec, force)
        result.getOrNull()?.let { artifact -> recordSize(document, spec, artifact) }
        return result
    }

    /**
     * The size of the export the Files app serves - the default PDF of the whole document - goes on the document (A10-104). Any
     * other export (a range, a cap, another format) is not that file, so it records nothing.
     */
    private suspend fun recordSize(document: Document, spec: ExportSpec, artifact: ExportArtifact) {
        val repository = documents ?: return
        if (artifact.parts != 1 || spec.copy(filename = null) != ExportSpec(format = ExportFormat.PDF)) return
        repository.setExportSize(document.id, artifact.sizeBytes)
    }

    private suspend fun scanExport(document: Document, spec: ExportSpec, force: Boolean): OsResult<ExportArtifact> {
        val cap = spec.maxBytes ?: return build(document, spec, force)
        val base = spec.copy(maxBytes = null)
        var lastFailure: OsError? = null
        val outcome = try {
            optimizer.fit(base, cap) { attempt ->
                val built = build(document, attempt, force = false)
                built.errorOrNull()?.let { error ->
                    lastFailure = error
                    // A page that cannot be drawn fails every setting the same way: the search stops at once and says which.
                    if (error.endsSearch()) throw SearchStopped(error)
                }
                built.map { it.sizeBytes }
            }
        } catch (stopped: SearchStopped) {
            return OsResult.failure(stopped.error)
        }
        val chosen = when (outcome) {
            is SizeOptimizer.FitOutcome.Fits -> {
                outcome.spec
            }

            is SizeOptimizer.FitOutcome.ClosestAttempt -> {
                // No setting fits the whole document: a PDF is cut into parts that each do, as a form that takes three files
                // under 2 MB wants it, rather than one file over the cap (M1 1.11-07).
                if (spec.format == ExportFormat.PDF) {
                    partsOrNull(document, base, cap, outcome.sizeBytes)?.let { return OsResult.success(it) }
                }
                outcome.spec
            }

            is SizeOptimizer.FitOutcome.Failed -> {
                // The reason the last build gave, not a generic one: "too many pages" says what to change.
                return OsResult.failure(lastFailure ?: OsError.Failed(outcome.reasonKey))
            }
        }
        return build(document, chosen, force = false).map { it.copy(capBytes = cap) }
    }

    /** True for a failure no other setting can change, so a size search should not try the rest. */
    private fun OsError.endsSearch(): Boolean =
        pagesNotDrawn.isNotEmpty() || messageKey == REASON_FORMAT_UNAVAILABLE || messageKey == REASON_MASKED_FORMAT

    /** Ends a size search early with [error]: thrown from an attempt, caught around the search. */
    private class SearchStopped(val error: OsError) : Exception(error.messageKey)

    /** The split search spent [PART_BUILD_BUDGET] builds: the closest single file is offered instead. */
    private class PartBudgetSpent : Exception("the parts search spent its build budget")

    /**
     * [inParts], where a failure to write the parts is not the export's failure: the whole document is then offered at the closest
     * setting, with [ExportArtifact.missedCap] set, as it is when the parts do not fit at all. A cancellation still goes out.
     */
    private suspend fun partsOrNull(document: Document, base: ExportSpec, cap: Long, closestBytes: Long): ExportArtifact? =
        try {
            inParts(document, base, cap, closestBytes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (spent: PartBudgetSpent) {
            OsLog.w("Export", "parts of ${base.format.id}: no count fitted within $PART_BUILD_BUDGET builds")
            null
        } catch (failure: Exception) {
            OsLog.e("Export", "parts of ${base.format.id} could not be written", failure)
            null
        }

    /**
     * The pages of [base] as the fewest consecutive parts that each fit under [cap], in a folder of PDFs named "… (1 of 3)", or
     * null when no part count tried fits (a single page over the cap, say).
     *
     * The search is bounded (A4c-011). The count to try is estimated from [closestBytes], the smallest the whole document came to:
     * a document twice the cap needs at least two parts. That count and the next are tried, no others, and all of it is held to
     * [PART_BUILD_BUDGET] builds. The part files a count that did not fit built are removed, so a failed search leaves no
     * half-sets in the cache.
     */
    private suspend fun inParts(document: Document, base: ExportSpec, cap: Long, closestBytes: Long): ExportArtifact? {
        val pages = base.pageIndices(document.pageCount)
        if (pages.size < 2) return null
        val most = minOf(pages.size, MAX_PARTS)
        val estimate = ceil(closestBytes.toDouble() / (cap * PART_FIT_MARGIN)).toInt().coerceIn(2, most)
        var builds = 0
        for (count in listOf(estimate, estimate + 1).filter { it <= most }.distinct()) {
            val chunks = pages.chunked((pages.size + count - 1) / count)
            // A count can come out smaller than asked (5 pages in 4 parts of 2): it is then the next count, already tried or not.
            if (chunks.size != count) continue
            val built = HashSet<String>()
            val parts = ArrayList<ExportArtifact>()
            var kept = false
            // Each part starts its search at the setting the part before it fitted at: parts of one document are alike, so most
            // take one build, and the set reads as one document rather than parts at different qualities.
            var start = base
            try {
                for (chunk in chunks) {
                    val spec = start.copy(pageRange = PageRange.Span(chunk.first() + 1, chunk.last() + 1))
                    val fit = optimizer.fit(spec, cap) { attempt ->
                        if (builds >= PART_BUILD_BUDGET) throw PartBudgetSpent()
                        builds++
                        build(document, attempt, force = false).map { artifact ->
                            built += artifact.path
                            artifact.sizeBytes
                        }
                    }
                    if (fit !is SizeOptimizer.FitOutcome.Fits) break
                    parts += build(document, fit.spec, force = false).getOrNull() ?: break
                    start = fit.spec
                }
                if (parts.size != chunks.size) continue
                kept = true
                return withContext(dispatchers.io) { partsFolder(document, base, cap, pages.size, parts) }
            } finally {
                // A count that did not fit leaves nothing behind; the files of the one that did stay cached for a retry.
                if (!kept) withContext(dispatchers.io + NonCancellable) { built.forEach { File(it).deleteRecursively() } }
            }
        }
        return null
    }

    /** The [parts] copied into one folder that appears whole or not at all, as a multi-page JPG does. */
    private fun partsFolder(document: Document, base: ExportSpec, cap: Long, pageCount: Int, parts: List<ExportArtifact>): ExportArtifact {
        val name = FilenameTemplate.resolve(base.filename ?: FilenameTemplate.DEFAULT, document, pageCount)
        val key = parts.joinToString("|") { it.path }.hashCode().toUInt().toString(PART_KEY_RADIX)
        val folder = fileStore.exportFile("${document.id.value}_parts_$key", "d")
        AtomicDirectory.write(folder) { staging ->
            parts.forEachIndexed { index, part ->
                File(part.path).copyTo(
                    File(staging, FilenameTemplate.partName(name, index, parts.size, ExportFormat.PDF)),
                    overwrite = true,
                )
            }
        }
        return ExportArtifact(
            path = folder.absolutePath,
            format = ExportFormat.PDF,
            mimeType = ExportFormat.PDF.mimeType,
            sizeBytes = parts.sumOf { it.sizeBytes },
            displayName = FilenameTemplate.withExtension(name, ExportFormat.PDF),
            capBytes = cap,
            parts = parts.size,
        )
    }

    /**
     * Several documents as one PDF (A10a-010): each document is exported as a PDF at [spec] (its own pages, text layer and size), and the
     * results are assembled in the order given, with an outline entry per document. [nameSuffix] follows the first document's name
     * ("Invoice and 4 more") and is part of the file's name and title.
     *
     * A size cap is met as a single document's is: the search runs over the combined file at each setting, and the closest setting is
     * kept when none fits. A document that cannot be exported fails the whole combine, and no combined file is left in the cache.
     */
    suspend fun exportCombined(
        documents: List<SharedDocument>,
        spec: ExportSpec,
        nameSuffix: String = "",
        force: Boolean = false,
    ): OsResult<ExportArtifact> {
        if (documents.isEmpty()) return failed("export_no_pages")
        if (spec.format != ExportFormat.PDF) return failed("export_failed")
        val cap = spec.maxBytes ?: return combinedAt(documents, spec.copy(maxBytes = null), nameSuffix, force)
        val base = spec.copy(maxBytes = null)
        var lastFailure: OsError? = null
        val outcome = try {
            optimizer.fit(base, cap) { attempt ->
                val built = combinedAt(documents, attempt, nameSuffix, force = false)
                built.errorOrNull()?.let { error ->
                    lastFailure = error
                    if (error.endsSearch()) throw SearchStopped(error)
                }
                built.map { it.sizeBytes }
            }
        } catch (stopped: SearchStopped) {
            return OsResult.failure(stopped.error)
        }
        val chosen = when (outcome) {
            is SizeOptimizer.FitOutcome.Fits -> combinedAt(documents, outcome.spec, nameSuffix, force = false)
            is SizeOptimizer.FitOutcome.ClosestAttempt -> combinedAt(documents, outcome.spec, nameSuffix, force = false)
            is SizeOptimizer.FitOutcome.Failed -> return OsResult.failure(lastFailure ?: OsError.Failed(outcome.reasonKey))
        }
        return chosen.map { it.copy(capBytes = cap) }
    }

    /** The combined file at exactly [spec], with no size search: each document's export, assembled in order. */
    private suspend fun combinedAt(
        documents: List<SharedDocument>,
        spec: ExportSpec,
        nameSuffix: String,
        force: Boolean,
    ): OsResult<ExportArtifact> = withContext(dispatchers.io) {
        ensureActive()
        val editor = pdfEditor ?: return@withContext failed("export_failed")
        val sources = ArrayList<PdfSource>(documents.size)
        val bookmarks = ArrayList<PdfBookmark>(documents.size)
        val identities = ArrayList<String>(documents.size)
        var maskOffset = 0
        var outputPages = 0
        for (shared in documents) {
            val exported = export(shared.document, partSpec(spec, maskOffset, shared.pageCount), force = force)
            val artifact = exported.getOrNull()
                ?: return@withContext OsResult.failure(exported.errorOrNull() ?: OsError.Failed("export_failed"))
            // Each part is read back before it is joined: its page count is the file's own, and a file that will not open is a failure.
            val info = when (val opened = editor.inspect(artifact.path, password = null)) {
                is PdfOpenResult.Opened -> opened.info
                PdfOpenResult.PasswordRequired, PdfOpenResult.WrongPassword -> return@withContext failed(REASON_PDF_PROTECTED)
                is PdfOpenResult.Unreadable -> return@withContext failed(opened.reasonKey)
            }
            // A rewrite would drop an owner password's restrictions, as a page range of such a file would (see pdfDocumentExport).
            if (info.encrypted) return@withContext failed(REASON_PDF_PROTECTED)
            sources +=
                PdfSource(artifact.path, null, info.pages.indices.map { PdfSourcePage(index = it, rotation = info.pages[it].rotation) })
            bookmarks += PdfBookmark(shared.document.title, outputPages, 0)
            identities += "${artifact.path}#${artifact.sizeBytes}"
            maskOffset += shared.pageCount
            outputPages += info.pageCount
        }
        val first = documents.first().document
        // The key names each part's file, which already names its document, its title and its settings, and the order they are in.
        val key = spec.cacheKey(identities.joinToString("|") + "|" + nameSuffix)
        val name = FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, first, documents.sumOf { it.pageCount }) + nameSuffix
        val target = fileStore.exportFile("${first.id.value}_combined_$key", "pdf")
        if (!force && target.isFile && target.length() > 0) return@withContext OsResult.success(pdfArtifact(target, name, null))
        val written = try {
            editor.assemble(
                PdfAssembly(destination = target.absolutePath, title = name, sources = sources.toList(), bookmarks = bookmarks.toList()),
            )
        } catch (cancelled: CancellationException) {
            target.delete()
            throw cancelled
        } catch (failure: Exception) {
            OsLog.e("Export", "combined PDF could not be written", failure)
            PdfWriteResult.Failed("export_failed")
        }
        when (written) {
            is PdfWriteResult.Written -> {
                OsResult.success(pdfArtifact(File(written.path), name, null))
            }

            is PdfWriteResult.Failed -> {
                // A combined file that did not finish is not left where a later share could take it for a whole one.
                target.delete()
                OsLog.w("Export", "combined PDF not written: ${written.reasonKey}")
                failed(written.reasonKey)
            }
        }
    }

    /**
     * Several documents as separate files, handed on as one set in a folder (A10a-010, "Separate files"). Each document is exported at
     * [spec] as its own file, under the same settings; a document whose export is itself a set of files (a JPG's pages, a PDF cut to a
     * size) contributes each of them, named after the document. The set is copied on each call, which costs only the copy, because
     * each document's own export is cached.
     */
    suspend fun exportSeparate(documents: List<SharedDocument>, spec: ExportSpec, force: Boolean = false): OsResult<ExportArtifact> {
        if (documents.isEmpty()) return failed("export_no_pages")
        val made = ArrayList<ExportArtifact>(documents.size)
        var maskOffset = 0
        for (shared in documents) {
            val exported = export(shared.document, partSpec(spec, maskOffset, shared.pageCount), force = force)
            made += exported.getOrNull() ?: return OsResult.failure(exported.errorOrNull() ?: OsError.Failed("export_failed"))
            maskOffset += shared.pageCount
        }
        return withContext(dispatchers.io) {
            ensureActive()
            val key = spec.cacheKey(made.joinToString("|") { "${it.path}#${it.sizeBytes}" })
            val folder = fileStore.exportFile("${documents.first().document.id.value}_set_$key", "d")
            val names = HashSet<String>()
            var copied = 0
            try {
                AtomicDirectory.write(folder) { staging ->
                    for (artifact in made) {
                        val source = File(artifact.path)
                        if (source.isDirectory) {
                            // Its files keep their order within the document, and each name starts with the document's own name.
                            val stem = artifact.displayName.substringBeforeLast('.', artifact.displayName)
                            source.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }.forEach { file ->
                                // A page file is already named after the document ("Lease_001.jpg", "Lease (1 of 3).pdf"): the name
                                // was "Lease - Lease_001.jpg", twice the length, which a long title took past what a file name holds.
                                val named = if (file.name.startsWith(stem)) file.name else "$stem - ${file.name}"
                                file.copyTo(File(staging, uniqueIn(names, named)), overwrite = true)
                                copied++
                            }
                        } else {
                            source.copyTo(File(staging, uniqueIn(names, artifact.displayName)), overwrite = true)
                            copied++
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A set that could not be copied is not handed on whole: the caller says the export failed.
                OsLog.e("Export", "set of files could not be written", failure)
                return@withContext failed("export_failed")
            }
            OsResult.success(
                ExportArtifact(
                    path = folder.absolutePath,
                    format = spec.format,
                    mimeType = spec.format.mimeType,
                    sizeBytes = made.sumOf { it.sizeBytes },
                    displayName = made.first().displayName,
                    capBytes = spec.maxBytes,
                    parts = copied,
                ),
            )
        }
    }

    /** [spec] for one document of a share of several: every page of it, the masks that fall on its pages, and no page range or leave-out. */
    private fun partSpec(spec: ExportSpec, maskOffset: Int, pageCount: Int): ExportSpec = spec.copy(
        pageRange = PageRange.All,
        skipPages = emptySet(),
        masks = spec.masks.filter { it.pageIndex in maskOffset until maskOffset + pageCount }
            .map { PageMask(it.pageIndex - maskOffset, it.regions) },
    )

    /** [name], or the first of "name (2)", "name (3)" and so on that [taken] does not hold yet; the name is added to [taken]. */
    private fun uniqueIn(taken: MutableSet<String>, name: String): String {
        if (taken.add(name)) return name
        val stem = name.substringBeforeLast('.', name)
        val extension = if (stem == name) "" else name.substring(stem.length)
        var number = 2
        while (true) {
            val candidate = "$stem ($number)$extension"
            if (taken.add(candidate)) return candidate
            number++
        }
    }

    private companion object {
        /** More parts than this is not a document any form would take. */
        const val MAX_PARTS = 10
        const val PART_KEY_RADIX = 36

        /** Every build the split search may make, across its counts and parts (A4c-011): a minute of encoding, not ten. */
        const val PART_BUILD_BUDGET = 24

        /** The share of the cap a part is planned to fill, as SizeOptimizer's own safety margin. */
        const val PART_FIT_MARGIN = 0.96

        /** The most rungs below the predicted one a capped PDF document's copy steps down when the written file misses the cap. */
        const val PDF_STEP_DOWNS = 2

        const val REASON_FORMAT_UNAVAILABLE = "export_format_unavailable"

        /** A masked copy asked for in a format that carries text or originals, which the masks cannot black out. */
        const val REASON_MASKED_FORMAT = "export_masked_format"

        /** The formats made from what a person can correct outside the page renders (the text, the table cells): never from the cache. */
        val ALWAYS_FRESH = setOf(ExportFormat.TXT, ExportFormat.XLSX, ExportFormat.CSV)

        /** The formats a masked copy can be: the ones made of the (masked) page pictures alone. */
        val MASKABLE_FORMATS = setOf(ExportFormat.PDF, ExportFormat.JPG, ExportFormat.PNG, ExportFormat.ZIP, ExportFormat.LONG_IMAGE)

        /** A PDF document exported as another format. */
        const val REASON_PDF_FORMAT = "export_pdf_document_format"

        /** A page range of a PDF document asked of a pipeline with no PDF writer. */
        const val REASON_PDF_RANGE_UNAVAILABLE = "export_pdf_range_unavailable"

        /**
         * A page range or a smaller copy of a password-protected PDF document: writing either would drop the protection, and the
         * export holds no password, so it is refused (the PDF tools refuse the same rewrite).
         */
        const val REASON_PDF_PROTECTED = "export_pdf_protected"
    }

    /** One export at exactly [spec]. */
    private suspend fun build(
        document: Document,
        spec: ExportSpec,
        force: Boolean,
    ): OsResult<ExportArtifact> = withContext(dispatchers.io) {
        // "Fit under X" builds one candidate after another; a search the person has left stops before the next build starts.
        ensureActive()
        runCatching {
            if (!exporters.supports(spec.format)) {
                return@runCatching OsResult.failure(OsError.Failed(REASON_FORMAT_UNAVAILABLE))
            }
            // A mask blacks out pictures. A format written from the recognised text or the originals (TXT, the office formats, the
            // tables, evidence) would carry exactly what was masked, so a masked copy in one of them is refused (A4a-001).
            if (spec.masks.isNotEmpty() && spec.format !in MASKABLE_FORMATS) {
                return@runCatching OsResult.failure(OsError.Failed(REASON_MASKED_FORMAT))
            }
            // The title is in the key because a PDF carries it: a renamed document must not be shared under its old name.
            val cacheKey = spec.cacheKey(pageSource.contentKey(document, spec) + "|" + document.title)
            // The text of a document is not in the page renders its key is made of, and a person can correct it between
            // two exports, so a text export is always made fresh: it is small, and a stale one would be a wrong answer. The same
            // holds for the tables: a cell corrected in the table view is saved beside the page, not in its render or its text, so a
            // workbook or CSV from the cache would still hold the cell as it was before the correction.
            val cached = if (spec.format in ALWAYS_FRESH) null else cachedArtifact(document, spec, cacheKey)
            if (!force && cached != null) return@runCatching OsResult.success(cached)

            // A text export reads the pages' text, not their pictures: it waits for no render, and loses no page to a failed one.
            val pages = pageSource.pages(document, spec, rendered = spec.format != ExportFormat.TXT)
            if (pages.isEmpty()) return@runCatching OsResult.failure(OsError.Failed("export_no_pages"))

            // Whatever a process killed in the middle of an export left beside the others.
            fileStore.exportFile("sweep", "tmp").parentFile?.let(AtomicDirectory::sweep)

            val exporter = exporters.forFormat(spec.format)
            val destination = destinationFor(document, spec, cacheKey)
            val artifact = exporter.export(document, pages, spec, destination)
            // The format and the sizes, for the diagnostics log; the document's name is not part of it (M1 1.25-02).
            OsLog.i("Export", "${spec.format.id}: ${pages.size} pages, ${artifact.sizeBytes} bytes")
            OsResult.success(artifact.copy(effectiveSpec = spec))
        }.fold(
            onSuccess = { it },
            onFailure = { throwable ->
                // A cancelled export is not a failed one: the cancellation must reach the coroutine that cancelled it.
                if (throwable is CancellationException) throw throwable
                when (throwable) {
                    is ExportException -> {
                        OsLog.w("Export", "${spec.format.id} refused: ${throwable.reasonKey}")
                        // The exception goes with the error, so the sheet can read the pages it names (OsError.pagesNotDrawn).
                        OsResult.failure(OsError.Engine("export", throwable.reasonKey, throwable))
                    }

                    else -> {
                        OsLog.e("Export", "${spec.format.id} failed", throwable)
                        OsResult.failure(OsError.Failed("export_failed", throwable))
                    }
                }
            },
        )
    }

    /**
     * The artifact for a spec if it is already on disk.
     *
     * A JPG export is a directory, so the check is "does the expected path exist and is it
     * non-empty", not "is there a file".
     */
    private fun cachedArtifact(
        document: Document,
        spec: ExportSpec,
        cacheKey: String,
    ): ExportArtifact? {
        val path = destinationFor(document, spec, cacheKey)
        val file = File(path)
        val exists = if (spec.format.isPageFolder) {
            file.isDirectory && file.listFiles()?.isNotEmpty() == true
        } else {
            file.isFile && file.length() > 0
        }
        if (!exists) return null
        // The name a fresh export gets, so a cached one is not shared under the template's own text (the tokens are filled in here too).
        val displayName = FilenameTemplate.resolve(
            spec.filename ?: FilenameTemplate.DEFAULT,
            document,
            spec.pageIndices(document.pageCount).size,
        )
        return ExportArtifact(
            path = file.absolutePath,
            format = spec.format,
            mimeType = spec.format.mimeType,
            sizeBytes = if (file.isDirectory) {
                file.listFiles()?.sumOf { it.length() } ?: 0
            } else {
                file.length()
            },
            displayName = FilenameTemplate.withExtension(displayName, spec.format),
            // The cache is keyed on the spec, so a cached file was built at exactly this spec.
            effectiveSpec = spec,
        )
    }

    /**
     * A PDF document as an export. A PDF document has no pages to render: it is its file. The whole file at no cap is sent as that
     * file, copied into the export cache, where the share sheet's provider serves files from, under a name that changes when the
     * file does, so an edited PDF is never shared from a stale copy.
     *
     * A page range is written as a PDF of those pages (A4-D4), and a size cap the file is over is met by compressing it with the PDF
     * tools' own target-size search (A4-D3, [CompressPlanner]); the cap is reported missed only when the smallest setting cannot
     * reach it. Paper size and the text layer do not apply to a PDF document: its pages and its text are its own.
     */
    private suspend fun pdfDocumentExport(document: Document, spec: ExportSpec): OsResult<ExportArtifact> =
        withContext(dispatchers.io) {
            ensureActive()
            if (spec.format != ExportFormat.PDF) return@withContext failed(REASON_PDF_FORMAT)
            // A mask blacks out pictures of scanned pages. A PDF document is sent as its own file, which the masks would not touch, so a
            // masked copy of one is refused rather than sent unmasked (A4a-001).
            if (spec.masks.isNotEmpty()) return@withContext failed(REASON_MASKED_FORMAT)
            val original = fileStore.pdfOriginal(document.id)
            if (!original.isFile) return@withContext failed("export_no_pages")
            val cap = spec.maxBytes
            val stamp = "${document.id.value}_original_${original.lastModified()}_${original.length()}"
            val wholeRange = spec.pageRange == PageRange.All && spec.skipPages.isEmpty()
            if (wholeRange && (cap == null || original.length() <= cap)) {
                return@withContext OsResult.success(wholeFile(document, spec, original, stamp, cap))
            }
            val editor = pdfEditor ?: return@withContext if (wholeRange) {
                OsResult.success(wholeFile(document, spec, original, stamp, cap))
            } else {
                failed(REASON_PDF_RANGE_UNAVAILABLE)
            }
            val info = when (val opened = editor.inspect(original.absolutePath, password = null)) {
                is PdfOpenResult.Opened -> opened.info
                PdfOpenResult.PasswordRequired, PdfOpenResult.WrongPassword -> return@withContext failed(REASON_PDF_PROTECTED)
                is PdfOpenResult.Unreadable -> return@withContext failed(opened.reasonKey)
            }
            // A file with only an owner password opens, but a rewrite would drop its restrictions: refused as the tools refuse it.
            if (info.encrypted) return@withContext failed(REASON_PDF_PROTECTED)
            val pages = spec.pageIndices(info.pageCount)
            if (pages.isEmpty()) return@withContext failed("export_no_pages")
            val source = PdfSource(
                original.absolutePath,
                null,
                pages.map { PdfSourcePage(index = it, rotation = info.pages[it].rotation) },
            )
            val name = FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size)
            val every = pages.size == info.pageCount
            // The pages are in the key, so two ranges of one file are two cached files, and an edit of the file changes the stamp.
            val key = if (every) stamp else "${stamp}_${pages.joinToString(",").hashCode().toUInt().toString(PART_KEY_RADIX)}"
            val plain = if (every) {
                original
            } else {
                written(editor, document, info, source, pages, key, compression = null) ?: return@withContext failed("export_failed")
            }
            if (cap == null || plain.length() <= cap) {
                return@withContext OsResult.success(pdfArtifact(cached(plain, key), name, cap))
            }
            smallerCopy(editor, document, info, source, pages, key, cap, plain)
                ?.let { OsResult.success(pdfArtifact(it, name, cap)) }
                ?: failed("export_failed")
        }

    /**
     * The smallest honest copy under [cap]: the best compression the size search predicts to fit, written, and stepped down a
     * rung or two when the written file still misses (a prediction is within 15 %, not exact). When nothing fits, the smallest
     * file made, which is never larger than [plain].
     */
    private suspend fun smallerCopy(
        editor: PdfEditor,
        document: Document,
        info: PdfInfo,
        source: PdfSource,
        pages: List<Int>,
        key: String,
        cap: Long,
        plain: File,
    ): File? {
        // Measured in a scratch folder whose name the cache sweep takes if the process dies mid-way.
        val measuring = fileStore.exportFile("${document.id.value}_measure_${UUID.randomUUID()}", "tmp")
        val predictor = PdfSizePredictor(editor, measuring)
        val fit: CompressFit = try {
            CompressPlanner.fit(cap) { setting -> predictor.predict(source, document.title, setting) }
        } catch (error: SizePredictionException) {
            OsLog.w("Export", "PDF size prediction failed: ${error.reasonKey}")
            return null
        } finally {
            measuring.deleteRecursively()
        }
        val ladder = CompressPlanner.LADDER
        val start = ladder.indexOf(fit.setting)
        // Only a predicted fit steps down: a closest setting is already the smallest the ladder reaches.
        val tries = if (fit is CompressFit.Fits && start >= 0) {
            ladder.subList(start, minOf(ladder.size, start + 1 + PDF_STEP_DOWNS))
        } else {
            listOf(fit.setting)
        }
        var smallest = plain
        val made = ArrayList<File>()
        for (setting in tries) {
            val copy = written(editor, document, info, source, pages, "${key}_${setting.key()}", setting) ?: break
            made += copy
            if (copy.length() < smallest.length()) smallest = copy
            if (copy.length() <= cap) break
        }
        // The copies that were not the answer are not kept in the cache.
        made.filter { it != smallest }.forEach { it.delete() }
        return if (smallest == plain) cached(plain, key) else smallest
    }

    /** The pages of [source] written as a PDF in the export cache under [key], or reused from it; null when the write failed. */
    private suspend fun written(
        editor: PdfEditor,
        document: Document,
        info: PdfInfo,
        source: PdfSource,
        pages: List<Int>,
        key: String,
        compression: PdfCompression?,
    ): File? {
        // The title is in the name because the written file carries it: a renamed document must not be shared from a copy that still
        // says its old title (A4a-010), as a scan's export is keyed on its title too.
        val titled = "${key}_${document.title.hashCode().toUInt().toString(PART_KEY_RADIX)}"
        val target = fileStore.exportFile(titled, "pdf")
        if (target.isFile && target.length() > 0) return target
        val assembly = PdfAssembly(
            destination = target.absolutePath,
            title = document.title,
            sources = listOf(source),
            bookmarks = BookmarkRemap.remap(info.bookmarks, pages.withIndex().associate { (place, page) -> page to place }),
            compression = compression,
        )
        return when (val result = editor.assemble(assembly)) {
            is PdfWriteResult.Written -> {
                File(result.path)
            }

            is PdfWriteResult.Failed -> {
                OsLog.w("Export", "PDF document pages not written: ${result.reasonKey}")
                null
            }
        }
    }

    /** The document's whole file, copied into the export cache as it is. */
    private suspend fun wholeFile(document: Document, spec: ExportSpec, original: File, stamp: String, cap: Long?): ExportArtifact {
        val name = FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, document.pageCount)
        return pdfArtifact(cached(original, stamp), name, cap)
    }

    /**
     * [file] as a file of the export cache: itself when it is one already, otherwise a copy under [key]. Written whole or not at
     * all: a copy cut short by a failure would otherwise be taken for a finished one, because the length check is the only test a
     * cached copy has to pass.
     */
    private suspend fun cached(file: File, key: String): File {
        val copy = fileStore.exportFile(key, "pdf")
        if (copy.absolutePath == file.absolutePath) return file
        if (!copy.isFile || copy.length() != file.length()) {
            AtomicFile.write(copy) { temp -> file.copyTo(temp, overwrite = true) }
        }
        return copy
    }

    private fun pdfArtifact(file: File, name: String, cap: Long?): ExportArtifact = ExportArtifact(
        path = file.absolutePath,
        format = ExportFormat.PDF,
        mimeType = ExportFormat.PDF.mimeType,
        sizeBytes = file.length(),
        displayName = FilenameTemplate.withExtension(name, ExportFormat.PDF),
        capBytes = cap,
    )

    private fun <T> failed(reasonKey: String): OsResult<T> = OsResult.failure(OsError.Failed(reasonKey))

    /** A short, stable name for a compression setting, for a cache file name. */
    private fun PdfCompression.key(): String = "${maxDpi}_${jpegQuality}_${colorMode.code}"

    private fun destinationFor(document: Document, spec: ExportSpec, cacheKey: String): String =
        if (spec.format.isPageFolder) {
            // A directory, because a multi-page JPG or PNG export is one file per page.
            fileStore.exportFile("${document.id.value}_$cacheKey", "d").absolutePath
        } else {
            fileStore.exportFile("${document.id.value}_$cacheKey", spec.format.extension).absolutePath
        }

    /**
     * Forgets one document's cached exports (every export name starts with the document's id), leaving other documents' exports
     * in place. A bulk export's undo, and a scan the person chose not to keep, call this.
     */
    suspend fun invalidate(documentId: DocumentId) {
        fileStore.deleteExportsOf(documentId)
    }
}
