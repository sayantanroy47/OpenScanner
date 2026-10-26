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
import app.openscanner.engine.imaging.FilterOp
import app.openscanner.engine.imaging.FilterPlan
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PageAnalysis
import app.openscanner.engine.imaging.PerspectiveGeometry
import app.openscanner.engine.imaging.RedactRegion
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
        withContext(pixels) {
            val decoded = decode(jpeg, maxEdge = DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
            // The draw below samples bilinearly with no mipmaps, so a page drawn much smaller than it was photographed (the
            // review's preview is 0.4 of a full render) skipped pixels and its print came out jagged and broken. The picture
            // is first halved, with filtering, until the draw shrinks it by no more than about one and a half.
            val source = shrunkForWarp(decoded, quad, outWidthPx)
            if (source !== decoded) decoded.recycle()
            try {
                val sourceWidth = source.width.toFloat()
                val sourceHeight = source.height.toFloat()
                val corners = quad.scaledTo(sourceWidth, sourceHeight)

                val topLength = distance(corners.topLeft, corners.topRight)
                val bottomLength = distance(corners.bottomLeft, corners.bottomRight)
                val leftLength = distance(corners.topLeft, corners.bottomLeft)
                val rightLength = distance(corners.topRight, corners.bottomRight)
                val measuredWidth = (topLength + bottomLength) / 2f
                val measuredHeight = (leftLength + rightLength) / 2f
                if (measuredWidth < MIN_EDGE_PX || measuredHeight < MIN_EDGE_PX) {
                    return@withContext fallback(jpeg)
                }

                var targetWidth = outWidthPx.coerceAtLeast(MIN_EDGE_PX)
                // The page's real shape, recovered from the perspective, rather than the average of its sides:
                // a tilted A4 stays an A4 instead of coming out a little wide (M1 1.5-08).
                val aspect = PerspectiveGeometry.estimateAspect(quad, source.width, source.height)
                var targetHeight = (targetWidth / aspect).roundToInt().coerceAtLeast(MIN_EDGE_PX)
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
                    return@withContext fallback(jpeg)
                }

                val output = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                output.eraseColor(android.graphics.Color.WHITE)
                Canvas(output).drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
                val encoded = encode(output, quality = RENDER_QUALITY)
                output.recycle()
                source.recycle()
                if (encoded == null) fallback(jpeg) else WarpResult(encoded, targetWidth, targetHeight)
            } finally {
                if (!source.isRecycled) source.recycle()
            }
        }

    /** [source] halved until the quad's width in it is under 1.5 times [outWidthPx]; the same bitmap when it already is. */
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
    ): WarpResult = withContext(pixels) {
        val plan = FilterPlan.of(filter, adjust)
        val linear = FilterPlan.needsLinear(adjust, plan)
        // Nothing to do ("Original" with neutral sliders): the bytes go back as they are, with their own size, and the page
        // is not decoded at all.
        if (plan.isEmpty() && !linear) return@withContext fallback(jpeg)
        var source = decode(jpeg, maxEdge = DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
        try {
            var work = source.copy(Bitmap.Config.ARGB_8888, true) ?: return@withContext fallback(jpeg)
            var ran = runCatching { plan.forEach { op -> run(work, op) } }
            if (ran.isFailure) {
                // The native filters need float working planes the size of the page, and a refused allocation is the usual
                // failure. Half the size needs a quarter of the memory, and a filtered page at half size is closer to what
                // was asked for than the unfiltered one.
                work.recycle()
                val half = runCatching {
                    Bitmap.createScaledBitmap(source, max(1, source.width / 2), max(1, source.height / 2), true)
                }.getOrNull() ?: return@withContext fallback(jpeg)
                if (half !== source) source.recycle()
                source = half
                work = source.copy(Bitmap.Config.ARGB_8888, true) ?: return@withContext fallback(jpeg)
                ran = runCatching { plan.forEach { op -> run(work, op) } }
            }
            if (ran.isFailure) {
                // Still out of memory: the page is left as it was rather than failing the render, since an unfiltered
                // page is still the page. The size is the original's own, not the reduced working size.
                work.recycle()
                return@withContext fallback(jpeg)
            }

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
            // A partial strength blends the finished look back over the original. A threshold has no partial form.
            val blended = if (filter.strength < 1f && FilterOp.Binarize !in plan) {
                val mixed = source.copy(Bitmap.Config.ARGB_8888, true)
                val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (filter.strength * ALPHA_MAX).roundToInt() }
                Canvas(mixed).drawBitmap(result, 0f, 0f, paint)
                result.recycle()
                mixed
            } else {
                result
            }
            val encoded = encode(blended, quality = RENDER_QUALITY)
            val width = blended.width
            val height = blended.height
            blended.recycle()
            if (encoded == null) fallback(jpeg) else WarpResult(encoded, width, height)
        } finally {
            if (!source.isRecycled) source.recycle()
        }
    }

    private fun run(bitmap: Bitmap, op: FilterOp) {
        when (op) {
            FilterOp.Gray -> NativeFilters.gray(bitmap)
            is FilterOp.WhiteBalance -> NativeFilters.whiteBalance(bitmap, op.strength)
            is FilterOp.Shadows -> NativeFilters.removeShadows(bitmap, op.strength)
            is FilterOp.Whiten -> NativeFilters.whiten(bitmap, op.strength)
            is FilterOp.Saturate -> NativeFilters.saturate(bitmap, op.factor)
            is FilterOp.Unsharp -> NativeFilters.unsharp(bitmap, op.amount, op.radius)
            FilterOp.Binarize -> NativeFilters.binarize(bitmap, NativeFilters.windowFor(bitmap.width, bitmap.height))
        }
    }

    /** Draws each piece into its rectangle of a white sheet (M1 1.7-03); a piece that cannot be decoded is left blank. */
    override suspend fun composeSheet(widthPx: Int, heightPx: Int, pieces: List<SheetPiece>): WarpResult =
        withContext(pixels) {
            val output = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            output.eraseColor(android.graphics.Color.WHITE)
            val canvas = Canvas(output)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            pieces.forEach { piece ->
                // Decoded no larger than twice the rectangle it is drawn into: the draw throws the rest away, and twice keeps
                // the filtered shrink from aliasing. A sheet of four card-sized pieces decoded each at 3508 px before.
                val pieceEdge = (max(piece.width, piece.height) * 2).coerceIn(MIN_EDGE_PX, DECODE_LONG_EDGE)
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
            val encoded = encode(output, RENDER_QUALITY)
            output.recycle()
            WarpResult(encoded ?: ByteArray(0), widthPx, heightPx)
        }

    /** Composes the page onto paper, or leaves it alone for `AUTO` (FR-EDT-006). */
    override suspend fun compose(jpeg: ByteArray, pageSize: PageSize): WarpResult =
        withContext(pixels) {
            // No sheet and no margin: the page is unchanged, so it goes back with its own size and without a decode.
            if (!pageSize.hasSheet && pageSize.marginMm == 0f) return@withContext fallback(jpeg)
            val source = decode(jpeg, DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
            try {
                if (!pageSize.hasSheet) {
                    // A margin with no preset: inset the page on a white sheet of its own shape.
                    val margin = mmToPx(pageSize.marginMm, RENDER_DPI)
                    val width = source.width + margin * 2
                    val height = source.height + margin * 2
                    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    output.eraseColor(android.graphics.Color.WHITE)
                    Canvas(output).drawBitmap(
                        source,
                        null,
                        RectF(margin.toFloat(), margin.toFloat(), width - margin.toFloat(), height - margin.toFloat()),
                        Paint(Paint.FILTER_BITMAP_FLAG),
                    )
                    val encoded = encode(output, RENDER_QUALITY)
                    output.recycle()
                    return@withContext if (encoded == null) {
                        fallback(jpeg)
                    } else {
                        WarpResult(encoded, width, height)
                    }
                }

                // A real preset: the sheet is the preset's size in portrait or landscape, whichever
                // matches the page, and the page is fitted inside it (FR-EDT-006).
                val portrait = source.height >= source.width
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
                val destination = fitted(source, available, pageSize.fit)
                Canvas(output).drawBitmap(
                    source,
                    null,
                    destination,
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
                val encoded = encode(output, RENDER_QUALITY)
                output.recycle()
                if (encoded == null) {
                    fallback(jpeg)
                } else {
                    WarpResult(encoded, sheetWidth, sheetHeight)
                }
            } finally {
                if (!source.isRecycled) source.recycle()
            }
        }

    /** Turns the page a few degrees to level its lines, filling the uncovered corners with paper white (FR-EDT-003). */
    override suspend fun straighten(jpeg: ByteArray, degrees: Float): WarpResult =
        withContext(pixels) {
            val source = decode(jpeg, DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
            try {
                val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
                output.eraseColor(android.graphics.Color.WHITE)
                Canvas(output).apply {
                    rotate(degrees, source.width / 2f, source.height / 2f)
                    drawBitmap(source, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                }
                val encoded = encode(output, RENDER_QUALITY)
                val result = if (encoded == null) fallback(jpeg) else WarpResult(encoded, output.width, output.height)
                output.recycle()
                result
            } finally {
                if (!source.isRecycled) source.recycle()
            }
        }

    /** A small luminance-and-chroma view of the page for the automatic enhancement (M1 1.6-03). */
    override suspend fun analyse(jpeg: ByteArray): PageAnalysis = withContext(dispatchers.default) {
        val bitmap = decode(jpeg, maxEdge = ANALYSIS_EDGE)
            ?: return@withContext PageAnalysis(0, 0, ByteArray(0), ByteArray(0), ByteArray(0))
        try {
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
            bitmap.recycle()
        }
    }

    /** Turns the picture a multiple of 90 degrees clockwise; the page's rotation in the recipe (FR-EDT-003). */
    override suspend fun rotate(jpeg: ByteArray, degrees: Int): WarpResult =
        withContext(pixels) {
            val turn = ((degrees % FULL_TURN) + FULL_TURN) % FULL_TURN
            if (turn == 0) return@withContext fallback(jpeg)
            val source = decode(jpeg, DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
            try {
                val matrix = Matrix().apply { postRotate(turn.toFloat()) }
                val turned = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
                val encoded = encode(turned, RENDER_QUALITY)
                val result = if (encoded == null) {
                    fallback(jpeg)
                } else {
                    WarpResult(encoded, turned.width, turned.height)
                }
                turned.recycle()
                result
            } finally {
                if (!source.isRecycled) source.recycle()
            }
        }

    override suspend fun reencode(jpeg: ByteArray, maxLongEdgePx: Int, quality: Int): WarpResult =
        withContext(pixels) {
            val source = decode(jpeg, maxEdge = maxLongEdgePx) ?: return@withContext fallback(jpeg)
            try {
                val sized = scaledToLongEdge(source, maxLongEdgePx)
                val encoded = encode(sized, quality.coerceIn(1, 100)) ?: return@withContext fallback(jpeg)
                val result = WarpResult(encoded, sized.width, sized.height)
                if (sized !== source) sized.recycle()
                result
            } finally {
                if (!source.isRecycled) source.recycle()
            }
        }

    override suspend fun bilevel(jpeg: ByteArray, maxLongEdgePx: Int): BilevelResult =
        withContext(dispatchers.default) {
            val decoded = decode(jpeg, maxEdge = maxLongEdgePx)
                ?: return@withContext BilevelResult(ByteArray(0), 0, 0)
            val sized = scaledToLongEdge(decoded, maxLongEdgePx)
            // The native filters work in place on a mutable ARGB bitmap.
            val page = if (sized.isMutable && sized.config == Bitmap.Config.ARGB_8888) {
                sized
            } else {
                sized.copy(Bitmap.Config.ARGB_8888, true)
            }
            if (sized !== decoded && sized !== page) sized.recycle()
            if (decoded !== page) decoded.recycle()
            var current = page
            try {
                val first = runCatching { thresholded(current) }
                if (first.isSuccess) return@withContext first.getOrThrow()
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
                thresholded(current)
            } finally {
                if (!current.isRecycled) current.recycle()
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
            val encoded = encode(source, THUMBNAIL_QUALITY)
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
            val decoded = decode(jpeg, maxEdge = DECODE_LONG_EDGE)
                ?: throw IllegalStateException("redact: the page cannot be decoded")
            val picture = decoded.copy(Bitmap.Config.ARGB_8888, true)
                ?: throw IllegalStateException("redact: the page cannot be copied")
            decoded.recycle()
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
                val encoded = encode(picture, RENDER_QUALITY)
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

    /**
     * The buffer starts at a sixteenth of the raw bitmap, about what a q92 page compresses to, and grows if it must: a quarter
     * was an 8.7 MB empty array for every render of every page, all on the Java heap.
     */
    private fun encode(bitmap: Bitmap, quality: Int): ByteArray? = runCatching {
        ByteArrayOutputStream((bitmap.byteCount / ENCODE_BUFFER_DIVISOR).coerceAtLeast(MIN_ENCODE_BUFFER)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            out.toByteArray()
        }
    }.getOrNull()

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

        /** Decoding is bounded well above the render target so a re-crop still has detail. */
        const val DECODE_LONG_EDGE = 3508
        const val MIN_EDGE_PX = 32

        /** The most a warp draw may shrink the picture by before it is halved first (see shrunkForWarp). */
        const val MAX_WARP_MINIFICATION = 1.5f

        /** An A4 page at 300 dpi is 8.7 million pixels; a long receipt is twice that. */
        const val DEFAULT_MAX_WARP_PIXELS = 24_000_000L
        const val RENDER_QUALITY = 92
        const val THUMBNAIL_QUALITY = 82
        const val RENDER_DPI = 200
        const val BRIGHTNESS_RANGE = 60f
        const val DEFAULT_PIXEL_PARALLELISM = 2
        const val ENCODE_BUFFER_DIVISOR = 16
        const val MIN_ENCODE_BUFFER = 64 * 1024
    }
}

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
