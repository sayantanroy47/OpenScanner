// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * The export pipeline (ARD 13.1).
 *
 * One entry point for share, save and print, so the artifact a user sees in the share sheet is the
 * same file the save writes and the printer receives. The cache is keyed on the spec, which is what
 * makes a repeated share instant and what lets Phase 11 show a size estimate that is the real size.
 *
 * @param renderers resolves a document's pages. Until Phase 5's renderer exists the implementation
 *   reads the originals, which is why `rendered` is a request rather than a promise.
 */
class ExportDocument(
    private val exporters: ExporterRegistry,
    private val fileStore: FileStore,
    private val pageSource: PageSource,
    private val dispatchers: AppDispatchers,
    private val optimizer: SizeOptimizer = SizeOptimizer(dispatchers),
) {
    /**
     * Builds (or reuses) the artifact for [spec].
     *
     * With [ExportSpec.maxBytes] set this is "Fit under X" (M1 1.11-07): the optimizer builds the export at one setting
     * after another - quality, then resolution, then one bit per pixel for a PDF - and stops at the first that fits. Each
     * attempt is cached under its own spec, so the winner is already on disk when the search ends. When nothing fits, the
     * smallest attempt is returned with [ExportArtifact.missedCap] true, so the caller can say how close it got.
     *
     * @param force bypasses the cache.
     */
    suspend fun export(
        document: Document,
        spec: ExportSpec,
        force: Boolean = false,
    ): OsResult<ExportArtifact> {
        val cap = spec.maxBytes ?: return build(document, spec, force)
        val base = spec.copy(maxBytes = null)
        val outcome = optimizer.fit(base, cap) { attempt ->
            build(document, attempt, force = false).map { it.sizeBytes }
        }
        val chosen = when (outcome) {
            is SizeOptimizer.FitOutcome.Fits -> {
                outcome.spec
            }

            is SizeOptimizer.FitOutcome.ClosestAttempt -> {
                // No setting fits the whole document: a PDF is cut into parts that each do, as a form that takes three files
                // under 2 MB wants it, rather than one file over the cap (M1 1.11-07).
                if (spec.format == ExportFormat.PDF) inParts(document, base, cap)?.let { return OsResult.success(it) }
                outcome.spec
            }

            is SizeOptimizer.FitOutcome.Failed -> {
                return OsResult.failure(OsError.Failed(outcome.reasonKey))
            }
        }
        return build(document, chosen, force = false).map { it.copy(capBytes = cap) }
    }

    /**
     * The pages of [base] as the fewest consecutive parts that each fit under [cap], in a folder of PDFs named "… (1 of 3)", or
     * null when even [MAX_PARTS] parts do not fit (a single page over the cap, say).
     */
    private suspend fun inParts(document: Document, base: ExportSpec, cap: Long): ExportArtifact? {
        val pages = base.pageRange.indices(document.pageCount)
        if (pages.size < 2) return null
        for (count in 2..minOf(pages.size, MAX_PARTS)) {
            val chunks = pages.chunked((pages.size + count - 1) / count)
            val parts = ArrayList<ExportArtifact>()
            for (chunk in chunks) {
                val spec = base.copy(pageRange = PageRange.Span(chunk.first() + 1, chunk.last() + 1))
                val fit = optimizer.fit(spec, cap) { attempt ->
                    build(document, attempt, force = false).map { it.sizeBytes }
                }
                if (fit !is SizeOptimizer.FitOutcome.Fits) break
                parts += build(document, fit.spec, force = false).getOrNull() ?: break
            }
            if (parts.size != chunks.size) continue
            return withContext(dispatchers.io) {
                val name =
                    base.filename?.let { FilenameTemplate.sanitise(it) } ?: FilenameTemplate.sanitise(document.title)
                val key = parts.joinToString("|") { it.path }.hashCode().toUInt().toString(PART_KEY_RADIX)
                val folder = fileStore.exportFile("${document.id.value}_parts_$key", "d").apply {
                    deleteRecursively()
                    mkdirs()
                }
                parts.forEachIndexed { index, part ->
                    java.io.File(part.path).copyTo(
                        java.io.File(folder, FilenameTemplate.partName(name, index, parts.size, ExportFormat.PDF)),
                        overwrite = true,
                    )
                }
                ExportArtifact(
                    path = folder.absolutePath,
                    format = ExportFormat.PDF,
                    mimeType = ExportFormat.PDF.mimeType,
                    sizeBytes = parts.sumOf { it.sizeBytes },
                    displayName = FilenameTemplate.withExtension(name, ExportFormat.PDF),
                    capBytes = cap,
                    parts = parts.size,
                )
            }
        }
        return null
    }

    private companion object {
        /** More parts than this is not a document any form would take. */
        const val MAX_PARTS = 10
        const val PART_KEY_RADIX = 36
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
                return@runCatching OsResult.failure(OsError.Failed("export_format_unavailable"))
            }
            // A PDF document has no pages to render: it is its file. It is sent as that file, so an imported or migrated PDF can be
            // shared and sent to a destination like a scan; another format would need its pages drawn, which is not offered yet.
            if (document.kind == DocumentKind.PDF) return@runCatching pdfDocumentArtifact(document, spec)
            // The title is in the key because a PDF carries it: a renamed document must not be shared under its old name.
            val cacheKey = spec.cacheKey(pageSource.contentKey(document, spec) + "|" + document.title)
            // The text of a document is not in the page renders its key is made of, and a person can correct it between
            // two exports, so a text export is always made fresh: it is small, and a stale one would be a wrong answer.
            val cached = if (spec.format == ExportFormat.TXT) null else cachedArtifact(document, spec, cacheKey)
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
            OsResult.success(artifact)
        }.fold(
            onSuccess = { it },
            onFailure = { throwable ->
                // A cancelled export is not a failed one: the cancellation must reach the coroutine that cancelled it.
                if (throwable is CancellationException) throw throwable
                when (throwable) {
                    is ExportException -> {
                        OsLog.w("Export", "${spec.format.id} refused: ${throwable.reasonKey}")
                        OsResult.failure(OsError.Engine("export", throwable.reasonKey))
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
        val file = java.io.File(path)
        val exists = if (spec.format == ExportFormat.JPG) {
            file.isDirectory && file.listFiles()?.isNotEmpty() == true
        } else {
            file.isFile && file.length() > 0
        }
        if (!exists) return null
        val displayName = spec.filename?.let { FilenameTemplate.sanitise(it) }
            ?: FilenameTemplate.sanitise(document.title)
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
        )
    }

    /**
     * A PDF document's own file as the artifact. It is copied into the export cache, where the share sheet's provider serves files
     * from, under a name that changes when the file does, so an edited PDF is never shared from a stale copy.
     */
    private fun pdfDocumentArtifact(document: Document, spec: ExportSpec): OsResult<ExportArtifact> {
        if (spec.format != ExportFormat.PDF) return OsResult.failure(OsError.Failed("export_pdf_document_format"))
        val original = fileStore.pdfOriginal(document.id)
        if (!original.isFile) return OsResult.failure(OsError.Failed("export_no_pages"))
        val copy = fileStore.exportFile("${document.id.value}_original_${original.lastModified()}_${original.length()}", "pdf")
        if (!copy.isFile || copy.length() != original.length()) {
            copy.parentFile?.mkdirs()
            original.copyTo(copy, overwrite = true)
        }
        val name = spec.filename?.let { FilenameTemplate.sanitise(it) } ?: FilenameTemplate.sanitise(document.title)
        return OsResult.success(
            ExportArtifact(
                path = copy.absolutePath,
                format = ExportFormat.PDF,
                mimeType = ExportFormat.PDF.mimeType,
                sizeBytes = copy.length(),
                displayName = FilenameTemplate.withExtension(name, ExportFormat.PDF),
            ),
        )
    }

    private fun destinationFor(document: Document, spec: ExportSpec, cacheKey: String): String =
        if (spec.format == ExportFormat.JPG) {
            // A directory, because a multi-page JPG export is one file per page.
            fileStore.exportFile("${document.id.value}_$cacheKey", "d").absolutePath
        } else {
            fileStore.exportFile("${document.id.value}_$cacheKey", spec.format.extension).absolutePath
        }

    /**
     * Forgets one document's cached exports (every export name starts with the document's id), leaving other documents' exports
     * in place. A bulk export's undo, and a scan the person chose not to keep, call this.
     */
    suspend fun invalidate(documentId: DocumentId, prefix: String = "export") {
        fileStore.deleteExportsOf(documentId)
    }
}
