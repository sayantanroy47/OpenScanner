// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.filter.FilterSpec
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.core.model.Recipe
import app.openscanner.engine.imaging.EncodedPixels
import app.openscanner.engine.imaging.ImageOps
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The little picture on each filter in the strip: *this page* with *that filter* (FR-EDT-004, M1 1.6-06).
 *
 * A swatch is the real thing at a small size, not a colour that stands for it. It is made by running the same
 * [FilterStep] the export runs - the same native operations, with the sliders at rest - on a thumbnail of the page as
 * cropped and turned, so what a person sees on the strip is what picking it will do, and a page photographed under a
 * yellow lamp shows up yellow-corrected in Magic Color rather than in a stock tile. A look is the same look however it
 * was chosen: its swatch, its chip and its render all take the filter's own steps and no sliders of its own.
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
     * What the swatches of [page] depend on, as a key: its crop, turn and clean-up, never its look. The screen asks for swatches
     * again only when this changes, so a look change makes none.
     */
    fun swatchKey(page: Page): String = renderer.renderKey(bareOf(page), bareOf(page).recipe)

    /**
     * The swatch file of each filter in [filters] for [page], keyed by filter id. A filter whose swatch could not be
     * made is absent from the map; the strip shows its name over paper until one exists.
     *
     * [straightened] is the review screen's cache of the page's straightened picture (S5-008). When it holds this crop, the
     * swatches are made from that picture and the page is not warped again.
     */
    suspend fun make(page: Page, filters: List<FilterSpec>, straightened: StraightenedCache? = null): Map<String, String> =
        withContext(dispatchers.io) {
            // The page with no look at all: only the crop and the turn, which is what a swatch is a view of.
            val bare = bareOf(page)
            val key = renderer.renderKey(bare, bare.recipe)
            val files = filters.associate { it.id to swatchFile(page, key, it.id) }
            if (files.values.all { it.isFile && it.length() > 0 }) {
                return@withContext files.mapValues { it.value.absolutePath }
            }

            val rendered = renderer.render(bare, current = false, straightened = straightened).getOrNull()
                ?: return@withContext emptyMap()
            val base = runCatching { File(rendered.path).readBytes() }.getOrNull() ?: return@withContext emptyMap()
            val small = ops.thumbnail(base, SWATCH_EDGE_PX)

            buildMap {
                filters.forEach { spec ->
                    val file = files.getValue(spec.id)
                    if (!file.isFile || file.length() == 0L) {
                        val recipe = bare.recipe.copy(filter = FilterRef(spec.id, spec.defaultStrength))
                        val jpeg = filtered(small.jpeg, bare, recipe)?.takeIf { it.isNotEmpty() }
                            ?: small.jpeg.takeIf { spec.id == FilterIds.ORIGINAL }
                        if (jpeg == null || fileStore.writeAtomically(file, jpeg).errorOrNull() != null) return@forEach
                    }
                    put(spec.id, file.absolutePath)
                }
            }.also {
                // Swatches of an earlier crop or turn are never shown again; without this each crop left a strip's worth behind.
                files.values.firstOrNull()?.let { pruneOtherKeys(it, "render_swatch_", "render_swatch_${key.take(KEY_CHARS)}_") }
            }
        }

    /**
     * A quick look at [page] with [filter] and [adjust], for while a slider is moving (M1 1.6-08): the same [FilterStep] the
     * export runs, on a smaller copy of the page as cropped and turned. That copy - the warped base - is made once per crop
     * and kept beside the swatches, so each frame of a drag costs one filter pass on a small picture, not a warp of the original.
     * Each look is its own file (the screen loads by path), and the one before it is removed. Null when it could not be made.
     */
    suspend fun preview(page: Page, filter: FilterRef, adjust: Adjustments): String? = withContext(dispatchers.io) {
        val bare = bareOf(page)
        val key = renderer.renderKey(bare, bare.recipe).take(KEY_CHARS)
        val baseFile = fileStore.renderFile(page.documentId, page.id, "livebase_$key", "jpg")
        val base = if (baseFile.isFile && baseFile.length() > 0) {
            baseFile.readBytes()
        } else {
            val rendered = renderer.render(bare, current = false).getOrNull() ?: return@withContext null
            val full = runCatching { File(rendered.path).readBytes() }.getOrNull() ?: return@withContext null
            val small = ops.thumbnail(full, PREVIEW_EDGE_PX).jpeg
            fileStore.writeAtomically(baseFile, small)
            // A base for an earlier crop or turn is never read again.
            pruneOtherKeys(baseFile, "render_livebase_", baseFile.name)
            small
        }
        val recipe = bare.recipe.copy(filter = filter, adjust = adjust)
        val jpeg = filtered(base, bare, recipe)?.takeIf { it.isNotEmpty() } ?: return@withContext null
        val stamp = "live_${key}_${recipe.contentHash().take(KEY_CHARS)}"
        val file = fileStore.renderFile(page.documentId, page.id, stamp, "jpg")
        if (fileStore.writeAtomically(file, jpeg).errorOrNull() != null) return@withContext null
        // The newest few looks are kept, not only this one: the screen may still be drawing the one before (its state has not
        // caught up yet), and an overlapping call may just have returned another. Older ones are not on screen any more.
        file.parentFile?.listFiles { other -> other.name.startsWith("render_live_") && other.name != file.name }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(KEEP_LIVE - 1)
            ?.forEach { it.delete() }
        file.absolutePath
    }

    /**
     * [base] through the same [FilterStep] a render runs, encoded once at the render quality ([EncodeStep]); [base] itself when
     * the filter had nothing to do, and null when the step failed. The filtered pixels are closed on every path.
     */
    private suspend fun filtered(base: ByteArray, page: Page, recipe: Recipe): ByteArray? {
        val input = StepInput(base, page, recipe, preview = true)
        val output = filterStep.process(input).getOrNull() ?: return null
        return output.pixels.use { pixels ->
            when {
                pixels === input.pixels -> base
                pixels is EncodedPixels -> pixels.jpeg
                else -> EncodeStep().encode(pixels)
            }
        }
    }

    /** Deletes the files beside [file] whose names start with [family] but not with [keep]: derived pictures of an older crop. */
    private fun pruneOtherKeys(file: File, family: String, keep: String) {
        file.parentFile?.listFiles { other -> other.name.startsWith(family) && !other.name.startsWith(keep) }
            ?.forEach { it.delete() }
    }

    /** [page] with no look at all: its crop, turn and clean-up, which is what every swatch and live preview is a view of. */
    private fun bareOf(page: Page): Page = page.copy(
        recipe = page.recipe.copy(filter = FilterRef(FilterIds.ORIGINAL), adjust = Adjustments()),
    )

    private fun swatchFile(page: Page, key: String, filterId: String): File =
        fileStore.renderFile(page.documentId, page.id, "swatch_${key.take(KEY_CHARS)}_$filterId", "jpg")

    private companion object {
        const val SWATCH_EDGE_PX = 160

        /** Big enough to judge contrast on a phone screen, small enough to filter several times a second. */
        const val PREVIEW_EDGE_PX = 900
        const val KEY_CHARS = 16

        /** How many live looks stay on disk, the newest included. */
        const val KEEP_LIVE = 3
    }
}
