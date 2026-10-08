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
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PerspectiveGeometry
import app.openscanner.engine.imaging.WarpResult
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.ceil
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
) : ImageOps {
    override val engineVersion: String = EngineVersions.WARP

    /**
     * Straightens the page.
     *
     * The path is: decode at a bounded size → build the source polygon from the quad → map it onto
     * the output rectangle with a perspective `Matrix` → draw. `Matrix.setPolyToPoly` solves the
     * homography for us, which is the one piece of this that is worth not writing by hand.
     */
    override suspend fun warp(jpeg: ByteArray, quad: Quad, outWidthPx: Int): WarpResult =
        withContext(dispatchers.io) {
            val source = decode(jpeg, maxEdge = DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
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

                val targetWidth = outWidthPx.coerceAtLeast(MIN_EDGE_PX)
                // The page's real shape, recovered from the perspective, rather than the average of its sides:
                // a tilted A4 stays an A4 instead of coming out a little wide (M1 1.5-08).
                val aspect = PerspectiveGeometry.estimateAspect(quad, source.width, source.height)
                val targetHeight = (targetWidth / aspect).roundToInt().coerceAtLeast(MIN_EDGE_PX)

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

    /**
     * Applies the colour filter and the slider adjustments.
     *
     * The filters are the ones FR-EDT-004 names, implemented with a `ColorMatrix` where that is exact
     * (grayscale, brightness, contrast) and with a per-pixel luminance test where it has to be (the
     * black-and-white threshold, which is a decision per pixel rather than a linear map).
     */
    override suspend fun applyFilter(
        jpeg: ByteArray,
        filter: FilterRef,
        adjust: Adjustments,
    ): WarpResult = withContext(dispatchers.io) {
        val source = decode(jpeg, maxEdge = DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
        try {
            // "Auto" and "Original" both mean "leave the pixels alone" until Phase 7's per-page
            // decision exists; claiming otherwise would be a filter that does nothing.
            val needsLinear = !adjust.isDefault && filter.id != FilterIds.BLACK_AND_WHITE
            val needsThreshold = filter.id == FilterIds.BLACK_AND_WHITE
            if (!needsLinear && !needsThreshold) {
                return@withContext WarpResult(jpeg, source.width, source.height)
            }

            val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            if (needsLinear) {
                paint.colorFilter = android.graphics.ColorMatrixColorFilter(linearMatrix(adjust, filter))
            }
            canvas.drawBitmap(source, 0f, 0f, paint)

            if (needsThreshold) {
                thresholdInPlace(output, strength = filter.strength)
            }
            if (filter.oneBit && !needsThreshold) {
                thresholdInPlace(output, strength = 1f)
            }

            val encoded = encode(output, quality = RENDER_QUALITY)
            output.recycle()
            if (encoded == null) fallback(jpeg) else WarpResult(encoded, source.width, source.height)
        } finally {
            if (!source.isRecycled) source.recycle()
        }
    }

    /** Composes the page onto paper, or leaves it alone for `AUTO` (FR-EDT-006). */
    override suspend fun compose(jpeg: ByteArray, pageSize: PageSize): WarpResult =
        withContext(dispatchers.io) {
            if (!pageSize.hasSheet && pageSize.marginMm == 0f) {
                val decoded = decode(jpeg, DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
                val result = WarpResult(jpeg, decoded.width, decoded.height)
                decoded.recycle()
                return@withContext result
            }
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

    /** Turns the picture a multiple of 90 degrees clockwise; the page's rotation in the recipe (FR-EDT-003). */
    override suspend fun rotate(jpeg: ByteArray, degrees: Int): WarpResult =
        withContext(dispatchers.io) {
            val turn = ((degrees % FULL_TURN) + FULL_TURN) % FULL_TURN
            val source = decode(jpeg, DECODE_LONG_EDGE) ?: return@withContext fallback(jpeg)
            try {
                if (turn == 0) return@withContext WarpResult(jpeg, source.width, source.height)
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

    /** A bounded thumbnail for the tray and the library (ARD 7.4: a thumbnail is its own cache). */
    override suspend fun thumbnail(jpeg: ByteArray, maxEdgePx: Int): WarpResult =
        withContext(dispatchers.io) {
            val source = decode(jpeg, maxEdge = maxEdgePx) ?: return@withContext fallback(jpeg)
            val encoded = encode(source, THUMBNAIL_QUALITY)
            val width = source.width
            val height = source.height
            source.recycle()
            if (encoded == null) fallback(jpeg) else WarpResult(encoded, width, height)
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

    private fun encode(bitmap: Bitmap, quality: Int): ByteArray? = runCatching {
        ByteArrayOutputStream(bitmap.byteCount / 4).use { out ->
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
     * The linear part of the adjustments.
     *
     * Brightness is a saturating add, contrast scales around mid-grey, and grayscale is the luminance
     * weighting. Combining them into one matrix means one pass over the pixels rather than three.
     */
    private fun linearMatrix(adjust: Adjustments, filter: FilterRef): android.graphics.ColorMatrix {
        val matrix = android.graphics.ColorMatrix()
        val brightness = adjust.brightness * BRIGHTNESS_RANGE
        val contrast = 1f + adjust.contrast
        val saturation = when (filter.id) {
            FilterIds.GRAYSCALE, FilterIds.BLACK_AND_WHITE, FilterIds.RECEIPT -> 0f
            FilterIds.MAGIC_COLOR, FilterIds.WHITEBOARD -> 1.25f
            else -> 1f
        }
        if (saturation != 1f) matrix.setSaturation(saturation)
        // Contrast around mid-grey, then brightness as an offset.
        val translate = (1f - contrast) * 127.5f + brightness
        val contrastMatrix = android.graphics.ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        matrix.postConcat(contrastMatrix)
        return matrix
    }

    /**
     * Turns the page into black and white.
     *
     * The threshold adapts: the mean luminance of the page is a decent estimate of "paper", so the cut
     * sits a little below it. A fixed 50 % threshold would erase a faint pencil line on white paper and
     * keep the paper's own shadow on a grey scan.
     */
    private fun thresholdInPlace(bitmap: Bitmap, strength: Float) {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        var sum = 0L
        for (pixel in pixels) {
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            sum += (r * 299 + g * 587 + b * 114) / 1000
        }
        val mean = (sum / pixels.size).toFloat()
        // "strength" moves the cut: 1.0 is the adaptive default, lower keeps more mid-tones.
        val base = mean * 0.92f
        val threshold = (base + (mean - base) * (1f - strength.coerceIn(0f, 1f))).roundToInt()

        for (index in pixels.indices) {
            val pixel = pixels[index]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val luminance = (r * 299 + g * 587 + b * 114) / 1000
            pixels[index] = if (luminance >= threshold) WHITE else BLACK
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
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
        const val RENDER_QUALITY = 92
        const val THUMBNAIL_QUALITY = 82
        const val RENDER_DPI = 200
        const val BRIGHTNESS_RANGE = 60f
        const val WHITE = -1
        const val BLACK = -0x1000000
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
