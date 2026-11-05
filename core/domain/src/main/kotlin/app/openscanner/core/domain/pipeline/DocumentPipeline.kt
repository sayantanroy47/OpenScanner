// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.recipeWrites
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
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RotationSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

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
        val settled: OsResult<Int> = try {
            stages(documentId, pages)
        } catch (cancelled: CancellationException) {
            // A cancelled run is not a finished one, but the document must not be left PROCESSING: the state is written even so.
            withContext(NonCancellable) { repository.setProcessingState(documentId, ProcessingState.FAILED) }
            throw cancelled
        } catch (error: Exception) {
            // Something outside every stage's own handling: the document is marked failed, and the worker decides on a retry.
            OsLog.e("Pipeline", "processing ${pages.size} pages threw", error)
            OsResult.failure(OsError.Failed("error_pipeline_failed", error))
        }
        // Written whatever happened above, so a document is never left PROCESSING. The rules see a document only once it is
        // whole, so they are told after this, and a failed rule never fails a document that was processed.
        repository.setProcessingState(documentId, if (settled.isSuccess) ProcessingState.DONE else ProcessingState.FAILED)
        OsLog.i("Pipeline", "processed ${pages.size} pages, ${if (settled.isSuccess) "done" else "failed"}")
        if (settled.isSuccess) notifyFinished(documentId)
        return settled
    }

    /** The pages and the stages that follow them, in order. Its result is the document's; the state is written by [process]. */
    private suspend fun stages(documentId: DocumentId, pages: List<Page>): OsResult<Int> {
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
            runCatching { stage.run(documentId) }.onFailure {
                if (it is CancellationException) throw it
                OsLog.w("Pipeline", "proactive reads not kept")
            }
        }
        tables?.run(documentId)
        evidence?.sealIfNeeded(documentId)
        OsLog.i("Pipeline", "$worked of ${pages.size} pages needed work")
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

    /**
     * One page: its render and thumbnail, then its text. Returns how the render went and the text's error, if any.
     *
     * Nothing a page throws leaves this function: an exception becomes that page's failure, so the pages after it are still
     * worked, as [stages] promises. A cancellation still stops the run.
     */
    private suspend fun workPage(page: Page): Pair<PageOutcome, OsError?> {
        val outcome = try {
            processPage(page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            OsLog.e("Pipeline", "a page's render threw", error)
            PageOutcome.Failed(OsError.Failed("error_render_failed", error))
        }
        // The text comes after the render and the thumbnail, so the library shows the page before it is read, and a page
        // whose text fails still has both. It runs whatever happened to the render.
        val stage = text ?: return outcome to null
        val textError = try {
            val fresh = repository.page(page.id) ?: return outcome to null
            val error = stage.run(fresh).errorOrNull()
            val after = repository.page(page.id)
            if (after != null && turnedForText(fresh, after)) rereadTurned(after, stage) else error
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            OsLog.e("Pipeline", "a page's text threw", error)
            OsError.Failed("error_text_failed", error)
        }
        return outcome to textError
    }

    /** True when reading [before]'s text turned the page upright ([OcrPageTextStage]'s `onTurned`, A3-003), so [after] needs a new render. */
    private fun turnedForText(before: Page, after: Page): Boolean =
        !before.recipe.textTurnChecked && after.recipe.textTurnChecked && after.recipe.rotation != before.recipe.rotation

    /**
     * The page as its text turned it: rendered and thumbnailed again, and read again, so the picture, the thumbnail and the word
     * boxes all show the upright page. It happens once at most: the recogniser turns a page only while it has not turned it before.
     */
    private suspend fun rereadTurned(turned: Page, stage: PageTextStage): OsError? {
        OsLog.i("Pipeline", "page turned ${turned.recipe.rotation} for its text; rendered again")
        val outcome = processPage(turned)
        if (outcome is PageOutcome.Failed) return outcome.error
        val upright = repository.page(turned.id) ?: return null
        return stage.run(upright).errorOrNull()
    }

    private suspend fun processPage(original: Page): PageOutcome = drawPage(settleOrientation(original))

    /** The page's render and thumbnail for its recipe under this build's engines, unless it already has them. */
    private suspend fun drawPage(page: Page): PageOutcome {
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
     * Draws again every render and thumbnail an earlier build made (D6): after an update that changes how pages are drawn (a new
     * look, a better straightening), the pages and the library's cards showed the old drawing until something touched each page,
     * while a share or an export, which renders afresh, already showed the new one. Only the drawing is redone: no text is read
     * again and no document is renamed, so a document reads and is called as it was. A document being processed is left to its own
     * run, and the documents in the trash are left as they are.
     *
     * @return how many pages were drawn again.
     */
    suspend fun refreshRenders(): Int {
        var drawn = 0
        for (document in repository.observeLive().first()) {
            if (document.processingState == ProcessingState.PROCESSING) continue
            for (page in repository.pages(document.id)) {
                currentCoroutineContext().ensureActive()
                if (drawPage(page) is PageOutcome.Worked) drawn++
            }
        }
        if (drawn > 0) OsLog.i("Pipeline", "drew $drawn pages again for this build's engines")
        return drawn
    }

    /**
     * Gives the page its upright turn, once.
     *
     * Only while the rotation is still the model's to set (`AUTO`) and has not been looked at: a user's own turn is
     * never overwritten, and a page the model has already judged is not judged again on every render. The check
     * renders the page with no rotation first, because the turn has to be judged on the page as it is cropped.
     */
    private suspend fun settleOrientation(page: Page): Page = try {
        orient(page)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        // The turn is a refinement: a classifier that falls over leaves the page as it was, and it is still rendered.
        OsLog.e("Pipeline", "orientation check threw", error)
        page
    }

    private suspend fun orient(page: Page): Page {
        val stage = orientation
        val recipe = page.recipe
        val mine = recipe.rotationSource == RotationSource.AUTO && !recipe.orientationChecked
        if (stage == null || !mine) return page
        // With no classifier there is nothing to judge (the automatic deskew is off, A2-D01): the page is not rendered for it.
        if (!stage.isAvailable) return page
        // A photograph has no lines of text to level and no "upright" a page model can judge: it is left as it was taken.
        if (repository.document(page.documentId)?.docType == DocumentType.PHOTO) {
            return page.copy(recipe = writeOrientation(page) { it.copy(orientationChecked = true) })
        }
        val flat = renderer.render(page.copy(recipe = recipe.copy(rotation = 0)), current = false).getOrNull() ?: return page
        val bytes = runCatching { java.io.File(flat.path).readBytes() }.getOrNull() ?: return page
        val decision = stage.decide(bytes)
        return page.copy(
            recipe = writeOrientation(page) { current ->
                // The model judged the page as it was shown. A turn the person made while it was deciding is theirs, so only the
                // crop-and-straighten verdict is written in that case; the page is still marked as judged.
                if (current.rotationSource != RotationSource.AUTO) {
                    current.copy(orientationChecked = true)
                } else {
                    current.copy(
                        rotation = decision.quarterTurn ?: current.rotation,
                        straighten = decision.straighten ?: current.straighten,
                        orientationChecked = true,
                    )
                }
            },
        )
    }

    /**
     * Applies [change] to the page's recipe as it is stored now, under the lock every other recipe write takes. The verdict is
     * written onto what is there, not onto the copy this step started from, so a crop, filter or turn saved while the model was
     * deciding is kept. Returns the recipe written.
     */
    private suspend fun writeOrientation(page: Page, change: (Recipe) -> Recipe): Recipe = recipeWrites.withLock {
        val current = repository.page(page.id)?.recipe ?: page.recipe
        val settled = change(current)
        // The pipeline settles the orientation on its own: the document was not edited, so its "changed" time stays.
        repository.updateRecipe(page.id, settled, touch = false)
        settled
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
