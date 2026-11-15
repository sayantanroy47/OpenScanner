// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import ai.onnxruntime.OnnxTensor
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.ml.onnx.ModelIntegrityException
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.exp

/** What the page-mask model says about a picture: page logits on a [MlPageMask.MASK] grid, its corner head, its presence. */
class PageMaskAnswer(
    /** Row-major [MlPageMask.MASK] x [MlPageMask.MASK] logits, > 0 is page, over the picture squashed square. */
    val logits: FloatArray,
    /** The corner head's outline, fractions of the picture, clamped into it. */
    val head: Quad,
    /** P(a page is in the picture), 0-1. */
    val presence: Float,
    /** How long the model run took. */
    val millis: Long,
)

/**
 * The page-mask model (S4, now `page_mask_v2`, S8): the whole picture squashed to [SIZE] x [SIZE] grayscale in, a [MASK] x [MASK] page mask,
 * a corner head and a presence logit out. It only looks at stills, never at the preview ([MlStillJudge]).
 *
 * Opened on first use; a file that fails its hash, or [MAX_TRANSIENT_FAILURES] failed runs in a row, turn it off for the rest of
 * the process, and [run] then answers null so the still is found the way it was before (page_corners_v3 alone).
 */
class MlPageMask(
    private val runtime: OrtRuntime,
    private val modelBytes: () -> ByteArray,
    private val spec: ModelSpec = PageMaskModel.SPEC,
    private val clockNanos: () -> Long = System::nanoTime,
    private val onUnavailable: (String) -> Unit = {},
) {
    @Volatile
    private var failed = false

    /** Runs that failed in a row; guarded by the instance lock. */
    private var consecutiveFailures = 0

    /** Direct and in native order, so ONNX Runtime wraps it instead of copying it. */
    private val input: FloatBuffer =
        ByteBuffer.allocateDirect(SIZE * SIZE * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()

    val isAvailable: Boolean get() = !failed

    /** The model's answer for [frame] (a still at about 640 pixels on its long side, upright), or null when it cannot run. */
    @Synchronized
    fun run(frame: LumaImage): PageMaskAnswer? {
        if (failed || frame.width < MIN_EDGE || frame.height < MIN_EDGE) return null
        val started = clockNanos()
        return try {
            val answer = runtime.withSession(spec, modelBytes) { session ->
                MlDocumentDetector.shrinkInto(frame, input, SIZE)
                input.rewind()
                OnnxTensor.createTensor(runtime.env, input, longArrayOf(1, 1, SIZE.toLong(), SIZE.toLong())).use { tensor ->
                    session.run(mapOf(INPUT_NAME to tensor)).use { result ->
                        val logits = FloatArray(MASK * MASK)
                        (result.get(MASK_NAME).get() as OnnxTensor).floatBuffer.get(logits)
                        val coords = FloatArray(COORD_COUNT)
                        (result.get(COORDS_NAME).get() as OnnxTensor).floatBuffer.get(coords)
                        val logit = (result.get(PRESENCE_NAME).get() as OnnxTensor).floatBuffer.get(0)
                        val head = Quad(
                            Point(coords[0].coerceIn(0f, 1f), coords[1].coerceIn(0f, 1f)),
                            Point(coords[2].coerceIn(0f, 1f), coords[3].coerceIn(0f, 1f)),
                            Point(coords[4].coerceIn(0f, 1f), coords[5].coerceIn(0f, 1f)),
                            Point(coords[6].coerceIn(0f, 1f), coords[7].coerceIn(0f, 1f)),
                        )
                        PageMaskAnswer(logits, head, 1f / (1f + exp(-logit)), (clockNanos() - started) / NANOS_PER_MILLI)
                    }
                }
            }
            consecutiveFailures = 0
            answer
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
        const val SIZE = 256
        const val MASK = SIZE / 2
        const val MAX_TRANSIENT_FAILURES = 5
        private const val MIN_EDGE = 32
        private const val COORD_COUNT = 8
        private const val INPUT_NAME = "luma"
        private const val MASK_NAME = "mask"
        private const val COORDS_NAME = "coords"
        private const val PRESENCE_NAME = "presence"
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}

/**
 * The first outline of a still, chosen by the page mask (S4-005): the outline [MaskQuad] reads off the mask, the mask model's corner
 * head and page_corners_v3's answer are each drawn on the mask's grid, and the one that covers the page best ([MaskQuad.cover])
 * wins. On a tie the earlier of those three wins. Only usable outlines take part; with none, the answer is not usable.
 *
 * Measured through the whole still chain (re-detect, corner model, fit, rescue) on S1's held-out photographs with a regressor that
 * never saw them, with this box shrink (`audit3/S4.md`, docs/models.md): Mendeley outlines more than 8 % off 25.6 % -> 21.0 % (paired
 * CI -7.4...-1.6 points), tilted over 4 degrees 26.9 % -> 23.0 % (CI -7.1...-0.7); SmartDoc 3.7 % -> 2.3 % over 4 degrees (n.s.).
 */
object MlStillJudge {
    /** The smallest share of the picture an outline may cover, as for [MlDocumentDetector]. */
    private const val MIN_AREA = 0.02f

    /** Which outline won, for the timing log and the tests. */
    enum class Pick { MASK, HEAD, REGRESSOR, NONE }

    /**
     * [spread]: the largest distance, as a fraction of the picture, from the chosen outline's corners to those of any other outline
     * that took part (S8). When the mask's fit, its corner head and page_corners_v3 point at the same page they agree to a pixel or
     * two; when they do not, the still is one the first look was unsure of. 0 with only one outline.
     */
    class Judged(val detection: Detection, val pick: Pick, val spread: Float = 0f)

    /** The judged outline for a [width] x [height] picture from [mask] and the regressor's [regressor] answer. */
    fun pick(mask: PageMaskAnswer, regressor: Detection, width: Int, height: Int): Judged {
        val floor = Detection.DETECTION_CONFIDENCE_FLOOR
        val plausible = { q: Quad -> MlDocumentDetector.isConvex(q) && MlDocumentDetector.area(q) >= MIN_AREA }
        val fitted = MaskQuad.quad(mask.logits, MlPageMask.MASK, width, height)?.let { q ->
            Quad(q.points[0].clamped(), q.points[1].clamped(), q.points[2].clamped(), q.points[3].clamped())
        }
        val candidates = ArrayList<Pair<Pick, Quad>>(3)
        if (fitted != null && mask.presence >= floor && plausible(fitted)) candidates += Pick.MASK to fitted
        if (mask.presence >= floor && plausible(mask.head)) candidates += Pick.HEAD to mask.head
        if (regressor.isUsable) candidates += Pick.REGRESSOR to regressor.quad
        if (candidates.isEmpty()) {
            return Judged(Detection(fitted ?: mask.head, 0f, DetectionSource.ML), Pick.NONE)
        }
        val p = MaskQuad.probabilities(mask.logits, MlPageMask.MASK)
        var best = candidates[0]
        var bestCover = MaskQuad.cover(p, MlPageMask.MASK, best.second)
        for (k in 1 until candidates.size) {
            val c = MaskQuad.cover(p, MlPageMask.MASK, candidates[k].second)
            if (c > bestCover) {
                best = candidates[k]
                bestCover = c
            }
        }
        val confidence = maxOf(mask.presence, if (regressor.isUsable) regressor.confidence else 0f)
        val spread = candidates.filter { it !== best }.maxOfOrNull { (_, other) ->
            best.second.points.zip(other.points).maxOf { (a, b) -> kotlin.math.hypot(a.x - b.x, a.y - b.y) }
        } ?: 0f
        return Judged(Detection(best.second, confidence, DetectionSource.ML), best.first, spread)
    }

    private fun Point.clamped() = Point(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
}

/**
 * The page-mask model the still path ships with (docs/models.md; trained by `tools/train/page_mask/segtrain.py`).
 *
 * page_mask_v2 (S8, round 4) replaced v1: the same network 1.25 times as wide, trained 40,000 steps with light, contrast, blur and
 * noise added on the GPU, on the same credited photographs. It judges both looks at a still (the first and the re-detection on the
 * crop, `StillOutline`), which v1 did not gain from. 3.53 MB (v1 2.32 MB), about twice v1's time per run.
 */
object PageMaskModel {
    const val ASSET_PATH = "models/detector/page_mask_v2.onnx"

    /** The hash of the shipped file; `MlPageMaskTest` fails if the asset and this value disagree. */
    val SPEC = ModelSpec(
        id = "page_mask_v2",
        sha256 = "28bddde88dbd9096917f9a06241332d0c9a44c3bd49871fd910c5b3c5f6af9c9",
    )
}
