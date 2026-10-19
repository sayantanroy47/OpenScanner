// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.evidence.EvidenceService
import app.openscanner.core.domain.extract.DocumentFieldsStage
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.naming.DocumentNamingStage
import app.openscanner.core.domain.proactive.ProactiveStage
import app.openscanner.core.domain.rules.DocumentFinishedHook
import app.openscanner.core.domain.suggest.SuggestionStage
import app.openscanner.core.domain.table.DocumentTablesStage
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.Page
import app.openscanner.core.model.ProcessingState
import app.openscanner.core.model.RotationSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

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
    /** Turns pages upright; null when this build has no orientation model (FR-EDT-003). */
    private val orientation: OrientationStage? = null,
    /** Reads each page's text once it is rendered; null when this build has no OCR (M1 1.8-05). */
    private val text: PageTextStage? = null,
    private val fields: DocumentFieldsStage? = null,
    /** Reads the document's date, issuer and title from the text, and names the document (FR-AI-003, M1 2.3); null without naming. */
    private val naming: DocumentNamingStage? = null,
    /** Turns the text into suggestions for the inbox and applies the few that may apply on their own (M6 6.1-01); null without it. */
    private val suggestions: SuggestionStage? = null,
    /** Reads the tables of a document made in Table mode, once its text is read (M1 1.22). */
    private val tables: DocumentTablesStage? = null,
    /** Signs the originals of an evidence document once it is finished (M1 1.23-02). */
    private val evidence: EvidenceService? = null,
    /** How many pages are rendered and read at the same time; the device tier decides (M1 1.8-14). */
    private val pagesAtOnce: Int = 1,
    /** Told when a document has finished, so the rules can file it (FR-WFL-001); null in a build or test with no rules. */
    private val finished: DocumentFinishedHook? = null,
    /** Reads due dates, page fingerprints and reference numbers once the text and the name are settled (M6 6.3); null without it. */
    private val proactive: ProactiveStage? = null,
) {
    /** Renders every page of [documentId] and makes its thumbnails; returns how many pages needed work. */
    suspend fun process(documentId: DocumentId): OsResult<Int> {
        val pages = repository.pages(documentId)
        if (pages.isEmpty()) return OsResult.success(0)
        repository.setProcessingState(documentId, ProcessingState.PROCESSING)
        // Every page is tried: one failure must not leave the rest unread. With room for more than one page at a time the
        // pages are worked in parallel, at most [pagesAtOnce] in flight; the results are read back in page order.
        val results = if (pagesAtOnce <= 1) {
            pages.map { workPage(it) }
        } else {
            val permits = Semaphore(pagesAtOnce)
            coroutineScope { pages.map { page -> async { permits.withPermit { workPage(page) } } }.awaitAll() }
        }
        val worked = results.count { it.first is PageOutcome.Worked }
        val failure: OsError? = results.firstNotNullOfOrNull { (outcome, textError) ->
            (outcome as? PageOutcome.Failed)?.error ?: textError
        }
        // A card or a passport is read once its pages have been: the fields come from the text just recorded (1.14).
        fields?.run(documentId)
        // After the text and the fields: the name is taken from what was read, and a document the person has named is left alone.
        naming?.run(documentId)
        // After the naming: the inbox holds the name's own suggestion, and this stage leaves that kind alone.
        suggestions?.run(documentId)
        // The proactive reads come after the name, because the issuer they match on is the one naming has just kept (M6 6.3).
        // A failure here must not mark a document whose pages are fine as failed, so it is logged and left.
        proactive?.let { stage ->
            runCatching { stage.run(documentId) }.onFailure { OsLog.w("Pipeline", "proactive reads not kept") }
        }
        tables?.run(documentId)
        evidence?.sealIfNeeded(documentId)
        repository.setProcessingState(documentId, if (failure == null) ProcessingState.DONE else ProcessingState.FAILED)
        val outcome = if (failure == null) "done" else "failed"
        OsLog.i("Pipeline", "processed ${pages.size} pages, $worked needed work, $outcome")
        // The rules see a document only once it is whole, and a failed rule never fails a document that was processed.
        if (failure == null) notifyFinished(documentId)
        return failure?.let { OsResult.failure(it) } ?: OsResult.success(worked)
    }

    private suspend fun notifyFinished(documentId: DocumentId) {
        val hook = finished ?: return
        try {
            hook.finished(documentId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            OsLog.e("Pipeline", "rules after processing failed", failure)
        }
    }

    /** One page: its render and thumbnail, then its text. Returns how the render went and the text's error, if any. */
    private suspend fun workPage(page: Page): Pair<PageOutcome, OsError?> {
        val outcome = processPage(page)
        // The text comes after the render and the thumbnail, so the library shows the page before it is read, and a page
        // whose text fails still has both. It runs whatever happened to the render.
        val stage = text ?: return outcome to null
        val fresh = repository.page(page.id) ?: return outcome to null
        return outcome to stage.run(fresh).errorOrNull()
    }

    private suspend fun processPage(original: Page): PageOutcome {
        val page = settleOrientation(original)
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

    /**
     * Gives the page its upright turn, once.
     *
     * Only while the rotation is still the model's to set (`AUTO`) and has not been looked at: a user's own turn is
     * never overwritten, and a page the model has already judged is not judged again on every render. The check
     * renders the page with no rotation first, because the turn has to be judged on the page as it is cropped.
     */
    private suspend fun settleOrientation(page: Page): Page {
        val stage = orientation
        val recipe = page.recipe
        val mine = recipe.rotationSource == RotationSource.AUTO && !recipe.orientationChecked
        if (stage == null || !stage.isAvailable || !mine) return page
        // A photograph has no lines of text to level and no "upright" a page model can judge: it is left as it was taken.
        if (repository.document(page.documentId)?.docType == DocumentType.PHOTO) {
            val settled = recipe.copy(orientationChecked = true)
            repository.updateRecipe(page.id, settled)
            return page.copy(recipe = settled)
        }
        val flat = renderer.render(page.copy(recipe = recipe.copy(rotation = 0))).getOrNull() ?: return page
        val bytes = runCatching { java.io.File(flat.path).readBytes() }.getOrNull() ?: return page
        val decision = stage.decide(bytes)
        val settled = recipe.copy(
            rotation = decision.quarterTurn ?: recipe.rotation,
            straighten = decision.straighten ?: recipe.straighten,
            orientationChecked = true,
        )
        repository.updateRecipe(page.id, settled)
        return page.copy(recipe = settled)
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
