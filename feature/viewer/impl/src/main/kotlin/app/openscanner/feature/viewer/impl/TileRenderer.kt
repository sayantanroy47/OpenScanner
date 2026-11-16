// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.common.EngineMemory
import app.openscanner.core.domain.ocr.ForegroundRenders
import app.openscanner.engine.pdf.cache.BudgetCache
import app.openscanner.engine.pdf.tiles.RenderLevels
import app.openscanner.engine.pdf.tiles.TileGrid
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.tiles.TileScheduler
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

/**
 * Draws the tiles the viewer asks for, keeps the ones it has within a memory budget, and abandons the ones it no longer wants
 * (M3 3.1, FR-VWR-001: progressive tiles, cancelled when they scroll out of view).
 *
 * The owner says which tiles it wants now, most wanted first; the renderer starts the ones it does not have, up to the
 * scheduler's limit, and cancels the ones nothing wants any more. A finished tile is turned into an image by [toImage] and put
 * in the cache, and [onImagesChanged] is told the whole set, so the screen redraws from one consistent snapshot. Images that
 * the budget pushes out are simply dropped: a tile wanted again is rendered again.
 *
 * Everything here runs on [scope]'s dispatcher, which is the main thread in the app, so the cache and the job map need no lock.
 */
internal class TileRenderer<T : Any>(
    private val document: PdfDocument,
    private val scope: CoroutineScope,
    private val sizeOf: (Int) -> PdfSize,
    budgetBytes: Long,
    private val sizeOfImage: (T) -> Long,
    /** Turns a rendered tile into the image held for it. The request says where the tile sits, for the reading themes. */
    private val toImage: suspend (TileRequest, RenderedTile) -> T,
    private val onImagesChanged: (Map<TileKey, T>) -> Unit,
    /** Told after every render ends, however it ended, so the owner can ask for the next tiles it wants. */
    private val onFinished: () -> Unit,
    /** The crop of a page in points, when the page is drawn trimmed (trim margins, M4 4.4); null for the whole page. */
    private val originOf: (Int) -> PdfRect? = { null },
    /** Frees an image the renderer has let go of, for a bitmap that holds native memory. Called only once the owner has the new set. */
    private val recycle: (T) -> Unit = {},
    /**
     * Told while a tile is being drawn, so the background reading of text waits between its pages instead of holding the CPU the
     * tile's picture is made on (R4 FR1). The app's shared signal unless a test gives its own.
     */
    private val foreground: ForegroundRenders = ForegroundRenders.Shared,
) : EngineMemory.Releasable {
    private val scheduler = TileScheduler(maxInFlight = MAX_IN_FLIGHT)
    private val jobs = HashMap<TileKey, Job>()

    /** Held while [jobs] has a render in flight, and released when it has none (or the renderer closes). */
    private var claim: ForegroundRenders.Claim? = null

    /** Images the cache let go of since the owner was last told the set. They are recycled after it is told, never before. */
    private val dropped = ArrayList<T>()
    private val images = BudgetCache<TileKey, T>(
        budget = budgetBytes,
        sizeOf = sizeOfImage,
        onEvict = { _, image -> dropped += image },
    )

    /** Registered while the renderer is open, so a memory trim reaches the tiles it holds (ARD 9, 12.5). */
    private val registration: EngineMemory.Registration = EngineMemory.register(this)

    /**
     * The tiles the document could not draw, after [MAX_RENDER_ATTEMPTS] tries. They are not asked for again: a page that cannot
     * be drawn would otherwise be rendered again every time the owner refreshes, one render after another, with nothing to show.
     */
    private val unrenderable = HashSet<TileKey>()

    /**
     * The failed renders of each tile so far. One failure can be transient (a parser process that is busy or restarting), so a tile
     * is given up only once it has failed several times in a row.
     */
    private val failures = HashMap<TileKey, Int>()

    /** The images held, by tile. */
    val held: Map<TileKey, T> get() = images.snapshot()

    /** The tiles that have an image. */
    fun readyKeys(): Set<TileKey> = images.keys()

    /**
     * Makes the wanted tiles happen: starts what is missing, cancels what is no longer wanted. Most wanted comes first. The tiles
     * that are wanted are touched in the cache, so the least recently used ones are the ones nothing on screen wants.
     */
    fun update(wanted: List<TileKey>) {
        images.touch(wanted)
        val plan = scheduler.plan(wanted.filterNot { it in unrenderable }, ready = images.keys())
        plan.cancel.forEach { key -> jobs.remove(key)?.cancel() }
        // Lazy, so the job is in `jobs` before it runs: a render that returns at once must find itself there to release its slot.
        plan.start.forEach { key ->
            val job = scope.launch(start = CoroutineStart.LAZY) { render(key) }
            jobs[key] = job
            job.start()
        }
        holdWhileDrawing()
    }

    /**
     * Drops every tile of [page] and stops its renders. An edit changed what the page draws (annotations are drawn into its tiles),
     * so the tiles are drawn again from the document the next time the owner asks for them (M3 3.3).
     */
    fun forgetPage(page: Int) {
        jobs.keys.filter { it.page == page }.forEach { key ->
            jobs.remove(key)?.cancel()
            scheduler.finished(key)
        }
        images.keys().filter { it.page == page }.forEach { key -> images.remove(key)?.let { dropped += it } }
        unrenderable.removeAll { it.page == page }
        failures.keys.removeAll { it.page == page }
        holdWhileDrawing()
        publish()
    }

    /**
     * Drops every image and stops every render, and the renderer carries on: the owner asks for the tiles again. Used when what a
     * page draws changes (its colours, its layers, its trim box), so nothing drawn before is kept. The renderer stays in use.
     */
    fun reset() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        scheduler.clear()
        images.clear()
        unrenderable.clear()
        failures.clear()
        holdWhileDrawing()
        publish()
    }

    /**
     * Drops every image and stops every render. The renderer is not used afterwards. The images are let go, not recycled: the
     * owner may still hold the last set it was given, and it can draw from it until it lets the renderer go.
     */
    fun close() {
        registration.unregister()
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        holdWhileDrawing()
        scheduler.clear()
        images.clear()
        dropped.clear()
        unrenderable.clear()
        failures.clear()
    }

    /**
     * Drops tiles when the system is short of memory. Called on the main thread, as every trim is.
     *
     * A moderate trim keeps the half of the tiles used most recently, which are the ones on screen. A critical trim drops them
     * all and asks for the tiles on screen again. Once the app is off screen, nothing is asked for: nothing is being drawn.
     */
    override fun release(level: Int) {
        when {
            level >= EngineMemory.TRIM_CRITICAL -> images.clear()
            level >= EngineMemory.TRIM_MODERATE -> images.trimTo(images.budget / 2)
            else -> return
        }
        publish()
        if (level < EngineMemory.TRIM_UI_HIDDEN) onFinished()
    }

    /**
     * Tells the owner the images held now, and only then frees the ones the cache let go of: no draw of the owner's can still be
     * reading a bitmap that has been recycled.
     */
    private fun publish() {
        onImagesChanged(images.snapshot())
        dropped.forEach(recycle)
        dropped.clear()
    }

    private suspend fun render(key: TileKey) {
        val self = currentCoroutineContext()[Job]
        try {
            val request = requestFor(key)
            val tile = document.renderTile(request)
            if (tile == null) {
                // The page could not be drawn this time: the page keeps its coarser image until a render succeeds or gives up.
                countFailure(key)
            } else {
                failures.remove(key)
                val image = toImage(request, tile)
                images.put(key, image)
                publish()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            countFailure(key)
        } finally {
            // A job that was cancelled may still reach this line after the same tile was asked for again. Only the job that
            // is current for the tile is allowed to release it.
            if (jobs[key] === self) {
                jobs.remove(key)
                scheduler.finished(key)
                onFinished()
                // After the owner has asked for its next tiles, so the claim is not let go between one tile and the next.
                holdWhileDrawing()
            }
        }
    }

    /**
     * Holds the foreground claim while a render is in flight and lets it go when none is, so the background reading waits only while
     * the viewer is actually drawing (R4 FR1).
     */
    private fun holdWhileDrawing() {
        if (jobs.isNotEmpty()) {
            if (claim == null) claim = foreground.claim()
        } else {
            claim?.release()
            claim = null
        }
    }

    /** True while this renderer holds the foreground claim; for tests. */
    internal val isClaiming: Boolean get() = claim != null

    /** Counts a failed render of [key]; the tile is given up for good only after [MAX_RENDER_ATTEMPTS] failures in a row. */
    private fun countFailure(key: TileKey) {
        val tries = (failures[key] ?: 0) + 1
        if (tries >= MAX_RENDER_ATTEMPTS) {
            failures.remove(key)
            unrenderable += key
        } else {
            failures[key] = tries
        }
    }

    /** The render a tile stands for: a whole-page preview, or one tile of the grid, in the pixels of its level. */
    private fun requestFor(key: TileKey): TileRequest {
        val size = sizeOf(key.page)
        val scale = RenderLevels.scaleOf(key.level)
        val pageWidth = pixelsOf(size.width, scale)
        val pageHeight = pixelsOf(size.height, scale)
        // A page drawn cropped (trim margins) starts its tiles at the crop's corner, so the grid covers the cropped area only.
        val crop = originOf(key.page)
        val originX = if (crop == null) 0 else floor(crop.left * scale).toInt()
        val originY = if (crop == null) 0 else floor(crop.top * scale).toInt()
        if (key.isPreview) return TileRequest(key.page, scale, originX, originY, pageWidth, pageHeight)
        val tile = TileGrid.tileSizeFor(key.level)
        val left = key.column * tile
        val top = key.row * tile
        return TileRequest(
            page = key.page,
            scale = scale,
            left = originX + left,
            top = originY + top,
            width = min(tile, pageWidth - left).coerceAtLeast(1),
            height = min(tile, pageHeight - top).coerceAtLeast(1),
        )
    }

    companion object {
        /** Renders at once: enough to keep a fling filled without starving the first tile on screen. */
        const val MAX_IN_FLIGHT = 4

        /** How many times a tile is tried before it is given up: a failed render is often a moment's trouble, not the page itself. */
        const val MAX_RENDER_ATTEMPTS = 3

        /** The pixels of a page dimension at a scale, rounded up so a tile never misses the page's last pixel. */
        fun pixelsOf(points: Float, scale: Float): Int = ceil(points * scale).toInt().coerceAtLeast(1)
    }
}
