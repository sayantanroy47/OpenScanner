// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.Page
import app.openscanner.core.model.Recipe
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Producing a page's render (ARD 7.4, ARD 8).
 *
 * A render is a pure function of `(original bytes, recipe, engine versions)`, so it is cached by a key
 * built from exactly those three things. Nothing here mutates the original: the non-destructive model
 * in ARD 7.2 means the original is the record and the render is a view of it.
 *
 * Two keys, not one: the render key covers the recipe's crop and adjustments, and the engine map
 * covers which steps ran. That is what makes a missing model produce a *different cache entry* rather
 * than a stale hit from a build that had it.
 */
class PageRenderer(
    private val fileStore: FileStore,
    private val pipeline: RenderPipeline,
    private val dispatchers: AppDispatchers,
) {
    /**
     * Renders [page] and returns where the result landed, reusing an existing render when the recipe
     * has not changed.
     *
     * @param preview a smaller, faster render for the review screen; a preview is never cached,
     *   because it is keyed on the screen's size rather than on the recipe.
     */
    suspend fun render(page: Page, preview: Boolean = false): OsResult<RenderedPage> =
        withContext(dispatchers.io) {
            val recipe = page.recipe
            val key = renderKey(page, recipe)
            val target = fileStore.renderFile(page.documentId, page.id, key)
            if (!preview && target.isFile && target.length() > 0) {
                // The render's own size: a cropped or turned page is not the shape of the photo it came from.
                val (width, height) = jpegSize(target) ?: (page.width to page.height)
                return@withContext OsResult.success(
                    RenderedPage(target.absolutePath, width, height, cached = true, key, autoOf(target)),
                )
            }

            val original = File(page.originalPath)
            if (!original.isFile) {
                return@withContext OsResult.failure<RenderedPage>(OsError.NotFound)
            }
            val bytes = runCatching { original.readBytes() }.getOrElse { throwable ->
                return@withContext OsResult.failure(OsError.Failed("error_page_unreadable", throwable))
            }

            // An operation that runs out of memory is not skipped (its chip would stay lit over an unchanged page): the render fails here,
            // where the person can be told the picture is too large.
            val output = try {
                pipeline.run(StepInput(bytes, page, recipe, preview))
            } catch (_: OutOfMemoryError) {
                return@withContext OsResult.failure<RenderedPage>(OsError.Failed("error_page_too_large"))
            }
            if (output.jpeg === bytes || output.jpeg.contentEquals(bytes)) {
                // Every step was a no-op - an untouched page with no crop - so the render is the
                // original and there is nothing to write.
                return@withContext OsResult.success(
                    RenderedPage(original.absolutePath, page.width, page.height, cached = false, key),
                )
            }

            // A preview goes to a file of its own. Under the full render's name it would replace the render that every export and
            // the next review are made from, with a picture at the screen's size.
            // A render that lost a failed step is not the render its key names (the key lists every active step), so it is kept
            // under a name the cache never matches, and the next run tries the step again.
            val kept = when {
                preview -> File(target.parentFile, "preview-${target.name}")
                output.failedSteps.isNotEmpty() -> File(target.parentFile, "partial-${target.name}")
                else -> target
            }
            val written = fileStore.writeAtomically(kept, output.jpeg)
            written.errorOrNull()?.let { error -> return@withContext OsResult.failure<RenderedPage>(error) }
            // What Auto chose is part of the render, so it is stored beside it and a cache hit can report it too.
            val auto = output.engines[FilterStep.AUTO_KEY]
            // The label is a nicety: a sidecar that cannot be written must not fail a render that is already on disk.
            if (auto != null) {
                try {
                    autoFile(kept).writeText(auto)
                } catch (failure: IOException) {
                    OsLog.w("Render", "auto label not kept: ${failure.javaClass.simpleName}")
                }
            }
            // Each edit names a new render, so the one before it would stay on disk for good; only a full, complete render
            // replaces it. A preview or a partial render leaves the last good one alone, since it is still the one to read.
            if (kept == target) fileStore.pruneRenders(page.documentId, page.id, keep = kept)
            OsResult.success(
                RenderedPage(
                    path = kept.absolutePath,
                    widthPx = if (output.widthPx > 0) output.widthPx else jpegSize(kept)?.first ?: page.width,
                    heightPx = if (output.heightPx > 0) output.heightPx else jpegSize(kept)?.second ?: page.height,
                    cached = false,
                    key = key,
                    autoFilterId = auto,
                ),
            )
        }

    /**
     * The render cache key (ARD 7.4).
     *
     * It carries the recipe's own hash *and* the engine versions of the steps that ran, so two builds
     * with different engines cannot read each other's renders. A pristine recipe hashes to the same
     * value every time, which is what keeps an untouched page's key stable and short.
     */
    fun renderKey(page: Page, recipe: Recipe): String {
        // The recipe's own hash plus every running step's engine version: two builds with different
        // engines therefore cannot read each other's renders (ARD 7.4).
        val recipeHash = recipe.contentHash().take(24)
        return "$recipeHash-${engineTag(recipe)}-$FILE_PREFIX"
    }

    /** Which engines would run, as a short stable tag: a build with a different step list gets different renders. */
    private fun engineTag(recipe: Recipe): String =
        (renderingEngines() + pipeline.opVersions(recipe)).entries.sortedBy {
            it.key
        }.joinToString("|") { "${it.key}=${it.value}" }
            .let { java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()) }
            .take(ENGINE_TAG_BYTES).joinToString("") { "%02x".format(it) }

    private fun renderingEngines(): Map<String, String> =
        pipeline.activeSteps().associate { it.id to it.engineVersion() }

    private fun autoFile(render: File) = File(render.parentFile, render.name + ".auto")

    private fun autoOf(render: File): String? = autoFile(render).takeIf {
        it.isFile
    }?.let { runCatching { it.readText() }.getOrNull() }?.takeIf { it.isNotBlank() }

    /** True when a render for this recipe already exists, without producing one. */
    fun hasRender(page: Page, recipe: Recipe): Boolean =
        fileStore.renderFile(page.documentId, page.id, renderKey(page, recipe)).isFile

    private fun PipelineStep.engineVersion(): String = when (id) {
        "warp" -> EngineVersions.WARP
        "rotate" -> EngineVersions.ROTATE
        "filter" -> EngineVersions.FILTERS
        "compose" -> EngineVersions.COMPOSE
        else -> id
    }
    private companion object {
        /**
         * Bumped when the encoder changes in a way the engine versions cannot express. It is part of
         * the filename, so a bump orphans old renders instead of serving them.
         */
        const val FILE_PREFIX = "r1"
        const val ENGINE_TAG_BYTES = 3
    }
}

/** Where a page's render ended up. */
data class RenderedPage(
    val path: String,
    val widthPx: Int,
    val heightPx: Int,
    /** True when this call found an existing render rather than producing one. */
    val cached: Boolean,
    val key: String,
    /** The concrete filter `Auto` picked for this page, or null when the page's filter was chosen by the user. */
    val autoFilterId: String? = null,
)

/** The width and height of a render file, read from its header; a render is written upright, with no turn in its tags. */
private fun jpegSize(file: File): Pair<Int, Int>? {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
    return if (bounds.outWidth > 0 && bounds.outHeight > 0) bounds.outWidth to bounds.outHeight else null
}
