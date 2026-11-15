// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import ai.onnxruntime.OnnxTensor
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.DocumentDetector
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.ml.onnx.ModelIntegrityException
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp

/**
 * Page detection on a learned model (FR-CAP-002, M1 1.3-08).
 *
 * The network (see `docs/models.md`, `tools/train/detector`) takes the whole frame as a 192x192 grayscale
 * picture and answers with the four page corners and whether there is a page at all. The soft-argmax that
 * turns corner heatmaps into coordinates is inside the exported graph, so everything this class does around
 * the model is: shrink the frame, run it, and refuse an answer that is not a plausible page.
 *
 * ## "Plausible" is a check, not a hope
 *
 * A network asked for four corners always gives four corners. A frame of a wall gets a quad too, only with a
 * low presence score - but a confident wrong answer exists as well, so the geometry is checked independently:
 * the corners must make a convex quadrilateral that covers a sensible part of the frame. An answer that fails
 * is reported as confidence 0, which the registry reads as "no page" and falls through to the classic detector.
 *
 * ## Availability
 *
 * The model is opened on first use. If the file fails its hash, or the model fails [MAX_TRANSIENT_FAILURES] runs
 * in a row, the detector marks itself unavailable and says why through [onUnavailable] once; the registry then uses
 * the classic detector (FR-CAP-002: a missing model degrades, it does not stop the camera). A single failed run
 * (an allocation refused under memory pressure, a session closed by a trim) only loses that frame: disabling the
 * learned detector for the rest of the process over one bad moment would be a lasting quality loss.
 */
class MlDocumentDetector(
    private val runtime: OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec = PageCornerModel.SPEC,
    private val clockNanos: () -> Long = System::nanoTime,
    private val onUnavailable: (String) -> Unit = {},
    /** The second-stage corner model ([MlCornerRefiner]); without it a still's corners are only fitted to its edges. */
    private val corners: MlCornerRefiner? = null,
    /**
     * The page-mask model that judges a still's outlines ([detectStill], S4-005, S8); without it, or when it cannot run, a still
     * is found by this detector alone, as before.
     */
    private val stillPages: MlPageMask? = null,
    /** One line per judged still: the mask model's time, the judge's, and which outline won; for the timing log. */
    private val onStillTiming: (String) -> Unit = {},
) : DocumentDetector {
    override val source: DetectionSource = DetectionSource.ML

    @Volatile
    private var failed = false

    /** Runs that failed since the last one that worked; guarded by the instance lock. */
    private var consecutiveFailures = 0

    /**
     * A direct buffer in native order, which ONNX Runtime wraps as it is; a heap buffer would be copied into a fresh
     * direct one on every frame.
     */
    private val input: FloatBuffer =
        ByteBuffer.allocateDirect(SIZE * SIZE * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()

    override val isAvailable: Boolean get() = !failed

    override suspend fun detect(frame: LumaImage): Detection = detectBlocking(frame)

    override fun refineCorners(still: LumaImage, quad: Quad): Quad? = if (failed) null else corners?.refine(still, quad)

    override suspend fun detectStill(frame: LumaImage): Detection = detectStillBlocking(frame)

    /** The last judged still outline and how far its candidates were apart ([MlStillJudge.Judged.spread]). */
    @Volatile
    private var lastStill: Pair<Quad, Float>? = null

    override fun stillSpread(quad: Quad): Float? = lastStill?.takeIf { it.first == quad }?.second

    /**
     * The first outline of a still ([frame] at about 640 pixels on its long side): this detector's answer, judged against the page
     * mask's own outline and its corner head by [MlStillJudge]. Without the mask model, or when it fails, this detector's answer.
     */
    fun detectStillBlocking(frame: LumaImage): Detection {
        val started = clockNanos()
        lastStill = null
        val regressor = detectBlocking(frame)
        val mask = stillPages?.run(frame) ?: return regressor
        val judged = MlStillJudge.pick(mask, regressor, frame.width, frame.height)
        if (judged.detection.isUsable) lastStill = judged.detection.quad to judged.spread
        val total = (clockNanos() - started) / NANOS_PER_MILLI
        onStillTiming("still outline ${frame.width}x${frame.height}: page mask ${mask.millis} ms, all ${total} ms, picked ${judged.pick}")
        return judged.detection.copy(elapsedMillis = total)
    }

    /** The synchronous core, which is what the eval runner and the host tests call. */
    @Synchronized
    fun detectBlocking(frame: LumaImage): Detection {
        if (failed) return Detection.fullFrame(source = DetectionSource.ML)
        val started = clockNanos()
        return try {
            val detection = runtime.withSession(spec, modelBytes) { session ->
                shrinkInto(frame, input)
                input.rewind()
                OnnxTensor.createTensor(runtime.env, input, longArrayOf(1, 1, SIZE.toLong(), SIZE.toLong())).use { tensor ->
                    session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                        val coords = FloatArray(COORD_COUNT)
                        (result.get(COORDS_NAME).get() as OnnxTensor).floatBuffer.get(coords)
                        val logit = (result.get(PRESENCE_NAME).get() as OnnxTensor).floatBuffer.get(0)
                        interpret(coords, logit, (clockNanos() - started) / NANOS_PER_MILLI)
                    }
                }
            }
            consecutiveFailures = 0
            detection
        } catch (t: Throwable) {
            // A file that fails its hash will fail every time; anything else gets a few more frames before giving up.
            consecutiveFailures++
            if (t is ModelIntegrityException || consecutiveFailures >= MAX_TRANSIENT_FAILURES) {
                failed = true
                onUnavailable("${t.javaClass.simpleName}: ${t.message}")
            }
            Detection.fullFrame(source = DetectionSource.ML)
        }
    }

    companion object {
        const val SIZE = 192

        /** Failed runs in a row after which the model is treated as unusable for the rest of the process. */
        const val MAX_TRANSIENT_FAILURES = 5
        private const val INPUT_NAME = "luma"
        private const val COORDS_NAME = "coords"
        private const val PRESENCE_NAME = "presence"
        private const val COORD_COUNT = 8
        private const val NANOS_PER_MILLI = 1_000_000L

        /** The smallest share of the frame a page may cover before it is probably something else. */
        private const val MIN_AREA = 0.02f

        /**
         * Box-filters [frame] down to the model's square input and normalises it as the network was trained:
         * `(y / 255 - 0.5) / 0.5`. The aspect ratio is stretched, not letterboxed, because the network was
         * trained on stretched frames and its quad is a fraction of the frame either way.
         */
        internal fun shrinkInto(frame: LumaImage, out: FloatBuffer) = shrinkInto(frame, out, SIZE)

        /** [shrinkInto] for a model whose input is [size] x [size] ([MlPageMask]). */
        internal fun shrinkInto(frame: LumaImage, out: FloatBuffer, size: Int) {
            val w = frame.width
            val h = frame.height
            val data = frame.luminance
            for (oy in 0 until size) {
                val y0 = oy * h / size
                val y1 = maxOf(y0 + 1, (oy + 1) * h / size)
                for (ox in 0 until size) {
                    val x0 = ox * w / size
                    val x1 = maxOf(x0 + 1, (ox + 1) * w / size)
                    var sum = 0
                    for (y in y0 until y1) {
                        val row = y * w
                        for (x in x0 until x1) sum += data[row + x].toInt() and 0xFF
                    }
                    val mean = sum.toFloat() / ((y1 - y0) * (x1 - x0))
                    out.put(oy * size + ox, (mean / 255f - 0.5f) / 0.5f)
                }
            }
        }

        internal fun interpret(coords: FloatArray, presenceLogit: Float, elapsedMillis: Long): Detection {
            val presence = 1f / (1f + exp(-presenceLogit))
            val quad = Quad(
                Point(coords[0].coerceIn(0f, 1f), coords[1].coerceIn(0f, 1f)),
                Point(coords[2].coerceIn(0f, 1f), coords[3].coerceIn(0f, 1f)),
                Point(coords[4].coerceIn(0f, 1f), coords[5].coerceIn(0f, 1f)),
                Point(coords[6].coerceIn(0f, 1f), coords[7].coerceIn(0f, 1f)),
            )
            val plausible = isConvex(quad) && area(quad) >= MIN_AREA
            return Detection(
                quad = quad,
                confidence = if (plausible) presence else 0f,
                source = DetectionSource.ML,
                elapsedMillis = elapsedMillis,
            )
        }

        /** Shoelace area of the quad, as a share of the unit frame. */
        internal fun area(q: Quad): Float {
            val p = q.points
            var sum = 0f
            for (i in 0 until 4) {
                val a = p[i]
                val b = p[(i + 1) % 4]
                sum += a.x * b.y - b.x * a.y
            }
            return abs(sum) / 2f
        }

        /** True when every turn of the outline goes the same way, i.e. the page does not fold over itself. */
        internal fun isConvex(q: Quad): Boolean {
            val p = q.points
            var sign = 0
            for (i in 0 until 4) {
                val a = p[i]
                val b = p[(i + 1) % 4]
                val c = p[(i + 2) % 4]
                val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
                if (abs(cross) < 1e-9f) return false
                val s = if (cross > 0) 1 else -1
                if (sign == 0) {
                    sign = s
                } else if (s != sign) {
                    return false
                }
            }
            return true
        }
    }
}

/** The model this detector ships with (docs/models.md). */
object PageCornerModel {
    const val ASSET_PATH = "models/detector/page_corners_v3.onnx"

    /** The hash of the shipped file; `PageCornerModelTest` fails if the asset and this value disagree. */
    val SPEC = ModelSpec(
        id = "page_corners_v3",
        sha256 = "ec8f21cad7fb43d96487adaba7dac561f0782648c058739d7c6461262e57d87b",
    )
}
