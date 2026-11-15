// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.SheetPlacement
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.SheetPiece
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Puts several pages on one sheet of paper at their true size (M1 1.7-03).
 *
 * An ID card is two pictures that belong together, and the useful record is one sheet with the front above the back,
 * each exactly as large as the card is. The capture mode knows the geometry (a card is 85.60 x 53.98 mm) and says where each
 * side goes in millimetres; this class renders each page the way the user would see it, lays the renders onto a white
 * sheet of the right size at [SHEET_DPI], and files the result as a new page of the same document. The sheet's recipe
 * names the paper, so an export is that many points wide, and says the orientation has been decided, so the orientation
 * model never turns a sheet it did not make.
 *
 * The pages that were composed are left for the caller to keep or remove: composing never deletes anything.
 */
class SheetComposer(
    private val renderer: PageRenderer,
    private val ops: ImageOps,
    private val repository: DocumentRepository,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
) {
    /**
     * The new page, or null when any placed page could not be rendered: a card sheet with one side missing would be filed as
     * if it were whole, while null leaves the pages as they are, both sides kept. The sheet is [paper]'s size in portrait.
     */
    suspend fun compose(documentId: DocumentId, paper: PaperPreset, placements: List<SheetPlacement>): Page? =
        withContext(dispatchers.io) {
            if (paper.widthMm <= 0f || paper.heightMm <= 0f) return@withContext null
            val pieces = placements.map { placement ->
                val page = repository.page(placement.pageId) ?: return@withContext null
                val rendered = renderer.render(page).getOrNull() ?: return@withContext null
                val bytes = runCatching { File(rendered.path).readBytes() }.getOrNull() ?: return@withContext null
                val box = fitted(placement, rendered.widthPx, rendered.heightPx)
                SheetPiece(
                    jpeg = bytes,
                    left = box[0].toPx(),
                    top = box[1].toPx(),
                    width = box[2].toPx(),
                    height = box[3].toPx(),
                )
            }
            if (pieces.isEmpty()) return@withContext null

            val sheet = ops.composeSheet(paper.widthMm.toPx(), paper.heightMm.toPx(), pieces)
            if (sheet.jpeg.isEmpty()) return@withContext null

            val pageId = Ids.page()
            val target = fileStore.originalFile(documentId, pageId)
            val hash = fileStore.writeAtomically(target, sheet.jpeg).getOrNull() ?: return@withContext null
            repository.addPage(
                documentId = documentId,
                originalPath = target.absolutePath,
                originalHash = hash,
                engineVersion = EngineVersions.CAPTURE_ONLY,
                recipe = Recipe(
                    quad = Quad.FULL,
                    capturedQuad = Quad.FULL,
                    pageSize = PageSize(preset = paper),
                    // The sheet is already the right way up; a model that looked at it would only be guessing.
                    orientationChecked = true,
                ),
                width = sheet.widthPx,
                height = sheet.heightPx,
                pageId = pageId,
            )
        }

    private fun Float.toPx(): Int = (this / MM_PER_INCH * SHEET_DPI).roundToInt()

    companion object {
        /**
         * Where a page rendered [widthPx] x [heightPx] goes in [placement]'s box, as left, top, width and height in millimetres
         * (R01a-006). A render whose shape is within [SNAP] of the box's (a card measured a little off ID-1) fills the box exactly;
         * any other is fitted inside it at its own shape and centred, so a page that is not a card is never stretched to one.
         */
        internal fun fitted(placement: SheetPlacement, widthPx: Int, heightPx: Int): FloatArray {
            val boxW = placement.widthMm
            val boxH = placement.heightMm
            val whole = floatArrayOf(placement.leftMm, placement.topMm, boxW, boxH)
            if (widthPx <= 0 || heightPx <= 0 || boxW <= 0f || boxH <= 0f) return whole
            val shape = widthPx.toFloat() / heightPx
            val boxShape = boxW / boxH
            if (kotlin.math.abs(shape / boxShape - 1f) <= SNAP) return whole
            val (w, h) = if (shape > boxShape) boxW to boxW / shape else boxH * shape to boxH
            return floatArrayOf(placement.leftMm + (boxW - w) / 2f, placement.topMm + (boxH - h) / 2f, w, h)
        }

        /** How far a render's shape may be from its box's and still be drawn filling it: a card's measured shape, snapped to ID-1. */
        const val SNAP = 0.06f

        /** The resolution a render is made at, so composing a sheet and then rendering it does not resample. */
        const val SHEET_DPI = 200
        private const val MM_PER_INCH = 25.4f
    }
}
