// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import ai.onnxruntime.OnnxTensor
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.PageOrientation
import app.openscanner.engine.imaging.PageOrientationClassifier
import app.openscanner.engine.ml.onnx.ModelIntegrityException
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Which way up a page is, from a classifier of the four quarter turns (FR-EDT-003, M1 1.6-09).
 *
 * The model is PaddleOCR's `PP-LCNet_x1_0_doc_ori` (Apache-2.0, `docs/models.md`): a 6.8 MB classifier whose input is a
 * 224 pixel centre crop of the page resized to 256 on its short side, normalised the ImageNet way, and whose four
 * outputs are the probabilities that the page is turned 0, 90, 180 or 270 degrees clockwise.
 *
 * ## Why luminance goes in three times
 *
 * The app's analysis path carries the luminance plane and nothing else, and text orientation is a property of the
 * strokes, not of the ink colour. The grey page is replicated into the three channels the model expects. That is a
 * measured approximation, not a claim: on pages rendered in several type styles, the model keeps its accuracy with
 * grey input (`MlOrientationClassifierTest`), and what real photographs do is stated in `docs/models.md`.
 */
class MlOrientationClassifier(
    private val runtime: OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec = SPEC,
    private val onUnavailable: (String) -> Unit = {},
) : PageOrientationClassifier {
    @Volatile
    private var failed = false

    /**
     * Runs that failed since the last one that worked; guarded by the instance lock. Only a file that fails its hash, or
     * [MAX_TRANSIENT_FAILURES] failures in a row, turn the classifier off: one refused allocation must not cost every
     * later page its orientation for the rest of the process.
     */
    private var consecutiveFailures = 0

    override val isAvailable: Boolean get() = !failed

    /** Direct and in native order, so ONNX Runtime wraps it instead of copying it into a new direct buffer per page. */
    private val input: FloatBuffer =
        ByteBuffer.allocateDirect(CHANNELS * CROP * CROP * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()

    override suspend fun classify(page: LumaImage): PageOrientation? = classifyBlocking(page)

    override suspend fun confirmsHalfTurn(page: LumaImage): Boolean = confirmsHalfTurnBlocking(page)

    /**
     * The model's mean answer over nine crops of the page read larger ([CLOSE_SHORT]), and whether it is still a half turn.
     *
     * Upside down is what the model gets wrong: its centre crop shows it the page at about 30 dots per inch, where a text's way up
     * cannot be read, so it answers from the layout, and on photographed pages 19 % of upright ones were called upside down. The
     * larger crops let it see strokes. A failed run says no: the page is left as it is. The numbers are in `OrientationStage`'s
     * notes (core/domain); a bar of 0.92 on the half turn alone reaches the same on Mendeley but loses a tenth of the true half turns.
     */
    @Synchronized
    fun confirmsHalfTurnBlocking(page: LumaImage): Boolean {
        if (failed || page.width < MIN_EDGE || page.height < MIN_EDGE) return false
        return try {
            runtime.withSession(spec, modelBytes) { session ->
                val scale = CLOSE_SHORT.toFloat() / minOf(page.width, page.height)
                val scaledW = page.width * scale
                val scaledH = page.height * scale
                val sum = FloatArray(CLASSES)
                val probabilities = FloatArray(CLASSES)
                for (gy in 0 until CLOSE_GRID) {
                    for (gx in 0 until CLOSE_GRID) {
                        readCrop(page, scale, closeOrigin(gx, scaledW), closeOrigin(gy, scaledH), input)
                        input.rewind()
                        OnnxTensor.createTensor(runtime.env, input, longArrayOf(1, CHANNELS.toLong(), CROP.toLong(), CROP.toLong()))
                            .use { tensor ->
                                session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                                    (result.get(0) as OnnxTensor).floatBuffer.get(probabilities)
                                }
                            }
                        for (k in 0 until CLASSES) sum[k] += probabilities[k]
                    }
                }
                sum.indices.maxByOrNull { sum[it] } == HALF_TURN_CLASS
            }
        } catch (failure: Exception) {
            onUnavailable("closer look: ${failure.javaClass.simpleName}")
            false
        }
    }

    @Synchronized
    fun classifyBlocking(page: LumaImage): PageOrientation? {
        if (failed || page.width < MIN_EDGE || page.height < MIN_EDGE) return null
        return try {
            val orientation = runtime.withSession(spec, modelBytes) { session ->
                prepare(page, input)
                input.rewind()
                OnnxTensor.createTensor(runtime.env, input, longArrayOf(1, CHANNELS.toLong(), CROP.toLong(), CROP.toLong()))
                    .use { tensor ->
                        session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                            val probabilities = FloatArray(CLASSES)
                            (result.get(0) as OnnxTensor).floatBuffer.get(probabilities)
                            val best = probabilities.indices.maxByOrNull { probabilities[it] }
                            best?.let { PageOrientation(it * QUARTER, probabilities[it]) }
                        }
                    }
            }
            consecutiveFailures = 0
            orientation
        } catch (t: Throwable) {
            consecutiveFailures++
            if (t is ModelIntegrityException || consecutiveFailures >= MAX_TRANSIENT_FAILURES) {
                failed = true
                onUnavailable("${t.javaClass.simpleName}: ${t.message}")
            }
            null
        }
    }

    companion object {
        const val ASSET_PATH = "models/orientation/doc_orientation_v1.onnx"

        /** The hash of the shipped file; a test fails if the asset and this value disagree. */
        val SPEC = ModelSpec(
            id = "doc_orientation_v1",
            sha256 = "5dcaf4e3359c35af086f64445ceefab0b4461ad5de752ca89e1d2a0fbefd37f5",
        )

        /** Failed runs in a row after which the model is treated as unusable for the rest of the process. */
        const val MAX_TRANSIENT_FAILURES = 5

        private const val INPUT_NAME = "x"
        private const val CHANNELS = 3
        private const val CROP = 224
        private const val RESIZE_SHORT = 256
        private const val CLASSES = 4
        private const val QUARTER = 90
        private const val MIN_EDGE = 32
        private const val CLOSE_SHORT = 512
        private const val CLOSE_GRID = 3
        private const val CLOSE_MARGIN = 0.04f
        private const val HALF_TURN_CLASS = 2
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

        /**
         * Resizes the short side to 256 and takes the middle 224 x 224, as the model was trained, then normalises each
         * channel with the ImageNet mean and deviation. Box averaging does the shrink, which is the family the training
         * pipeline's bilinear resize belongs to.
         */
        internal fun prepare(page: LumaImage, out: FloatBuffer) {
            val scale = RESIZE_SHORT.toFloat() / minOf(page.width, page.height)
            val scaledW = (page.width * scale).toInt().coerceAtLeast(CROP)
            val scaledH = (page.height * scale).toInt().coerceAtLeast(CROP)
            readCrop(page, scale, ((scaledW - CROP) / 2).toFloat(), ((scaledH - CROP) / 2).toFloat(), out)
        }

        /** Where lattice place [index] of [CLOSE_GRID] puts a crop along a side [scaled] pixels long. */
        internal fun closeOrigin(index: Int, scaled: Float): Float {
            val at = CLOSE_MARGIN + (1f - 2f * CLOSE_MARGIN) * index / (CLOSE_GRID - 1)
            return (at * scaled - CROP / 2f).coerceIn(0f, maxOf(0f, scaled - CROP))
        }

        /** The [CROP] x [CROP] crop at ([originX], [originY]) of the page drawn at [scale], box read and normalised. */
        internal fun readCrop(page: LumaImage, scale: Float, originX: Float, originY: Float, out: FloatBuffer) {
            val plane = CROP * CROP
            for (cy in 0 until CROP) {
                val y0 = ((originY + cy) / scale).toInt().coerceIn(0, page.height - 1)
                val y1 = (((originY + cy + 1) / scale).toInt()).coerceIn(y0 + 1, page.height)
                for (cx in 0 until CROP) {
                    val x0 = ((originX + cx) / scale).toInt().coerceIn(0, page.width - 1)
                    val x1 = (((originX + cx + 1) / scale).toInt()).coerceIn(x0 + 1, page.width)
                    var sum = 0
                    for (y in y0 until y1) {
                        val row = y * page.width
                        for (x in x0 until x1) sum += page.luminance[row + x].toInt() and 0xFF
                    }
                    val value = sum.toFloat() / ((y1 - y0) * (x1 - x0)) / 255f
                    for (channel in 0 until CHANNELS) {
                        out.put(channel * plane + cy * CROP + cx, (value - MEAN[channel]) / STD[channel])
                    }
                }
            }
        }
    }
}
