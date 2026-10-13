// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.capture.SplitGroup
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.stack.LumaCrop
import app.openscanner.core.domain.stack.PageReading
import app.openscanner.core.domain.stack.PatchT
import app.openscanner.core.domain.stack.SeparatorReader
import app.openscanner.core.domain.stack.SeparatorSplitter
import app.openscanner.core.domain.stack.SessionSplit
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.engine.barcode.BarcodeDecoder
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The document screen's "Split at separator sheets" (M1 1.16-04): each page read as the camera reads it at the end of a session -
 * its codes and the PATCH-T bars, inside the page's own crop - and the document cut where the separators are.
 */
@ContributesBinding(AppScope::class)
@Inject
class DocumentSeparatorSplitter(
    private val repository: DocumentRepository,
    private val persistence: CapturePersistence,
    private val actions: DocumentActions,
    private val barcodes: BarcodeDecoder,
) : SeparatorSplitter {
    override suspend fun split(documentId: DocumentId, titleTemplate: String): OsResult<List<DocumentId>> {
        val document = repository.document(documentId) ?: return OsResult.success(emptyList())
        val pages = repository.pages(documentId)
        val readings = pages.map { it.id to read(it) }
        if (!SessionSplit.hasSeparator(readings.map { it.second })) return OsResult.success(emptyList())
        val groups = SessionSplit.split(readings)
        if (groups.isEmpty()) return OsResult.success(emptyList())
        val made = persistence.finishSessionSplit(
            draft = documentId,
            separatorPageIds = readings.filter { it.second.separator }.map { it.first },
            groups = groups.map { SplitGroup(it.pages, it.asn, it.barcode) },
            titleFor = { index, count ->
                String.format(java.util.Locale.getDefault(), titleTemplate, document.title, index, count)
            },
        )
        made.getOrNull()?.forEach(actions::reprocess)
        return made
    }

    /** What a page says about being a separator; a page that will not decode is an ordinary page. */
    private suspend fun read(page: Page): PageReading = withContext(Dispatchers.Default) {
        runCatching {
            val luma = decodeLuma(page.originalPath, EDGE) ?: return@runCatching PageReading()
            val reader = barcodes.takeIf { it.isAvailable }
            val texts = reader?.decode(luma.luminance, luma.width, luma.height)?.map { it.text }.orEmpty()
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
            SeparatorReader.read(texts, patchT = cropped != null && PatchT.detect(cropped))
        }.getOrDefault(PageReading())
    }

    private companion object {
        /** The size the camera reads separators at. */
        const val EDGE = 1600
    }
}
