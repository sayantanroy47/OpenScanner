// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.filter.FilterSpec
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.engine.imaging.ImageOps
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The little picture on each filter in the strip: *this page* with *that filter* (FR-EDT-004, M1 1.6-06).
 *
 * A swatch is the real thing at a small size, not a colour that stands for it. It is made by running the same
 * [FilterStep] the export runs - the same native operations, with the filter's own implied sliders - on a thumbnail of
 * the page as cropped and turned, so what a person sees on the strip is what picking it will do, and a page photographed
 * under a yellow lamp shows up yellow-corrected in Magic Color rather than in a stock tile.
 *
 * Swatches depend only on the crop and the turn, not on the look being chosen, so they are made once per crop and
 * reused while the person tries filters; they are files beside the page's other renders, found again by name.
 */
class FilterSwatches(
    private val renderer: PageRenderer,
    private val ops: ImageOps,
    private val fileStore: FileStore,
    private val dispatchers: AppDispatchers,
) {
    private val filterStep = FilterStep(ops)

    /**
     * The swatch file of each filter in [filters] for [page], keyed by filter id. A filter whose swatch could not be
     * made is absent from the map; the strip shows its name over paper until one exists.
     */
    suspend fun make(page: Page, filters: List<FilterSpec>): Map<String, String> = withContext(dispatchers.io) {
        // The page with no look at all: only the crop and the turn, which is what a swatch is a view of.
        val bare = page.copy(
            recipe = page.recipe.copy(filter = FilterRef(FilterIds.ORIGINAL), adjust = Adjustments()),
        )
        val key = renderer.renderKey(bare, bare.recipe)
        val files = filters.associate { it.id to swatchFile(page, key, it.id) }
        if (files.values.all { it.isFile && it.length() > 0 }) {
            return@withContext files.mapValues { it.value.absolutePath }
        }

        val rendered = renderer.render(bare).getOrNull() ?: return@withContext emptyMap()
        val base = runCatching { File(rendered.path).readBytes() }.getOrNull() ?: return@withContext emptyMap()
        val small = ops.thumbnail(base, SWATCH_EDGE_PX)

        buildMap {
            filters.forEach { spec ->
                val file = files.getValue(spec.id)
                if (!file.isFile || file.length() == 0L) {
                    val recipe = bare.recipe.copy(
                        filter = FilterRef(spec.id, spec.defaultStrength),
                        adjust = spec.impliedAdjustments,
                    )
                    val output = filterStep.process(StepInput(small.jpeg, bare, recipe, preview = true)).getOrNull()
                    val jpeg =
                        output?.jpeg?.takeIf { it.isNotEmpty() } ?: small.jpeg.takeIf { spec.id == FilterIds.ORIGINAL }
                    if (jpeg == null || fileStore.writeAtomically(file, jpeg).errorOrNull() != null) return@forEach
                }
                put(spec.id, file.absolutePath)
            }
        }
    }

    private fun swatchFile(page: Page, key: String, filterId: String): File =
        fileStore.renderFile(page.documentId, page.id, "swatch_${key.take(KEY_CHARS)}_$filterId", "jpg")

    private companion object {
        const val SWATCH_EDGE_PX = 160
        const val KEY_CHARS = 16
    }
}
