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
 */
internal class DbDetector(
    private val runtime: OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec,
    private val post: DbPostProcessor = DbPostProcessor(),
    private val longSide: Int = DEFAULT_LONG_SIDE,
) {
    /** The line boxes of [image], in its pixels. */
    fun detect(image: PixelImage): List<OrientedRect> {
        val scale = min(1f, longSide.toFloat() / max(image.width, image.height))
        val mapWidth = multipleOf32(image.width * scale)
        val mapHeight = multipleOf32(image.height * scale)
        val planes = image.toPlanes(mapWidth, mapHeight, MEAN, STD)

        val shape = longArrayOf(1, PixelImage.CHANNELS.toLong(), mapHeight.toLong(), mapWidth.toLong())
        val map = runtime.withSession(spec, modelBytes, variableShapes = true) { session ->
            OnnxTensor.createTensor(runtime.env, FloatBuffer.wrap(planes), shape).use { input ->
                session.run(mapOf(session.inputNames.first() to input)).use { result ->
                    val output = result.get(0) as OnnxTensor
                    FloatArray(mapWidth * mapHeight).also { output.floatBuffer.get(it) }
                }
            }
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

    private fun multipleOf32(value: Float): Int = max(MULTIPLE, (value / MULTIPLE).roundToInt() * MULTIPLE)

    companion object {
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
