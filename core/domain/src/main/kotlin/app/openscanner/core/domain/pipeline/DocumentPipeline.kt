// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.Page
import app.openscanner.core.model.ProcessingState

/**
 * Turns a document's recipes into files: render, then thumbnail (M1 decision D5, 1.5-03).
 *
 * Everything the app shows or exports is a view of `original + recipe`, and this is what makes the views exist. It
 * is one pass per document and it is **idempotent**: a page whose render key is already on disk costs a lookup, so
 * running the pipeline twice in a row, or after a crash that interrupted the first run, finishes the work and does
 * not redo it. That property is the whole reason a worker can be retried freely.
 *
 * The document's [ProcessingState] is the user-visible half: it is `PROCESSING` while pages are rendered and
 * `DONE` when every page has a render and a thumbnail, and a failure leaves it at `FAILED` with the pages that did
 * succeed intact, so a retry starts where this one stopped.
 */
class DocumentPipeline(
    private val repository: DocumentRepository,
    private val renderer: PageRenderer,
    private val thumbnails: ThumbnailWriter,
) {
    /** Renders every page of [documentId] and makes its thumbnails; returns how many pages needed work. */
    suspend fun process(documentId: DocumentId): OsResult<Int> {
        val pages = repository.pages(documentId)
        if (pages.isEmpty()) return OsResult.success(0)
        repository.setProcessingState(documentId, ProcessingState.PROCESSING)
        var worked = 0
        var failure: OsError? = null
        pages.forEach { page ->
            when (val outcome = processPage(page)) {
                is PageOutcome.Worked -> worked++
                PageOutcome.UpToDate -> Unit
                is PageOutcome.Failed -> failure = failure ?: outcome.error
            }
        }
        repository.setProcessingState(documentId, if (failure == null) ProcessingState.DONE else ProcessingState.FAILED)
        return failure?.let { OsResult.failure(it) } ?: OsResult.success(worked)
    }

    private suspend fun processPage(page: Page): PageOutcome {
        val key = renderer.renderKey(page, page.recipe)
        // The page already carries this render's key in its engine version and has a thumbnail: nothing to do.
        val current = page.engineVersion == versionFor(key) && page.thumbPath != null
        if (current && renderer.hasRender(page, page.recipe)) return PageOutcome.UpToDate
        val rendered = renderer.render(page).getOrNull()
            ?: return PageOutcome.Failed(OsError.Failed("error_render_failed"))
        repository.setRender(page.id, rendered.path, rendered.widthPx, rendered.heightPx, versionFor(key))
        val thumbnail = thumbnails.write(page, rendered.path)
        if (thumbnail == null) return PageOutcome.Failed(OsError.Failed("error_thumbnail_failed"))
        return PageOutcome.Worked
    }

    /** The page's `engineVersion` column after a render: which engines made it, so a build change shows up. */
    private fun versionFor(key: String): String = "${EngineVersions.WARP}+$key"

    private sealed interface PageOutcome {
        data object Worked : PageOutcome
        data object UpToDate : PageOutcome
        data class Failed(val error: OsError) : PageOutcome
    }
}

/**
 * Writes a page's thumbnail from its render (or its original when the render is the original).
 *
 * An interface so the pipeline's logic is testable on the host, where there are no bitmaps; the real one decodes
 * and encodes with the platform and is covered on the device.
 */
fun interface ThumbnailWriter {
    /** The path of the thumbnail written, or null when it could not be made. */
    suspend fun write(page: Page, sourcePath: String): String?
}
