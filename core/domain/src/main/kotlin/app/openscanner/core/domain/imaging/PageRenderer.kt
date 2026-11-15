// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsLog
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.domain.ops.RecipeOpStep
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.Recipe
import app.openscanner.engine.imaging.EncodedPixels
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PagePixels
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
     * @param current false when [page] carries a variant of its own recipe rather than the recipe it is stored with (the bare
     *   crop the filter swatches are made from, the unturned page the orientation check reads). Such a render is written and
     *   cached like any other, but it does not replace the page's render: pruning on its behalf deleted the render the page
     *   records, so opening the filter strip threw away the finished page and the next export or view drew it again.
     * @param quality the JPEG quality of the render (A4c-012). The render is encoded once, at the end, at this quality
     *   (A2-D05), so an export that wants a smaller file asks for the page at its own quality instead of encoding the render a
     *   second time. Each quality is its own cache entry; one other than [ImageOps.RENDER_QUALITY] is a variant like a swatch
     *   base and never replaces the page's render.
     * @param straightened the review screen's in-memory cache of the straightened page (S5-008). When given, a render whose crop,
     *   turn and clean-up are the same as one already straightened does not warp the page again: it runs the look's steps on that
     *   picture. The result is the same bytes a render without the cache makes. A preview never uses it.
     */
    suspend fun render(
        page: Page,
        preview: Boolean = false,
        current: Boolean = true,
        quality: Int = ImageOps.RENDER_QUALITY,
        straightened: StraightenedCache? = null,
    ): OsResult<RenderedPage> =
        withContext(dispatchers.io) {
            val recipe = page.recipe
            val key = renderKey(page, recipe, quality)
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
                if (straightened != null && !preview) {
                    renderStaged(straightened, page, recipe, bytes, quality)
                } else {
                    pipeline.run(StepInput(bytes, page, recipe, preview), quality)
                }
            } catch (_: OutOfMemoryError) {
                return@withContext OsResult.failure<RenderedPage>(OsError.Failed("error_page_too_large"))
            }
            // The picture was made but could not be encoded: almost always a full heap. The original is not the render the key
            // names, so it is not handed back as one.
            if (RenderPipeline.ENCODE_ID in output.failedSteps) {
                return@withContext OsResult.failure<RenderedPage>(OsError.Failed("error_page_too_large"))
            }
            if (output.jpeg === bytes || output.jpeg.contentEquals(bytes)) {
                // Every step was a no-op - an untouched page with no crop - so the render is the
                // original and there is nothing to write. The size is the original's: the page's own is its last render's.
                val (width, height) = UprightBitmap.sizeOf(original.absolutePath) ?: (page.width to page.height)
                return@withContext OsResult.success(
                    RenderedPage(original.absolutePath, width, height, cached = false, key),
                )
            }

            // A preview goes to a file of its own. Under the full render's name it would replace the render that every export and
            // the next review are made from, with a picture at the screen's size.
            // A render that lost a failed step is not the render its key names (the key lists every active step), so it is kept
            // under a name the cache never matches, and the next run tries the step again.
            val kept = when {
                preview -> File(target.parentFile, "$PREVIEW_PREFIX${target.name}")
                output.failedSteps.isNotEmpty() -> File(target.parentFile, "$PARTIAL_PREFIX${target.name}")
                else -> target
            }
            // The original lives in the document's own folder. Gone now, the document was purged while this render ran: writing the
            // render would make its folder again, empty but for this file, and nothing would ever remove it (R14a-014).
            if (!original.isFile) return@withContext OsResult.failure<RenderedPage>(OsError.NotFound)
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
            // A render at another quality (an export's) is a variant: the page's own render stays.
            if (kept == target && current && quality == ImageOps.RENDER_QUALITY) {
                fileStore.pruneRenders(page.documentId, page.id, keep = kept)
                // The partial and preview renders are not named `render_`, so the prune above never saw them (R14a-010): every
                // failed step and every preview of an earlier recipe stayed on disk for good. A complete render supersedes them all.
                deleteBeside(kept, PARTIAL_PREFIX, PREVIEW_PREFIX, keep = null)
            } else if (kept.name.startsWith(PARTIAL_PREFIX)) {
                // Only the newest partial render is ever read again; the ones of earlier recipes are left behind otherwise.
                deleteBeside(kept, PARTIAL_PREFIX, keep = kept)
            }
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
     *
     * The render's JPEG [quality] is part of it (A4c-012): the shipped quality keeps the plain key, and any other quality is a
     * key of its own, so an export's smaller render is never served as the page's render, nor the other way round.
     */
    fun renderKey(page: Page, recipe: Recipe, quality: Int = ImageOps.RENDER_QUALITY): String {
        // The recipe's own hash plus every running step's engine version: two builds with different
        // engines therefore cannot read each other's renders (ARD 7.4).
        val recipeHash = recipe.contentHash().take(24)
        val plain = "$recipeHash-${engineTag(recipe)}-$FILE_PREFIX"
        val q = quality.coerceIn(1, MAX_QUALITY)
        return if (q == ImageOps.RENDER_QUALITY) plain else "$plain-q$q"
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

    /** Deletes the files beside [file] whose names start with one of [prefixes], except [keep] and its `.auto` label. */
    private fun deleteBeside(file: File, vararg prefixes: String, keep: File?) {
        file.parentFile?.listFiles { other ->
            other.isFile && prefixes.any { other.name.startsWith(it) } && (keep == null || !other.name.startsWith(keep.name))
        }?.forEach { it.delete() }
    }

    private fun autoOf(render: File): String? = autoFile(render).takeIf {
        it.isFile
    }?.let { runCatching { it.readText() }.getOrNull() }?.takeIf { it.isNotBlank() }

    /** True when a render for this recipe (at [quality]) already exists, without producing one. */
    fun hasRender(page: Page, recipe: Recipe, quality: Int = ImageOps.RENDER_QUALITY): Boolean =
        fileStore.renderFile(page.documentId, page.id, renderKey(page, recipe, quality)).isFile

    /**
     * A render run in two stages (S5-008): the steps up to the look (the warp, the recipe's early operations, the turn) and then the
     * steps after it (the filter, the paper, the eraser). The first stage is cached by what it depends on; the second always runs, so
     * a look change costs the look alone. The stages are the pipeline's own steps in their own order, and the same closing and
     * failure rules as [RenderPipeline.run]; only the encode is shared.
     */
    private suspend fun renderStaged(
        cache: StraightenedCache,
        page: Page,
        recipe: Recipe,
        bytes: ByteArray,
        quality: Int,
    ): StepOutput {
        val steps = pipeline.activeSteps()
        val split = steps.indexOfFirst { it.id in LOOK_STEP_IDS }.let { if (it < 0) steps.size else it }
        val early = steps.subList(0, split)
        val late = steps.subList(split, steps.size)

        val key = straightenKey(page, recipe)
        val cached = cache.get(key)
        val straightenedPage = cached ?: runSteps(early, page, recipe, EncodedPixels(bytes), 0, 0)
        // A stage that lost a step is not the one its key names, so it is used once and not kept (as a render is not cached then).
        val kept = cached != null || straightenedPage.failedSteps.isEmpty()
        if (kept && cached == null) cache.put(key, straightenedPage)
        var looked: StagedPixels? = null
        try {
            val after = runSteps(late, page, recipe, straightenedPage.pixels, straightenedPage.widthPx, straightenedPage.heightPx)
            looked = after
            val engines = straightenedPage.engines + after.engines
            val failed = straightenedPage.failedSteps + after.failedSteps
            val untouched = straightenedPage.pixels as? EncodedPixels
            // Nothing changed the picture: the render is the original's own bytes, as RenderPipeline.run returns them.
            if (untouched != null && after.pixels === untouched) {
                return StepOutput(untouched.jpeg, after.widthPx, after.heightPx, engines, failed)
            }
            // The encode is the one step that cannot be skipped; a render that fails here is not kept under its key.
            val encoded = EncodeStep(quality).encode(after.pixels)
                ?: return StepOutput(bytes, 0, 0, engines, failed + RenderPipeline.ENCODE_ID)
            return StepOutput(encoded, after.widthPx, after.heightPx, engines, failed)
        } finally {
            // The stage the cache keeps is not closed; a stage it does not keep is, and so is the picture the look steps made.
            if (!kept) straightenedPage.pixels.close()
            looked?.let { if (it.pixels !== straightenedPage.pixels) it.pixels.close() }
        }
    }

    /** The steps of [steps] over [opened], each on the picture the one before made, as [RenderPipeline.run] does, short of the encode. */
    private suspend fun runSteps(
        steps: List<PipelineStep>,
        page: Page,
        recipe: Recipe,
        opened: PagePixels,
        openedWidth: Int,
        openedHeight: Int,
    ): StagedPixels {
        var current: PagePixels = opened
        var width = openedWidth
        var height = openedHeight
        var engines = emptyMap<String, String>()
        val failed = ArrayList<String>()
        try {
            for (step in steps) {
                if (step is RecipeOpStep && step.versionsFor(recipe).isEmpty()) continue
                val stepInput = StepInput(current, page, recipe, false)
                val result = step.process(stepInput)
                if (!result.isSuccess) {
                    failed += step.id
                    continue
                }
                val output = result.getOrNull() ?: continue
                engines = engines + output.engines
                val next = output.pixels
                val unchanged = next === current || (next is EncodedPixels && stepInput.isOwnBytes(next.jpeg))
                if (unchanged) continue
                if (output.widthPx > 0 && output.heightPx > 0) {
                    width = output.widthPx
                    height = output.heightPx
                }
                if (current !== opened) current.close()
                current = next
            }
        } catch (failure: Throwable) {
            if (current !== opened) current.close()
            throw failure
        }
        return StagedPixels(current, width, height, engines, failed)
    }

    /**
     * What decides the straightened picture: the page, its original, every recipe value except the look (filter, sliders and paper)
     * and the engines that run. The look is left out on purpose, so a look change finds the picture it needs.
     */
    private fun straightenKey(page: Page, recipe: Recipe): String {
        val lookless = recipe.copy(filter = FilterRef(), adjust = Adjustments(), pageSize = PageSize())
        return "${page.id.value}|${page.originalPath}|${lookless.contentHash()}|${engineTag(recipe)}"
    }

    private fun PipelineStep.engineVersion(): String = when (id) {
        "warp" -> EngineVersions.WARP
        "rotate" -> EngineVersions.ROTATE
        "filter" -> EngineVersions.FILTERS
        "compose" -> EngineVersions.COMPOSE
        else -> id
    }
    private companion object {
        /**
         * The steps that come after the look (filter, paper, the eraser's late operations). Every step before them is the straightened
         * stage. The ids are the steps' own, as [engineVersion] names them.
         */
        val LOOK_STEP_IDS: Set<String> = setOf("filter", "compose", RecipeOpStep.LATE_ID)

        /**
         * Bumped when the encoder changes in a way the engine versions cannot express. It is part of
         * the filename, so a bump orphans old renders instead of serving them.
         *
         * r2 (2026-10-29, A2-D05): a render is encoded once, at the end, instead of once per step, so every page is drawn again,
         * once, with the generations it used to lose.
         */
        const val FILE_PREFIX = "r2"

        /** The names of a render that lost a failed step, and of a preview, in front of the render's own name. */
        const val PARTIAL_PREFIX = "partial-"
        const val PREVIEW_PREFIX = "preview-"
        const val MAX_QUALITY = 100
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

/**
 * A render's picture after the steps before the look (S5-008): the straightened page as a picture, the size it has, the engines
 * that ran, and the steps that failed. Its pixels are the picture's own memory and are closed by whoever holds it last.
 */
internal class StagedPixels(
    val pixels: PagePixels,
    val widthPx: Int,
    val heightPx: Int,
    val engines: Map<String, String>,
    val failedSteps: List<String>,
)

/**
 * The straightened pages the review screen keeps while it is open (S5-008): the last [capacity] pages' pictures, least recently
 * used first out. A look change on a page whose crop, turn and clean-up are unchanged runs its look alone, and gives the same bytes
 * a full render would. It holds the picture's memory, so the screen clears it when it closes.
 */
class StraightenedCache(private val capacity: Int = DEFAULT_CAPACITY) {
    private val entries = LinkedHashMap<String, StagedPixels>(capacity + 1, LOAD_FACTOR, true)

    internal fun get(key: String): StagedPixels? = synchronized(this) { entries[key] }

    /** Keeps [staged] under [key], and closes the picture of whichever entry it pushes out. */
    internal fun put(key: String, staged: StagedPixels) {
        synchronized(this) {
            entries.put(key, staged)?.takeIf { it !== staged }?.pixels?.close()
            while (entries.size > capacity) {
                entries.remove(entries.keys.first())?.pixels?.close()
            }
        }
    }

    /** Gives every kept picture's memory back and forgets them. Safe to call more than once. */
    fun clear() = synchronized(this) {
        entries.values.forEach { it.pixels.close() }
        entries.clear()
    }

    private companion object {
        /** The current page and the one before it: a look change needs only the current one, the second makes going back cheap. */
        const val DEFAULT_CAPACITY = 2
        const val LOAD_FACTOR = 0.75f
    }
}
