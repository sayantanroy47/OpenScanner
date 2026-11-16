// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.native

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.EngineVersions
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.BilevelResult
import app.openscanner.engine.imaging.EncodedPixels
import app.openscanner.engine.imaging.FilterOp
import app.openscanner.engine.imaging.FilterPlan
import app.openscanner.engine.imaging.HANDOFF_QUALITY
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PageAnalysis
import app.openscanner.engine.imaging.PageLighting
import app.openscanner.engine.imaging.PagePixels
import app.openscanner.engine.imaging.PerspectiveGeometry
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.imaging.PixelImagePixels
import app.openscanner.engine.imaging.RedactRegion
import app.openscanner.engine.imaging.RenderSize
import app.openscanner.engine.imaging.SheetPiece
import app.openscanner.engine.imaging.WarpResult
import app.openscanner.engine.imaging.filters.NativeFilters
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The imaging operations (ARD 8, FR-EDT-001..006).
 *
 * What is exact here: crop, straighten, rotate, thumbnail, paper composition and the default
 * black-and-white threshold. What is deliberately approximate: perspective correction for a page
 * whose corners are not already axis-aligned, which is drawn back through `Canvas` rather than sampled
 * per output pixel. At the resolutions the review screen renders - a screen-sized quad, not a
 * print-sized one - the difference is not visible, and the honest place to fix it is a proper
 * resampling warp with the native stack Phase 13 brings.
 *
 * Every operation is a pure function of its input bytes and the recipe values it is given, so the
 * render cache key in ARD 7.4 holds: the same page and the same recipe produce the same bytes.
 *
 * A render's steps use the pixel operations (A2-D05): each hands its result on as a bitmap ([BitmapPixels]) and the render is
 * encoded once, at the end. The byte operations are the same code with one decode before and one encode after, for callers
 * that hold a single JPEG. A pixel operation reads the picture it is given and never recycles it; what it makes is the
 * caller's to close.
 */
class AndroidImageOps(
    private val dispatchers: AppDispatchers,
    /** The width a render targets on the long edge; a review preview uses a fraction of it. */
    private val renderLongEdgePx: Int = DEFAULT_RENDER_LONG_EDGE,
    /**
     * The most pixels a straightened page may have (M1 1.24). A page's shape comes from the outline the detector found, and a
     * narrow or odd outline asked for a picture dozens of times taller than it was wide: found when one page of a hundred
     * made a 40-megapixel render and the filter after it took 300 MB.
     */
    private val maxWarpPixels: Long = DEFAULT_MAX_WARP_PIXELS,
    /**
     * How many pixel operations may run at once. Each holds 100 MB or more of bitmaps, and on the unbounded IO pool a grid of
     * thumbnails, the swatches and an export ran together; the app passes the tier's worker parallelism.
     */
    pixelParallelism: Int = DEFAULT_PIXEL_PARALLELISM,
    /**
     * The longest side, in pixels, a photograph is decoded to before its page is straightened (S5-009). The app passes the device
     * tier's value: a 48-50 MP phone photo decoded to the default's 3,508 px puts a page under 300 dpi on A4.
     */
    private val decodeLongEdgePx: Int = DEFAULT_DECODE_LONG_EDGE,
    /**
     * The shadow model (S6-D01, SH1), for the colour looks' shadow step ([FilterOp.Shadows.learned]). Null, or a model that
     * cannot run or finds no shadow, leaves that step to the classic pass alone, as before the model.
     */
    private val pageLighting: PageLighting? = null,
) : ImageOps {
    override val engineVersion: String = EngineVersions.WARP

    /** Where the decode, draw and encode of every operation but [analyse] and [bilevel] run; bounded by `pixelParallelism`. */
    private val pixels = dispatchers.limited("imaging", pixelParallelism)

    /**
     * Straightens the page.
     *
     * The path is: decode at a bounded size → build the source polygon from the quad → map it onto
     * the output rectangle with a perspective `Matrix` → draw. `Matrix.setPolyToPoly` solves the
     * homography for us, which is the one piece of this that is worth not writing by hand.
     */
    override suspend fun warp(jpeg: ByteArray, quad: Quad, outWidthPx: Int): WarpResult =
        encodedVia(jpeg) { page ->
            warpSized(page, quad) { _, _, aspect ->
                val width = outWidthPx.coerceAtLeast(MIN_EDGE_PX)
                width to (width / aspect).roundToInt().coerceAtLeast(MIN_EDGE_PX)
            }
        }

    /** The page at its own resolution in the decoded photograph, never enlarged ([RenderSize.native], A2-D04). */
    override suspend fun warpNative(
        jpeg: ByteArray,
        quad: Quad,
        maxShortEdgePx: Int,
        scale: Float,
        focalOfLongEdge: Float?,
    ): WarpResult = encodedVia(jpeg) { page -> warpNative(page, quad, maxShortEdgePx, scale, focalOfLongEdge) }

    /** [warpNative] on a render's picture, kept as pixels for the next step (A2-D05). */
    override suspend fun warpNative(
        page: PagePixels,
        quad: Quad,
        maxShortEdgePx: Int,
        scale: Float,
        focalOfLongEdge: Float?,
    ): PagePixels =
        warpSized(page, quad, focalOfLongEdge) { measuredWidth, measuredHeight, aspect ->
            RenderSize.native(measuredWidth, measuredHeight, aspect, maxShortEdgePx, scale)
        }

    /**
     * The warp itself, drawn at the size [size] picks from the page's measured width and height in the decoded photograph
     * and its true width over height. [page] itself comes back when the page cannot be measured or mapped.
     */
    private suspend fun warpSized(
        page: PagePixels,
        quad: Quad,
        focalOfLongEdge: Float? = null,
        size: (measuredWidth: Float, measuredHeight: Float, aspect: Float) -> Pair<Int, Int>,
    ): PagePixels =
        withContext(pixels) {
            val decoded = sourceOf(page, decodeLongEdgePx) ?: return@withContext page
            val inDecoded = quad.scaledTo(decoded.bitmap.width.toFloat(), decoded.bitmap.height.toFloat())
            val measuredWidth = (
                distance(inDecoded.topLeft, inDecoded.topRight) + distance(inDecoded.bottomLeft, inDecoded.bottomRight)
            ) / 2f
            val measuredHeight = (
                distance(inDecoded.topLeft, inDecoded.bottomLeft) + distance(inDecoded.topRight, inDecoded.bottomRight)
            ) / 2f
            if (measuredWidth < MIN_EDGE_PX || measuredHeight < MIN_EDGE_PX) {
                decoded.release()
                return@withContext page
            }
            // The page's real shape, recovered from the perspective, rather than the average of its sides:
            // a tilted A4 stays an A4 instead of coming out a little wide (M1 1.5-08).
            val longest = max(decoded.bitmap.width, decoded.bitmap.height)
            val focalPx = focalOfLongEdge?.takeIf { it > 0f }?.let { it.toDouble() * longest }
            val aspect = PerspectiveGeometry.estimateAspect(quad, decoded.bitmap.width, decoded.bitmap.height, focalPx)
            var (targetWidth, targetHeight) = size(measuredWidth, measuredHeight, aspect)
            // The draw below samples bilinearly with no mipmaps, so a page drawn much smaller than it was photographed (the
            // review's preview is 0.4 of a full render) skipped pixels and its print came out jagged and broken. The picture
            // is first halved, with filtering, until the draw shrinks it by no more than about one and a half.
            val shrunk = shrunkForWarp(decoded.bitmap, quad, targetWidth)
            val source = if (shrunk === decoded.bitmap) {
                decoded
            } else {
                decoded.release()
                Source(shrunk, owned = true)
            }
            try {
                val sourceWidth = source.bitmap.width.toFloat()
                val sourceHeight = source.bitmap.height.toFloat()
                val corners = quad.scaledTo(sourceWidth, sourceHeight)
                val pixels = targetWidth.toLong() * targetHeight
                if (pixels > maxWarpPixels) {
                    // The same shape, smaller: the page is not made worse, only no larger than the phone can afford.
                    val shrink = kotlin.math.sqrt(maxWarpPixels.toDouble() / pixels)
                    targetWidth = (targetWidth * shrink).roundToInt().coerceAtLeast(MIN_EDGE_PX)
                    targetHeight = (targetHeight * shrink).roundToInt().coerceAtLeast(MIN_EDGE_PX)
                }

                val matrix = Matrix()
                val sourcePoints = floatArrayOf(
                    corners.topLeft.x, corners.topLeft.y,
                    corners.topRight.x, corners.topRight.y,
                    corners.bottomRight.x, corners.bottomRight.y,
                    corners.bottomLeft.x, corners.bottomLeft.y,
                )
                val targetPoints = floatArrayOf(
                    0f, 0f,
                    targetWidth.toFloat(), 0f,
                    targetWidth.toFloat(), targetHeight.toFloat(),
                    0f, targetHeight.toFloat(),
                )
                // setPolyToPoly with four point pairs is exactly the homography a page needs.
                if (!matrix.setPolyToPoly(sourcePoints, 0, targetPoints, 0, 4)) {
                    return@withContext page
                }

                val output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                output.eraseColor(android.graphics.Color.WHITE)
                Canvas(output).drawBitmap(source.bitmap, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
                BitmapPixels(output)
            } finally {
                source.release()
            }
        }

    /**
     * [source] halved until the quad's width in it is under 1.5 times [outWidthPx]; the same bitmap when it already is. [source]
     * itself is never recycled here, only the halves made on the way.
     */
    private fun shrunkForWarp(source: Bitmap, quad: Quad, outWidthPx: Int): Bitmap {
        val corners = quad.scaledTo(source.width.toFloat(), source.height.toFloat())
        val quadWidth = max(distance(corners.topLeft, corners.topRight), distance(corners.bottomLeft, corners.bottomRight))
        var current = source
        var width = quadWidth
        val smallest = MIN_EDGE_PX * 2
        while (width > outWidthPx * MAX_WARP_MINIFICATION && current.width > smallest && current.height > smallest) {
            val half = Bitmap.createScaledBitmap(current, current.width / 2, current.height / 2, true)
            if (current !== source) current.recycle()
            current = half
            width /= 2f
        }
        return current
    }

    /**
     * Applies the filter and the slider adjustments (FR-EDT-004, FR-EDT-005).
     *
     * The look is a [FilterPlan], an ordered list of native operations, run in place on a working copy of the page;
     * brightness and contrast are one linear colour-matrix pass at the end (a threshold's output has no tones left to
     * shift, so they are skipped for black and white). The filter's *strength* is a blend between the original and the
     * result, which is what makes "Whiteboard at 60 %" mean something. Everything here is deterministic: the same
     * bytes and the same recipe give the same output, which is what lets a render be cached by its recipe.
     */
    override suspend fun applyFilter(
        jpeg: ByteArray,
        filter: FilterRef,
        adjust: Adjustments,
    ): WarpResult = encodedVia(jpeg) { page -> applyFilter(page, filter, adjust) }

    /** [applyFilter] on a render's picture, kept as pixels for the next step (A2-D05); [page] itself when nothing changes. */
    override suspend fun applyFilter(
        page: PagePixels,
        filter: FilterRef,
        adjust: Adjustments,
    ): PagePixels = withContext(pixels) {
        val plan = FilterPlan.of(filter, adjust)
        val linear = FilterPlan.needsLinear(adjust, plan)
        // Nothing to do ("Original" with neutral sliders): the picture goes on as it is, and the page is not decoded at all.
        if (plan.isEmpty() && !linear) return@withContext page
        var source = sourceOf(page, decodeLongEdgePx) ?: return@withContext page
        try {
            var work = source.bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: return@withContext page
            var ran = runCatching { plan.forEach { op -> run(work, op) } }
            if (ran.isFailure) {
                // The native filters need float working planes the size of the page, and a refused allocation is the usual
                // failure. Half the size needs a quarter of the memory, and a filtered page at half size is closer to what
                // was asked for than the unfiltered one.
                work.recycle()
                val half = runCatching {
                    Bitmap.createScaledBitmap(
                        source.bitmap,
                        max(1, source.bitmap.width / 2),
                        max(1, source.bitmap.height / 2),
                        true,
                    )
                }.getOrNull() ?: return@withContext page
                if (half !== source.bitmap) {
                    source.release()
                    source = Source(half, owned = true)
                }
                work = source.bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: return@withContext page
                ran = runCatching { plan.forEach { op -> run(work, op) } }
            }
            if (ran.isFailure) {
                // Still out of memory: the page is left as it was rather than failing the render, since an unfiltered
                // page is still the page.
                work.recycle()
                return@withContext page
            }
            // A partial strength blends the finished look back over the original. A threshold has no partial form.
            val blends = filter.strength < 1f && FilterOp.Binarize !in plan
            // Without a blend the original is not read again: a decoded copy goes now, so the linear pass below does not hold
            // a third page-sized bitmap.
            if (!blends) source.release()

            var result = work
            if (linear) {
                val shifted = Bitmap.createBitmap(work.width, work.height, Bitmap.Config.ARGB_8888)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = android.graphics.ColorMatrixColorFilter(linearMatrix(adjust))
                }
                Canvas(shifted).drawBitmap(work, 0f, 0f, paint)
                work.recycle()
                result = shifted
            }
            val blended = if (blends) {
                val mixed = source.bitmap.copy(Bitmap.Config.ARGB_8888, true)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (filter.strength * ALPHA_MAX).roundToInt() }
                Canvas(mixed).drawBitmap(result, 0f, 0f, paint)
                result.recycle()
                mixed
            } else {
                result
            }
            BitmapPixels(blended)
        } finally {
            source.release()
        }
    }

    private fun run(bitmap: Bitmap, op: FilterOp) {
        when (op) {
            FilterOp.Gray -> {
                NativeFilters.gray(bitmap)
            }

            is FilterOp.WhiteBalance -> {
                NativeFilters.whiteBalance(bitmap, op.strength)
            }

            is FilterOp.Shadows -> {
                // A colour look: the model's lighting goes first, then the classic pass evens out what is left, never lifting
                // anything above the paper once the page has been relit.
                val relit = op.learned && relight(bitmap, op.strength)
                NativeFilters.removeShadows(bitmap, op.strength, afterRelight = relit)
            }

            is FilterOp.Whiten -> {
                NativeFilters.whiten(bitmap, op.strength)
            }

            is FilterOp.Saturate -> {
                NativeFilters.saturate(bitmap, op.factor)
            }

            is FilterOp.Unsharp -> {
                NativeFilters.unsharp(bitmap, op.amount, op.radius)
            }

            // The look's picture is the soft black and white (R4 F1-004); the one-bit export thresholds hard in [thresholded].
            FilterOp.Binarize -> {
                NativeFilters.binarizeSoft(bitmap, NativeFilters.windowFor(bitmap.width, bitmap.height))
            }
        }
    }

    /**
     * Divides out the lighting the shadow model sees on [bitmap] (SH1), when there is a model and it finds a shadow. The model
     * looks at the page squashed to its square; the division runs at the page's own size. A model that fails is the classic
     * pass's to cover: it never fails the render. True when the page was relit.
     */
    private fun relight(bitmap: Bitmap, strength: Float): Boolean {
        val lighting = pageLighting ?: return false
        val map = runCatching { lighting.lightingOf(NativeFilters.lightingInput(bitmap, lighting.size)) }.getOrNull()
            ?: return false
        NativeFilters.relight(bitmap, map, lighting.size, strength)
        return true
    }

    /** Draws each piece into its rectangle of a white sheet (M1 1.7-03); a piece that cannot be decoded is left blank. */
    override suspend fun composeSheet(widthPx: Int, heightPx: Int, pieces: List<SheetPiece>): WarpResult =
        withContext(pixels) {
            val output = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            try {
                output.eraseColor(android.graphics.Color.WHITE)
                val canvas = Canvas(output)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                pieces.forEach { piece ->
                    // Decoded no larger than twice the rectangle it is drawn into: the draw throws the rest away, and twice keeps
                    // the filtered shrink from aliasing. A sheet of four card-sized pieces decoded each at 3508 px before.
                    val pieceEdge = (max(piece.width, piece.height) * 2).coerceIn(MIN_EDGE_PX, decodeLongEdgePx)
                    val source = decode(piece.jpeg, pieceEdge) ?: return@forEach
                    try {
                        canvas.drawBitmap(
                            source,
                            null,
                            RectF(
                                piece.left.toFloat(),
                                piece.top.toFloat(),
                                (piece.left + piece.width).toFloat(),
                                (piece.top + piece.height).toFloat(),
                            ),
                            paint,
                        )
                    } finally {
                        source.recycle()
                    }
                }
                WarpResult(encodeJpeg(output, RENDER_QUALITY) ?: ByteArray(0), widthPx, heightPx)
            } finally {
                // A piece whose decode throws (out of memory) no longer leaves the sheet's own bitmap behind.
                output.recycle()
            }
        }

    /** Composes the page onto paper, or leaves it alone for `AUTO` (FR-EDT-006). */
    override suspend fun compose(jpeg: ByteArray, pageSize: PageSize): WarpResult =
        encodedVia(jpeg) { page -> compose(page, pageSize) }

    /** [compose] on a render's picture, kept as pixels (A2-D05); [page] itself when there is no sheet and no margin. */
    override suspend fun compose(page: PagePixels, pageSize: PageSize): PagePixels =
        withContext(pixels) {
            // No sheet and no margin: the page is unchanged, so it goes on as it is and without a decode.
            if (!pageSize.hasSheet && pageSize.marginMm == 0f) return@withContext page
            val source = sourceOf(page, decodeLongEdgePx) ?: return@withContext page
            try {
                val bitmap = source.bitmap
                if (!pageSize.hasSheet) {
                    // A margin with no preset: inset the page on a white sheet of its own shape.
                    val margin = mmToPx(pageSize.marginMm, RENDER_DPI)
                    val width = bitmap.width + margin * 2
                    val height = bitmap.height + margin * 2
                    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    output.eraseColor(android.graphics.Color.WHITE)
                    Canvas(output).drawBitmap(
                        bitmap,
                        null,
                        RectF(margin.toFloat(), margin.toFloat(), width - margin.toFloat(), height - margin.toFloat()),
                        Paint(Paint.FILTER_BITMAP_FLAG),
                    )
                    return@withContext BitmapPixels(output)
                }

                // A real preset: the sheet is the preset's size in portrait or landscape, whichever
                // matches the page, and the page is fitted inside it (FR-EDT-006).
                val portrait = bitmap.height >= bitmap.width
                val sheetWidthMm = if (portrait) pageSize.widthMm else pageSize.heightMm
                val sheetHeightMm = if (portrait) pageSize.heightMm else pageSize.widthMm
                val sheetWidth = mmToPx(sheetWidthMm, RENDER_DPI)
                val sheetHeight = mmToPx(sheetHeightMm, RENDER_DPI)
                val margin = mmToPx(pageSize.marginMm, RENDER_DPI)
                val available = RectF(
                    margin.toFloat(),
                    margin.toFloat(),
                    (sheetWidth - margin).toFloat(),
                    (sheetHeight - margin).toFloat(),
                )

                val output = Bitmap.createBitmap(sheetWidth, sheetHeight, Bitmap.Config.ARGB_8888)
                output.eraseColor(android.graphics.Color.WHITE)
                val destination = fitted(bitmap, available, pageSize.fit)
                Canvas(output).drawBitmap(
                    bitmap,
                    null,
                    destination,
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
                BitmapPixels(output)
            } finally {
                source.release()
            }
        }

    /** Turns the page a few degrees to level its lines, filling the uncovered corners with paper white (FR-EDT-003). */
    override suspend fun straighten(jpeg: ByteArray, degrees: Float): WarpResult =
        encodedVia(jpeg) { page -> straighten(page, degrees) }

    /** [straighten] on a render's picture, kept as pixels (A2-D05). */
    override suspend fun straighten(page: PagePixels, degrees: Float): PagePixels =
        withContext(pixels) {
            val source = sourceOf(page, decodeLongEdgePx) ?: return@withContext page
            try {
                val bitmap = source.bitmap
                val output = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
                output.eraseColor(android.graphics.Color.WHITE)
                Canvas(output).apply {
                    rotate(degrees, bitmap.width / 2f, bitmap.height / 2f)
                    drawBitmap(bitmap, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                }
                BitmapPixels(output)
            } finally {
                source.release()
            }
        }

    /** A small luminance-and-chroma view of the page for the automatic enhancement (M1 1.6-03). */
    override suspend fun analyse(jpeg: ByteArray): PageAnalysis = analyse(EncodedPixels(jpeg))

    /** [analyse] on a render's picture: the pixels the warp left are looked at, without encoding them first (A2-D05). */
    override suspend fun analyse(page: PagePixels): PageAnalysis = withContext(dispatchers.default) {
        val source = sourceOf(page, ANALYSIS_EDGE)
            ?: return@withContext PageAnalysis(0, 0, ByteArray(0), ByteArray(0), ByteArray(0))
        try {
            val bitmap = source.bitmap
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val y = ByteArray(pixels.size)
            val u = ByteArray(pixels.size)
            val v = ByteArray(pixels.size)
            pixels.forEachIndexed { index, pixel ->
                val r = (pixel shr RED_SHIFT) and BYTE_MASK
                val g = (pixel shr GREEN_SHIFT) and BYTE_MASK
                val b = pixel and BYTE_MASK
                val luma = (LUMA_R * r + LUMA_G * g + LUMA_B * b) shr LUMA_SHIFT
                y[index] = luma.toByte()
                u[index] = (NEUTRAL + (b - luma) * U_SCALE).roundToInt().coerceIn(0, BYTE_MASK).toByte()
                v[index] = (NEUTRAL + (r - luma) * V_SCALE).roundToInt().coerceIn(0, BYTE_MASK).toByte()
            }
            PageAnalysis(bitmap.width, bitmap.height, y, u, v)
        } finally {
            source.release()
        }
    }

    /** Turns the picture a multiple of 90 degrees clockwise; the page's rotation in the recipe (FR-EDT-003). */
    override suspend fun rotate(jpeg: ByteArray, degrees: Int): WarpResult =
        encodedVia(jpeg) { page -> rotate(page, degrees) }

    /** [rotate] on a render's picture, kept as pixels (A2-D05); [page] itself for a whole turn. */
    override suspend fun rotate(page: PagePixels, degrees: Int): PagePixels =
        withContext(pixels) {
            val turn = ((degrees % FULL_TURN) + FULL_TURN) % FULL_TURN
            if (turn == 0) return@withContext page
            val source = sourceOf(page, decodeLongEdgePx) ?: return@withContext page
            try {
                val matrix = Matrix().apply { postRotate(turn.toFloat()) }
                val turned = Bitmap.createBitmap(source.bitmap, 0, 0, source.bitmap.width, source.bitmap.height, matrix, true)
                // createBitmap hands back its input for a transform that changes nothing; a quarter turn always changes it, but
                // the source may be the step before's own picture, which is not this operation's to give away.
                if (turned === source.bitmap) page else BitmapPixels(turned)
            } finally {
                source.release()
            }
        }

    override suspend fun reencode(jpeg: ByteArray, maxLongEdgePx: Int, quality: Int): WarpResult =
        withContext(pixels) {
            val source = decode(jpeg, maxEdge = maxLongEdgePx) ?: return@withContext fallback(jpeg)
            var sized = source
            try {
                sized = scaledToLongEdge(source, maxLongEdgePx)
                val encoded = encodeJpeg(sized, quality.coerceIn(1, 100)) ?: return@withContext fallback(jpeg)
                WarpResult(encoded, sized.width, sized.height)
            } finally {
                // The scaled copy too: when the encode failed it was left behind.
                if (!sized.isRecycled) sized.recycle()
                if (!source.isRecycled) source.recycle()
            }
        }

    override suspend fun bilevel(jpeg: ByteArray, maxLongEdgePx: Int): BilevelResult =
        withContext(dispatchers.default) {
            val decoded = decode(jpeg, maxEdge = maxLongEdgePx)
                ?: return@withContext BilevelResult(ByteArray(0), 0, 0)
            bilevelOf(decoded, maxLongEdgePx)
        }

    /**
     * [pixels] thresholded as they are (A5-012): a PDF page drawn to RGB goes straight to the threshold, rather than through a
     * JPEG whose ringing around the print the threshold keeps as specks. The bitmap is filled a row at a time, so the only
     * page-sized buffer besides [pixels] is the bitmap itself.
     */
    override suspend fun bilevel(pixels: PixelImage, maxLongEdgePx: Int): BilevelResult =
        withContext(dispatchers.default) {
            bilevelOf(bitmapOf(pixels), maxLongEdgePx)
        }

    /**
     * [pixels] as an ARGB bitmap of the same size, filled a row at a time, so the only page-sized buffer besides [pixels] is the
     * bitmap itself. The caller owns the bitmap.
     */
    private fun bitmapOf(pixels: PixelImage): Bitmap {
        val width = pixels.width
        val height = pixels.height
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val row = IntArray(width)
            val rgb = pixels.rgb
            for (y in 0 until height) {
                var at = y * width * PixelImage.CHANNELS
                for (x in 0 until width) {
                    val r = rgb[at].toInt() and BYTE_MASK
                    val g = rgb[at + 1].toInt() and BYTE_MASK
                    val b = rgb[at + 2].toInt() and BYTE_MASK
                    row[x] = OPAQUE or (r shl RED_SHIFT) or (g shl GREEN_SHIFT) or b
                    at += PixelImage.CHANNELS
                }
                bitmap.setPixels(row, 0, width, 0, y, width, 1)
            }
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
        return bitmap
    }

    /** [decoded] (which this takes over and recycles) limited to [maxLongEdgePx], thresholded and packed to one bit. */
    private fun bilevelOf(decoded: Bitmap, maxLongEdgePx: Int): BilevelResult {
        var current = decoded
        try {
            val sized = scaledToLongEdge(decoded, maxLongEdgePx)
            if (sized !== decoded) {
                decoded.recycle()
                current = sized
            }
            // The native filters work in place on a mutable ARGB bitmap.
            if (!current.isMutable || current.config != Bitmap.Config.ARGB_8888) {
                val page = current.copy(Bitmap.Config.ARGB_8888, true)
                current.recycle()
                current = page
            }
            val first = runCatching { thresholded(current) }
            if (first.isSuccess) return first.getOrThrow()
            // The threshold's float working planes were refused: half the size needs a quarter of the memory, and a
            // fax page at half resolution beats an export that fails. A second failure is reported to the caller.
            val half = Bitmap.createScaledBitmap(current, max(1, current.width / 2), max(1, current.height / 2), true)
            val halfPage = if (half.isMutable && half.config == Bitmap.Config.ARGB_8888) {
                half
            } else {
                half.copy(Bitmap.Config.ARGB_8888, true).also { if (it !== half) half.recycle() }
            }
            if (halfPage !== current) current.recycle()
            current = halfPage
            return thresholded(current)
        } finally {
            if (!current.isRecycled) current.recycle()
            if (!decoded.isRecycled) decoded.recycle()
        }
    }

    /** Grey, threshold and pack [page] in place; throws when the native filters cannot get their working memory. */
    private fun thresholded(page: Bitmap): BilevelResult {
        NativeFilters.gray(page)
        NativeFilters.binarize(page, NativeFilters.windowFor(page.width, page.height))
        return packBits(page)
    }

    /** One bit per pixel from a black-and-white bitmap: most significant bit first, white is 1. */
    private fun packBits(page: Bitmap): BilevelResult {
        val width = page.width
        val height = page.height
        val stride = (width + 7) / 8
        val bits = ByteArray(stride * height)
        val row = IntArray(width)
        for (y in 0 until height) {
            page.getPixels(row, 0, width, 0, y, width, 1)
            for (x in 0 until width) {
                // The picture has been thresholded, so any one channel says which it is.
                if ((row[x] and 0xFF) > MID_LUMA) {
                    val at = y * stride + (x shr 3)
                    bits[at] = (bits[at].toInt() or (0x80 shr (x and 7))).toByte()
                }
            }
        }
        return BilevelResult(bits, width, height)
    }

    /** [source] limited to [maxLongEdge] on its long side, the same bitmap when it already fits. */
    private fun scaledToLongEdge(source: Bitmap, maxLongEdge: Int): Bitmap {
        val longest = max(source.width, source.height)
        if (maxLongEdge <= 0 || longest <= maxLongEdge) return source
        val factor = maxLongEdge.toFloat() / longest
        return Bitmap.createScaledBitmap(
            source,
            max(1, (source.width * factor).roundToInt()),
            max(1, (source.height * factor).roundToInt()),
            true,
        )
    }

    /** A bounded thumbnail for the tray and the library (ARD 7.4: a thumbnail is its own cache). */
    override suspend fun thumbnail(jpeg: ByteArray, maxEdgePx: Int): WarpResult =
        withContext(pixels) {
            val source = decode(jpeg, maxEdge = maxEdgePx) ?: return@withContext fallback(jpeg)
            val encoded = encodeJpeg(source, THUMBNAIL_QUALITY)
            val width = source.width
            val height = source.height
            source.recycle()
            if (encoded == null) fallback(jpeg) else WarpResult(encoded, width, height)
        }

    /**
     * Paints each region solid black on the decoded picture and encodes it again (FR-AI-018, FR-SND-018).
     *
     * The pixels under a region are overwritten before the encode, so the output holds no copy of what was covered. A
     * picture that cannot be decoded or encoded throws: handing back the original would hand back the very content the
     * caller asked to hide.
     */
    override suspend fun redact(jpeg: ByteArray, regions: List<RedactRegion>): WarpResult =
        withContext(pixels) {
            require(regions.all { it.isValid }) { "redact: every region must lie inside the page" }
            val decoded = decode(jpeg, maxEdge = decodeLongEdgePx)
                ?: throw IllegalStateException("redact: the page cannot be decoded")
            val picture = decoded.copy(Bitmap.Config.ARGB_8888, true)
            decoded.recycle()
            checkNotNull(picture) { "redact: the page cannot be copied" }
            try {
                val canvas = Canvas(picture)
                val paint = Paint().apply {
                    color = android.graphics.Color.BLACK
                    style = Paint.Style.FILL
                    isAntiAlias = false
                }
                val width = picture.width.toFloat()
                val height = picture.height.toFloat()
                regions.forEach { region ->
                    // Rounded outward to whole pixels: the paint is not anti-aliased, so a pixel the region only partly covers
                    // would keep its share of the covered content if the edge were left fractional.
                    canvas.drawRect(
                        floor(region.left * width),
                        floor(region.top * height),
                        ceil(region.right * width),
                        ceil(region.bottom * height),
                        paint,
                    )
                }
                val encoded = encodeJpeg(picture, RENDER_QUALITY)
                    ?: throw IllegalStateException("redact: the page cannot be encoded")
                WarpResult(encoded, picture.width, picture.height)
            } finally {
                picture.recycle()
            }
        }

    // ---------------------------------------------------------------- helpers

    /**
     * Decodes at a bounded size.
     *
     * `inSampleSize` is chosen from the bounds first, so a 48 MP capture never allocates a 200 MB
     * bitmap: the decoder reads the header, we compute the sample, and only then does it decode
     * (ARD 8 "memory"). The result is upright: the original's EXIF turn is applied here, because every
     * quad in a recipe is a fraction of the upright picture (M1 1.3-04).
     */
    private fun decode(jpeg: ByteArray, maxEdge: Int): Bitmap? = UprightBitmap.decode(jpeg, maxEdge)

    /** A bitmap an operation reads from, and whether it is the operation's own to recycle. */
    private class Source(val bitmap: Bitmap, val owned: Boolean) {
        /** Recycles the bitmap when it is this operation's own; a borrowed one is the step before's picture and stays. */
        fun release() {
            if (owned && !bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * The picture of [page] as a bitmap no larger than [maxEdge] on its long side, or null when it cannot be read.
     *
     * A picture still encoded is decoded as before. A picture the step before left in memory is read where it is, and only
     * copied when it is larger than [maxEdge] - the bound every step has always decoded at, so a render's sizes are what they
     * were when each step decoded the last one's JPEG.
     */
    private fun sourceOf(page: PagePixels, maxEdge: Int): Source? = when (page) {
        is BitmapPixels -> {
            val held = page.bitmap
            val fitted = shrunkTo(held, maxEdge)
            Source(fitted, owned = fitted !== held)
        }

        is EncodedPixels -> {
            decode(page.jpeg, maxEdge)?.let { Source(it, owned = true) }
        }

        // A recipe operation's picture: made into a bitmap as it is (no JPEG in between), then shrunk as a held one is.
        is PixelImagePixels -> {
            val made = bitmapOf(page.image)
            val fitted = shrunkTo(made, maxEdge)
            // [shrunkTo] returns [made] itself when nothing was scaled, and a new bitmap otherwise; [made] is then not needed.
            if (fitted !== made) made.recycle()
            Source(fitted, owned = true)
        }

        else -> {
            page.encode(HANDOFF_QUALITY)?.let { decode(it, maxEdge) }?.let { Source(it, owned = true) }
        }
    }

    /**
     * [source] no larger than [maxEdge] on its long side, halved with filtering first while it is more than twice too big: one
     * bilinear shrink by five (a page looked at for Auto at 640 px) skips pixels, where the decoder's own sampling did not.
     * [source] itself is never recycled here.
     */
    private fun shrunkTo(source: Bitmap, maxEdge: Int): Bitmap {
        var current = source
        while (maxEdge > 0 && max(current.width, current.height) / 2 >= maxEdge) {
            val half = Bitmap.createScaledBitmap(current, max(1, current.width / 2), max(1, current.height / 2), true)
            if (current !== source) current.recycle()
            current = half
        }
        val fitted = scaledToLongEdge(current, maxEdge)
        if (fitted !== current && current !== source) current.recycle()
        return fitted
    }

    /**
     * A byte operation made of its pixel operation: [jpeg] in, the result encoded once at the render quality, and the original
     * bytes back (with their size) when the operation had nothing to do or the encode failed. Every picture made on the way is
     * closed before this returns.
     */
    private suspend fun encodedVia(jpeg: ByteArray, operation: suspend (PagePixels) -> PagePixels): WarpResult =
        withContext(pixels) {
            val input = EncodedPixels(jpeg)
            val output = operation(input)
            if (output === input) return@withContext fallback(jpeg)
            output.use { result ->
                when (result) {
                    is EncodedPixels -> WarpResult(result.jpeg, result.widthPx, result.heightPx)

                    else -> result.encode(RENDER_QUALITY)?.let { WarpResult(it, result.widthPx, result.heightPx) }
                        ?: fallback(jpeg)
                }
            }
        }

    /** The original bytes, when an operation could not improve on them. */
    private fun fallback(jpeg: ByteArray): WarpResult {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        // The bytes keep their EXIF tag, so a reader turns them upright; the size reported is the upright one.
        val quarterTurned = UprightBitmap.rotationOf(jpeg) % 180 != 0
        val width = max(0, if (quarterTurned) bounds.outHeight else bounds.outWidth)
        val height = max(0, if (quarterTurned) bounds.outWidth else bounds.outHeight)
        return WarpResult(jpeg, width, height)
    }

    /**
     * Brightness and contrast as one colour matrix: contrast scales around mid-grey and brightness is an offset, so
     * the two cost one pass over the pixels rather than two.
     */
    private fun linearMatrix(adjust: Adjustments): android.graphics.ColorMatrix {
        val contrast = 1f + adjust.contrast
        val translate = (1f - contrast) * MID_GREY + adjust.brightness * BRIGHTNESS_RANGE
        return android.graphics.ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    /** Fits the page inside [available] according to the recipe's fit mode. */
    private fun fitted(source: Bitmap, available: RectF, fit: app.openscanner.core.model.PageFit): RectF {
        if (available.width() <= 0f || available.height() <= 0f) return available
        val scale = when (fit) {
            app.openscanner.core.model.PageFit.CONTAIN -> min(
                available.width() / source.width,
                available.height() / source.height,
            )

            app.openscanner.core.model.PageFit.COVER -> max(
                available.width() / source.width,
                available.height() / source.height,
            )

            app.openscanner.core.model.PageFit.STRETCH -> 0f
        }
        if (fit == app.openscanner.core.model.PageFit.STRETCH) return available
        val width = source.width * scale
        val height = source.height * scale
        val left = available.left + (available.width() - width) / 2f
        val top = available.top + (available.height() - height) / 2f
        return RectF(left, top, left + width, top + height)
    }

    private fun distance(first: Point, second: Point): Float =
        hypot(second.x - first.x, second.y - first.y)

    private fun mmToPx(mm: Float, dpi: Int): Int = ceil(mm / 25.4f * dpi).toInt()

    private companion object {
        /** The long edge a full render targets: about 200 DPI on A4, which is a legible scan. */
        const val DEFAULT_RENDER_LONG_EDGE = 2480

        /** Decoding is bounded well above the render target so a re-crop still has detail; the app's tiers choose their own (S5-009). */
        const val DEFAULT_DECODE_LONG_EDGE = 3508
        const val MIN_EDGE_PX = 32

        /** The most a warp draw may shrink the picture by before it is halved first (see shrunkForWarp). */
        const val MAX_WARP_MINIFICATION = 1.5f

        /** An A4 page at 300 dpi is 8.7 million pixels; a long receipt is twice that. */
        const val DEFAULT_MAX_WARP_PIXELS = 24_000_000L
        /** One value for the app ([ImageOps.RENDER_QUALITY]); the byte operations encode at it. */
        const val RENDER_QUALITY = ImageOps.RENDER_QUALITY
        const val THUMBNAIL_QUALITY = 82
        const val RENDER_DPI = 200
        const val BRIGHTNESS_RANGE = 60f
        const val DEFAULT_PIXEL_PARALLELISM = 2
    }
}

/**
 * A render's picture held as a bitmap between steps (A2-D05). It is this object's own: [close] recycles it, once, and an
 * operation that reads it never recycles it (it copies, or draws into a new bitmap).
 */
internal class BitmapPixels(bitmap: Bitmap) : PagePixels {
    private var held: Bitmap? = bitmap
    override val widthPx: Int = bitmap.width
    override val heightPx: Int = bitmap.height

    /** The bitmap; reading it after [close] is a bug in the caller, so it fails loudly rather than drawing a recycled bitmap. */
    val bitmap: Bitmap get() = checkNotNull(held) { "the page's pixels were already closed" }

    override fun encode(quality: Int): ByteArray? = held?.let { encodeJpeg(it, quality.coerceIn(1, 100)) }

    /** The bitmap's RGB, read a row at a time so no page-sized ARGB array is made beside the bitmap. */
    override fun toPixelImage(): PixelImage {
        val source = bitmap
        val width = source.width
        val height = source.height
        val rgb = ByteArray(width * height * PixelImage.CHANNELS)
        val row = IntArray(width)
        for (y in 0 until height) {
            source.getPixels(row, 0, width, 0, y, width, 1)
            var at = y * width * PixelImage.CHANNELS
            for (x in 0 until width) {
                val colour = row[x]
                rgb[at] = (colour shr RED_SHIFT).toByte()
                rgb[at + 1] = (colour shr GREEN_SHIFT).toByte()
                rgb[at + 2] = colour.toByte()
                at += PixelImage.CHANNELS
            }
        }
        return PixelImage(width, height, rgb)
    }

    override fun close() {
        held?.recycle()
        held = null
    }
}

/**
 * [bitmap] as a JPEG at [quality], or null when it cannot be encoded. The buffer starts at a sixteenth of the raw bitmap, about
 * what a q92 page compresses to, and grows if it must: a quarter was an 8.7 MB empty array for every render of every page.
 */
internal fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray? = runCatching {
    ByteArrayOutputStream((bitmap.byteCount / ENCODE_BUFFER_DIVISOR).coerceAtLeast(MIN_ENCODE_BUFFER)).use { out ->
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) return@use null
        out.toByteArray()
    }
}.getOrNull()

private const val ENCODE_BUFFER_DIVISOR = 16
private const val MIN_ENCODE_BUFFER = 64 * 1024

/** Full alpha, for a pixel built from RGB bytes. */
private const val OPAQUE = -0x1000000

/** Scales a normalised quad into a pixel-space quad. */
internal fun Quad.scaledTo(width: Float, height: Float): Quad = Quad(
    topLeft = Point(topLeft.x * width, topLeft.y * height),
    topRight = Point(topRight.x * width, topRight.y * height),
    bottomRight = Point(bottomRight.x * width, bottomRight.y * height),
    bottomLeft = Point(bottomLeft.x * width, bottomLeft.y * height),
)

/** True when a quad is close enough to the full frame that a warp would change nothing. */
internal fun Quad.isFullFrame(tolerance: Float = 0.005f): Boolean =
    abs(topLeft.x) < tolerance && abs(topLeft.y) < tolerance &&
        abs(topRight.x - 1f) < tolerance && abs(topRight.y) < tolerance &&
        abs(bottomRight.x - 1f) < tolerance && abs(bottomRight.y - 1f) < tolerance &&
        abs(bottomLeft.x) < tolerance && abs(bottomLeft.y - 1f) < tolerance

private const val FULL_TURN = 360

private const val ALPHA_MAX = 255f
private const val ANALYSIS_EDGE = 640
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val BYTE_MASK = 0xFF
private const val LUMA_R = 77
private const val LUMA_G = 150
private const val LUMA_B = 29
private const val LUMA_SHIFT = 8
private const val NEUTRAL = 128f
private const val U_SCALE = 0.564f
private const val V_SCALE = 0.713f
private const val MID_GREY = 127.5f

/** The line between black and white in a thresholded picture. */
private const val MID_LUMA = 127
