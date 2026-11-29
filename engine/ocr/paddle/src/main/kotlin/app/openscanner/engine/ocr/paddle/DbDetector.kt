// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import ai.onnxruntime.OnnxTensor
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Finds the lines of text on a page (M1 1.8-02).
 *
 * The page is shrunk so its long side is at most [longSide] pixels - each side rounded to a multiple of 32, which the
 * network's strides require - normalised the way PaddleOCR's own pipeline does, and run through the DB detector. The
 * probability map it returns is turned into oriented boxes by [DbPostProcessor], and the boxes are mapped back to the
 * page's own pixels.
 *
 * The long side is the trade the whole engine turns on. PaddleOCR's default is 960, which is fine for a phone's snapshot
 * of a sign and loses the footnotes of an A4 page; a document scanner reads small print, so the default here is higher,
 * and spike S3 is where it is tuned against seconds per page.
 *
 * ## Bands
 *
 * The network's working memory grows with the picture's area: at a long side of 1600 one run held about 170 MB of native memory
 * more than the page it read, which a Lite phone does not have (DEFERRALS 1.24-02). A picture of more than [maxRunPixels] is
 * therefore run as horizontal bands that overlap by [BAND_OVERLAP] rows, and the middle of each band is copied into one
 * probability map, which is post-processed as the whole would be. A line cut by a band's edge is read whole in the next band's
 * overlap, so it is found as if the picture had been run in one piece.
 */
internal class DbDetector(
    private val runtime: OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec,
    private val post: DbPostProcessor = DbPostProcessor(),
    private val longSide: Int = DEFAULT_LONG_SIDE,
    /** The most pixels of the shrunk picture run through the network at once; a larger picture is run in bands (class notes). */
    private val maxRunPixels: Long = Long.MAX_VALUE,
) {
    /** The line boxes of [image], in its pixels. */
    fun detect(image: PixelImage): List<OrientedRect> {
        val scale = min(1f, longSide.toFloat() / max(image.width, image.height))
        val mapWidth = multipleOf32(image.width * scale)
        val mapHeight = multipleOf32(image.height * scale)

        val map = FloatArray(mapWidth * mapHeight)
        for (band in bands(mapWidth, mapHeight, maxRunPixels)) {
            // Each band's planes are made when it is run, so only one band's are held at a time.
            val input = image.toPlanes(mapWidth, mapHeight, MEAN, STD, band.start, band.end)
            val probabilities = run(input, mapWidth, band.end - band.start)
            // Only the band's middle is kept; its overlap is the neighbouring band's middle.
            System.arraycopy(
                probabilities,
                (band.keepStart - band.start) * mapWidth,
                map,
                band.keepStart * mapWidth,
                (band.keepEnd - band.keepStart) * mapWidth,
            )
        }

        val sx = image.width.toFloat() / mapWidth
        val sy = image.height.toFloat() / mapHeight
        return post.boxes(map, mapWidth, mapHeight).map { box ->
            // The map is a stretched copy of the page, so a box maps back by two scale factors; for a nearly square
            // pixel (both near 1) the rectangle stays a rectangle, which is all a line of text needs.
            val c = box.center
            val u = Pt(box.u.x * sx, box.u.y * sy)
            val v = Pt(box.v.x * sx, box.v.y * sy)
            val lu = kotlin.math.hypot(u.x, u.y)
            val lv = kotlin.math.hypot(v.x, v.y)
            OrientedRect(
                center = Pt(c.x * sx, c.y * sy),
                u = Pt(u.x / lu, u.y / lu),
                v = Pt(v.x / lv, v.y / lv),
                halfLength = box.halfLength * lu,
                halfHeight = box.halfHeight * lv,
            )
        }
    }

    /** The probability map of [planes], a [width] x [height] picture, from one run of the network. */
    private fun run(planes: FloatBuffer, width: Int, height: Int): FloatArray {
        val shape = longArrayOf(1, PixelImage.CHANNELS.toLong(), height.toLong(), width.toLong())
        return runtime.withSession(spec, modelBytes, variableShapes = true) { session ->
            OnnxTensor.createTensor(runtime.env, planes, shape).use { input ->
                session.run(mapOf(session.inputNames.first() to input)).use { result ->
                    val output = result.get(0) as OnnxTensor
                    FloatArray(width * height).also { output.floatBuffer.get(it) }
                }
            }
        }
    }

    private fun multipleOf32(value: Float): Int = max(MULTIPLE, (value / MULTIPLE).roundToInt() * MULTIPLE)

    /** The rows [start] to [end] (exclusive) run through the network, of which [keepStart] to [keepEnd] go into the map. */
    internal data class Band(val start: Int, val end: Int, val keepStart: Int, val keepEnd: Int)

    companion object {
        /**
         * The bands a [width] x [height] map is run in, each at most [maxPixels] with its overlap where that can be met, and one band
         * when the whole map fits. Every row boundary is a multiple of 32, as the network's strides need, and the kept parts cover
         * the map once, in order.
         */
        internal fun bands(width: Int, height: Int, maxPixels: Long): List<Band> {
            if (width.toLong() * height <= maxPixels) return listOf(Band(0, height, 0, height))
            val strips = height / MULTIPLE
            // The fewest bands whose runs, overlap included, fit; never so many that a band's middle is under one stride. Of two
            // bands each has one neighbour, so one overlap; with more, a middle band has two.
            var count = 2
            while (count < strips) {
                val middle = ceilDiv(strips, count) * MULTIPLE
                val overlaps = if (count == 2) 1 else 2
                if (width.toLong() * (middle + overlaps * BAND_OVERLAP) <= maxPixels) break
                count++
            }
            val middle = ceilDiv(strips, count) * MULTIPLE
            val bands = ArrayList<Band>()
            var keepStart = 0
            while (keepStart < height) {
                val keepEnd = min(height, keepStart + middle)
                bands += Band(max(0, keepStart - BAND_OVERLAP), min(height, keepEnd + BAND_OVERLAP), keepStart, keepEnd)
                keepStart = keepEnd
            }
            return bands
        }

        private fun ceilDiv(a: Int, b: Int): Int = (a + b - 1) / b

        /**
         * Rows of the map each band shares with its neighbour, on each side. Several lines of body text at a long side of 1600, so a
         * line cut by one band's edge lies whole inside the next band's run.
         */
        const val BAND_OVERLAP = 96

        /**
         * The default long side, used when no tier chooses one. Measured on the app's own models over the repository fixtures and
         * a small-print stress set (A3b-002, 2026-10-29): the pooled character error rate was 0.21 at 1280, 0.06 at 1600, 0.07 at
         * 2000 and 0.09 at the PP-OCRv5 benchmark's 736 minimum side; 960 was worst at 0.55. Detection time rose from 2.8 s to
         * 3.1 s between 1280 and 1600 on this machine, and the plane memory from about 18 MB to about 29 MB per page. The
         * standard and flagship tiers should therefore use 1600 (CROSS: TierPolicy in core/common); the Lite tier keeps 1280.
         */
        const val DEFAULT_LONG_SIDE = 1280
        private const val MULTIPLE = 32
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)
    }
}
