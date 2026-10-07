// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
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
) {
    /**
     * Builds (or reuses) the artifact for [spec].
     *
     * @param force bypasses the cache; the size optimizer in Phase 11 uses it while searching.
     */
    suspend fun export(
        document: Document,
        spec: ExportSpec,
        force: Boolean = false,
    ): OsResult<ExportArtifact> = withContext(dispatchers.io) {
        runCatching {
            if (!exporters.supports(spec.format)) {
                return@runCatching OsResult.failure(OsError.Failed("export_format_unavailable"))
            }
            val cacheKey = spec.cacheKey()
            val cached = cachedArtifact(document, spec, cacheKey)
            if (!force && cached != null) return@runCatching OsResult.success(cached)

            val pages = pageSource.pages(document, spec, rendered = PAGES_FROM_RENDERER)
            if (pages.isEmpty()) return@runCatching OsResult.failure(OsError.Failed("export_no_pages"))

            val exporter = exporters.forFormat(spec.format)
            val destination = destinationFor(document, spec, cacheKey)
            val artifact = exporter.export(document, pages, spec, destination)
            OsResult.success(artifact)
        }.fold(
            onSuccess = { it },
            onFailure = { throwable ->
                when (throwable) {
                    is ExportException -> OsResult.failure(OsError.Engine("export", throwable.reasonKey))
                    else -> OsResult.failure(OsError.Failed("export_failed", throwable))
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

    private fun destinationFor(document: Document, spec: ExportSpec, cacheKey: String): String =
        if (spec.format == ExportFormat.JPG) {
            // A directory, because a multi-page JPG export is one file per page.
            fileStore.exportFile("${document.id.value}_$cacheKey", "d").absolutePath
        } else {
            fileStore.exportFile("${document.id.value}_$cacheKey", spec.format.extension).absolutePath
        }

    /** Forgets one document's cached exports; the details sheet's "clear" action calls this. */
    suspend fun invalidate(documentId: DocumentId, prefix: String = "export") {
        // The cache lives under cache/export; clearing it wholesale is cheap and always correct.
        fileStore.clearExportCache()
    }

    private companion object {
        /**
         * Whether the pages should come from the pipeline's renders.
         *
         * False until Phase 5: an export of originals is honest, where an export of empty renders
         * would not be. Flipping this constant is the whole change Phase 5 makes to this class.
         */
        const val PAGES_FROM_RENDERER = false
    }
}
