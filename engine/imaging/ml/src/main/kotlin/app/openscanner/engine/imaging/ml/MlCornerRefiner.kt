// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import ai.onnxruntime.OnnxTensor
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.ml.onnx.ModelIntegrityException
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Puts each corner of a detected page right, from a close look at it (A2-D02, S1).
 *
 * The page detector sees the whole frame at 192 pixels, so a corner it finds is typically 3 pixels off in the 640-pixel
 * still, and one corner in ten more than 25. This second model looks at a 128-pixel patch of the 640-pixel still centred
 * on each detected corner and answers where in the patch the corner really is, through a heatmap and a soft-argmax inside
 * the graph. Every patch is mirrored so the corner looks like a top-left one (the page towards the bottom right), so one
 * small network serves all four.
 *
 * Measured on photographs it never trained on (`audit/S1.md`): the median corner error in the 640-pixel still went from
 * 3.2 to 1.2 pixels and the 90th percentile from 26.8 to 11.4; followed by [app.openscanner.engine.imaging.QuadRefiner]
 * with a narrow band, the share of straightened SmartDoc pages tilted by more than 2 degrees went from 19 % to 8 %.
 *
 * The patch is read exactly as `tools/train/corner_refiner/cnnref.py` reads it (bilinear, edges repeated, the mirror folded into the
 * read), so the host test can hold this class to the Python numbers.
 */
class MlCornerRefiner(
    private val runtime: OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec = CornerRefinerModel.SPEC,
    private val onUnavailable: (String) -> Unit = {},
) {
    @Volatile
    private var failed = false

    /** Runs that failed in a row; guarded by the instance lock. */
    private var consecutiveFailures = 0

    val isAvailable: Boolean get() = !failed

    private val input: FloatBuffer =
        ByteBuffer.allocateDirect(CORNERS * PATCH * PATCH * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /**
     * [quad] (fractions of [still]) with each corner moved to where the model sees it, or null when the model cannot run.
     * [still] should be the still at about [STILL_EDGE] pixels on its long side, the scale the model was trained at.
     */
    @Synchronized
    fun refine(still: LumaImage, quad: Quad): Quad? {
        if (failed || still.width < MIN_EDGE || still.height < MIN_EDGE) return null
        return try {
            val w = still.width.toFloat()
            val h = still.height.toFloat()
            val centres = FloatArray(CORNERS * 2)
            quad.points.forEachIndexed { i, p ->
                centres[i * 2] = if (MIRROR_X[i]) w - p.x * w else p.x * w
                centres[i * 2 + 1] = if (MIRROR_Y[i]) h - p.y * h else p.y * h
            }
            fill(still, centres, input)
            input.rewind()
            val xy = FloatArray(CORNERS * 2)
            runtime.withSession(spec, modelBytes) { session ->
                val shape = longArrayOf(CORNERS.toLong(), 1, PATCH.toLong(), PATCH.toLong())
                OnnxTensor.createTensor(runtime.env, input, shape).use { tensor ->
                    session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                        (result.get(OUTPUT_NAME).get() as OnnxTensor).floatBuffer.get(xy)
                    }
                }
            }
            consecutiveFailures = 0
            toQuad(xy, centres, w, h)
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
        /** The patch side, in pixels of the still at [STILL_EDGE]. */
        const val PATCH = 128

        /** The long edge of the still the model reads: half the 1,280-pixel decode the camera already makes. */
        const val STILL_EDGE = 640
        const val CORNERS = 4
        const val MAX_TRANSIENT_FAILURES = 5
        private const val MIN_EDGE = 32
        private const val INPUT_NAME = "patch"
        private const val OUTPUT_NAME = "xy"

        /** Top-left, top-right, bottom-right, bottom-left: which of them is mirrored across, and which up and down. */
        private val MIRROR_X = booleanArrayOf(false, true, true, false)
        private val MIRROR_Y = booleanArrayOf(false, false, true, true)

        /**
         * The four patches, normalised as the model was trained, `(y / 255 - 0.5) / 0.5`. [centres] are the corners in the
         * mirrored picture; patch pixel k reads mirrored index k + centre - 64, which is index (size - 1) - that in the
         * picture itself when the axis is mirrored.
         */
        internal fun fill(still: LumaImage, centres: FloatArray, out: FloatBuffer) {
            val w = still.width
            val h = still.height
            val half = PATCH / 2f
            for (corner in 0 until CORNERS) {
                val base = corner * PATCH * PATCH
                for (ky in 0 until PATCH) {
                    val my = ky + centres[corner * 2 + 1] - half
                    val sy = if (MIRROR_Y[corner]) (h - 1) - my else my
                    for (kx in 0 until PATCH) {
                        val mx = kx + centres[corner * 2] - half
                        val sx = if (MIRROR_X[corner]) (w - 1) - mx else mx
                        out.put(base + ky * PATCH + kx, (bilinear(still, sx, sy) / 255f - 0.5f) / 0.5f)
                    }
                }
            }
        }

        /** The model's answers (patch pixels, pixel centres at k + 0.5) back to fractions of the still. */
        internal fun toQuad(xy: FloatArray, centres: FloatArray, w: Float, h: Float): Quad {
            val half = PATCH / 2f
            val points = List(CORNERS) { i ->
                val mx = xy[i * 2] + centres[i * 2] - half
                val my = xy[i * 2 + 1] + centres[i * 2 + 1] - half
                val x = if (MIRROR_X[i]) w - mx else mx
                val y = if (MIRROR_Y[i]) h - my else my
                Point((x / w).coerceIn(0f, 1f), (y / h).coerceIn(0f, 1f))
            }
            return Quad(points[0], points[1], points[2], points[3])
        }

        /** Bilinear brightness at index coordinates (x, y), repeating the edge pixels beyond the picture. */
        internal fun bilinear(image: LumaImage, x: Float, y: Float): Float {
            val w = image.width
            val h = image.height
            val cx = x.coerceIn(0f, w - 1f)
            val cy = y.coerceIn(0f, h - 1f)
            val x0 = cx.toInt().coerceAtMost(w - 2)
            val y0 = cy.toInt().coerceAtMost(h - 2)
            val fx = cx - x0
            val fy = cy - y0
            val data = image.luminance
            val i = y0 * w + x0
            val a = (data[i].toInt() and BYTE).toFloat()
            val b = (data[i + 1].toInt() and BYTE).toFloat()
            val c = (data[i + w].toInt() and BYTE).toFloat()
            val d = (data[i + w + 1].toInt() and BYTE).toFloat()
            val top = a + (b - a) * fx
            val bottom = c + (d - c) * fx
            return top + (bottom - top) * fy
        }

        private const val BYTE = 0xFF
    }
}

/** The corner model this refiner ships with (docs/models.md; trained by `tools/train/corner_refiner/cnn_train.py`). */
object CornerRefinerModel {
    const val ASSET_PATH = "models/detector/corner_refiner_v1.onnx"

    /** The hash of the shipped file; `MlCornerRefinerTest` fails if the asset and this value disagree. */
    val SPEC = ModelSpec(
        id = "corner_refiner_v1",
        sha256 = "177842619f5c96efeef162e97f6e0645eafd8bff89f42b05f9bca098bbb8ac4f",
    )
}
