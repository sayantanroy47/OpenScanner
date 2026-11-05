// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.stack.LumaCrop
import app.openscanner.core.domain.stack.PageReading
import app.openscanner.core.domain.stack.PatchT
import app.openscanner.core.domain.stack.SeparatorCut
import app.openscanner.core.domain.stack.SeparatorCutter
import app.openscanner.core.domain.stack.SeparatorReader
import app.openscanner.core.domain.stack.SeparatorSplitter
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.engine.barcode.BarcodeDecoder
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * The document screen's "Split at separator sheets" (M1 1.16-04): each page read as the camera reads it at the end of a session -
 * its codes and the PATCH-T bars, inside the page's own crop - and the document cut where the separators are.
 */
@ContributesBinding(AppScope::class)
@Inject
class DocumentSeparatorSplitter(
    private val repository: DocumentRepository,
    private val moves: PageMoves,
    private val operations: PageOperations,
    // The thorough reader (tryHarder): the live reader is tuned for a moving viewfinder, and a stored page can afford the slower pass.
    @Named("thoroughBarcodes") private val barcodes: BarcodeDecoder,
) : SeparatorSplitter {
    override suspend fun split(documentId: DocumentId, titleTemplate: String): OsResult<SeparatorCut> {
        // Two pages are read at once: each is a decode of the original at 1600 px, which one after the other made a long
        // document's split wait for every page in turn, and two keep the memory of the decodes bounded.
        val gate = Semaphore(PARALLEL_READS)
        val readings = coroutineScope {
            repository.pages(documentId)
                .map { page -> async { gate.withPermit { page.id to read(page) } } }
                .awaitAll()
        }
        // The cut is made of steps that each have an undo, so the document screen can offer to put it back (1.16-04).
        return SeparatorCutter(repository, moves, operations).cut(documentId, readings, titleTemplate)
    }

    /**
     * What a page says about being a separator; a page that will not decode is an ordinary page. Cancellation is not a page that
     * will not decode: it passes on, so a cancelled split does not go on cutting with the pages it had not read.
     */
    private suspend fun read(page: Page): PageReading = withContext(Dispatchers.Default) {
        try {
            val luma = decodeLuma(page.originalPath, EDGE) ?: return@withContext PageReading()
            val reader = barcodes.takeIf { it.isAvailable() }
            val decoded = reader?.decode(luma.luminance, luma.width, luma.height).orEmpty()
            val texts = decoded.map { it.text }
            val formats = decoded.associate { it.text to it.symbology.name }
            val points = page.recipe.quad?.points
            val cropped = if (points == null) {
                luma
            } else {
                LumaCrop.toBox(
                    luma,
                    left = points.minOf { it.x },
                    top = points.minOf { it.y },
                    right = points.maxOf { it.x },
                    bottom = points.maxOf { it.y },
                )
            }
            SeparatorReader.read(texts, patchT = PatchT.detect(cropped), formats = formats)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PageReading()
        }
    }

    private companion object {
        /** The size the camera reads separators at. */
        const val EDGE = 1600

        /** How many pages are decoded at the same time. */
        const val PARALLEL_READS = 2
    }
}
