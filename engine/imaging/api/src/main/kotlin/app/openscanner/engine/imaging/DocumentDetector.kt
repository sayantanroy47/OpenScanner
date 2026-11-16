// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln

/**
 * A frame the detector can look at (ARD 8).
 *
 * It is deliberately the smallest possible view of an image - width, height and a grayscale plane -
 * so the detector never depends on a camera type, a bitmap class or a decoder, and can be driven from
 * a test fixture, a JPEG or a CameraX `ImageProxy`'s Y plane without changing.
 *
 * @param luminance one byte per pixel, row-major, `width * height` long. Cameras already deliver Y in
 *   that layout, so a detector can consume the analysis stream without a conversion.
 */
class LumaImage(
    val width: Int,
    val height: Int,
    val luminance: ByteArray,
    /** The pooled buffer this frame's bytes live in, so whoever finishes with it can hand it back. */
    val owner: LumaBuffer? = null,
    /** The same picture in colour, for a still: what [OutlineRescue] judges an outline by. Null for a preview frame. */
    val colour: StillColour? = null,
) {
    init {
        require(luminance.size >= width * height) {
            "A ${width}x$height frame needs ${width * height} bytes, got ${luminance.size}"
        }
    }

    operator fun get(x: Int, y: Int): Int = luminance[y * width + x].toInt() and 0xFF
}

/** What a detector found, with the confidence the pipeline uses to decide whether to trust it. */
data class Detection(
    /**
     * Corners as fractions of the frame, which is what lets a quad found in a preview apply to a
     * full-resolution still (ARD 8).
     */
    val quad: Quad,
    /** 0-1. Below [DETECTION_CONFIDENCE_FLOOR] the pipeline treats the frame as "no page found". */
    val confidence: Float,
    /** Which detector produced it; the diagnostics screen shows this and a test asserts on it. */
    val source: DetectionSource,
    /** How long the pass took, so the frame budget is measurable (NFR-PERF-002). */
    val elapsedMillis: Long = 0,
) {
    val isUsable: Boolean get() = confidence >= DETECTION_CONFIDENCE_FLOOR

    companion object {
        /**
         * The floor below which a detection is treated as "no page". 0.35 is the value the plan's
         * quality gate assumes; Phase 6's eval set is what would move it, and moving it is a
         * one-constant change.
         */
        const val DETECTION_CONFIDENCE_FLOOR = 0.35f

        /** The full frame: what the camera falls back to when nothing was found (FR-CAP-002). */
        fun fullFrame(
            confidence: Float = 0f,
            source: DetectionSource = DetectionSource.FALLBACK,
        ): Detection = Detection(Quad.FULL, confidence, source)
    }
}

/** Which detector produced a result (ARD 8: the learned detector, with the classic one as fallback). */
enum class DetectionSource {
    /** Corner-heatmap + mask model on ONNX Runtime. */
    ML,

    /** Hough lines plus perimeter scoring. */
    CLASSIC,

    /** No page found; the full frame is used. */
    FALLBACK,
}

/**
 * Page detection (ARD 8, FR-CAP-002).
 *
 * Two implementations exist, for two situations: the learned detector ([DetectionSource.ML]) is the default on
 * every device, and the classic one ([DetectionSource.CLASSIC]) answers only when the learned one cannot run
 * (a model that fails its hash, a session the runtime refuses). The registry falls back automatically, so a
 * missing or broken model degrades the camera rather than stopping it.
 */
interface DocumentDetector {
    val source: DetectionSource

    /** True when this detector can run in this build: an ML detector with no model says false. */
    val isAvailable: Boolean get() = true

    /**
     * Finds the page in [frame].
     *
     * Implementations must be fast and allocation-light: this runs at 10-15 Hz on the camera's
     * analysis thread, where a garbage collection pause is a dropped frame (NFR-PERF-002).
     */
    suspend fun detect(frame: LumaImage): Detection

    /**
     * Every page in the frame, best first (M1 1.18-01): several receipts on a table, a pile of cards. The default is the
     * one page [detect] finds, when it is usable; a detector that can tell pages apart overrides it.
     */
    suspend fun detectAll(frame: LumaImage): List<Detection> =
        detect(frame).takeIf { it.isUsable }?.let(::listOf).orEmpty()

    /**
     * True when [detectAll] can return more than one page. A detector that keeps the default answers at most the one
     * page [detect] finds, so the registry can skip it when that answer is already known or cannot win.
     */
    val findsSeveral: Boolean get() = false

    /**
     * The page in [frame] found afresh, never carried over from earlier frames: what a still picture needs. A tracking
     * detector otherwise answers a still with the outline it was following in the preview, and then follows the still.
     */
    suspend fun detectUntracked(frame: LumaImage): Detection = detect(frame)

    /**
     * A look at a still picture (S4-005): [detectUntracked], or a better answer from a model that only stills can afford. The first
     * outline and the look again on the crop around it come here (S8); the rescue's looks at parts of the still stay cheap
     * ([detectUntracked]).
     */
    suspend fun detectStill(frame: LumaImage): Detection = detectUntracked(frame)

    /**
     * [quad] with each corner put right by a closer look at [still] (A2-D02, S1), or null when this detector has no such
     * second stage. [still] is a still picture at about 640 pixels on its long side, upright, the page found in it.
     */
    fun refineCorners(still: LumaImage, quad: Quad): Quad? = null

    /**
     * How much the first look at a still disagreed with itself about [quad] (S8): the largest corner distance, as a fraction of the
     * picture, between [quad] and the other outlines [detectStill] weighed, when [quad] is the outline it last answered; null when
     * it is not, or when this detector weighs no alternatives.
     */
    fun stillSpread(quad: Quad): Float? = null

    /** Forgets whatever the detector remembers between frames; called when the viewfinder restarts. */
    fun reset() = Unit
}

/**
 * What the current capture mode knows about the page it is looking for (M1 1.3-10).
 *
 * A detector looks at pixels and knows nothing about intent. The capture mode does: a business card is 1.586
 * times wider than it is tall, a receipt is a tall strip, a whiteboard fills the frame. That knowledge cannot
 * change what the model sees, but it can change how much a result is believed, and that is all a hint does.
 */
data class DetectionHints(
    /** Long side over short side of the expected page, or null for "any rectangle". */
    val aspectPrior: Float? = null,
    /**
     * How far from [aspectPrior] a shape may be before it counts against the page, as a factor: with a prior of 3 and a
     * spread of 2, anything from 1.5 to 6 is a match. A receipt is as long as the shop made it, so a single ratio
     * would punish most of them; a business card has one ratio, and a spread near 1 says so.
     */
    val aspectSpread: Float = 1f,
    /** True for pages expected to fill the frame edge to edge in bright, glossy light (whiteboards, slides). */
    val toleratesGlare: Boolean = false,
) {
    /**
     * Re-scores [detection] against these hints.
     *
     * The aspect check measures the quad's own sides in pixels, so it does not need the page to be square-on:
     * the average of opposite sides is a fair estimate of the page's width and height under mild perspective.
     * A match leaves the confidence alone; a page twice the prior's shape keeps only part of it. The scale is
     * deliberately gentle - a hint is a prior, and a clearly detected page of an unexpected shape is still a page.
     */
    fun rescore(detection: Detection, frameWidth: Int, frameHeight: Int): Detection {
        if (!detection.isUsable) return detection
        var confidence = detection.confidence
        val prior = aspectPrior
        if (prior != null && prior > 0f) {
            val p = detection.quad.points
            fun px(a: Point, b: Point): Float =
                hypot((a.x - b.x) * frameWidth, (a.y - b.y) * frameHeight)
            val w = (px(p[0], p[1]) + px(p[3], p[2])) / 2f
            val h = (px(p[0], p[3]) + px(p[1], p[2])) / 2f
            if (w > 1f && h > 1f) {
                val long = maxOf(w, h)
                val short = minOf(w, h)
                val gap = (abs(ln(long / short / maxOf(prior, 1f))) - ln(maxOf(aspectSpread, 1f))).coerceAtLeast(0f)
                // 0 at a perfect match, 1 once the shapes differ by a factor of e (about 2.7).
                val mismatch = (gap / 1f).coerceIn(0f, 1f)
                confidence *= 1f - ASPECT_PENALTY * mismatch
            }
        }
        if (toleratesGlare) {
            val p = detection.quad.points
            var sum = 0f
            for (i in 0 until 4) {
                val a = p[i]
                val b = p[(i + 1) % 4]
                sum += a.x * b.y - b.x * a.y
            }
            // A whiteboard or slide that covers most of the frame is the normal case, not a suspicious one.
            if (abs(sum) / 2f > FULL_FRAME_COVERAGE) confidence = maxOf(confidence, GLARE_FLOOR)
        }
        return if (confidence == detection.confidence) detection else detection.copy(confidence = confidence)
    }

    companion object {
        val NONE = DetectionHints()
        private const val ASPECT_PENALTY = 0.5f
        private const val FULL_FRAME_COVERAGE = 0.85f
        private const val GLARE_FLOOR = 0.5f
    }
}

/** Chooses between the available detectors (ADR-0014). */
class DetectorRegistry(
    private val detectors: List<DocumentDetector>,
    private val preferMl: Boolean,
) {
    /** The detector to use now, or null when none is available. */
    fun active(): DocumentDetector? {
        val available = detectors.filter { it.isAvailable }
        if (available.isEmpty()) return null
        return available.firstOrNull { it.source == preferredSource() } ?: available.first()
    }

    /**
     * Runs the preferred detector and falls back when it is unavailable or reports nothing usable.
     *
     * The fallback is the important part: FR-CAP-002 says a detection failure means the full frame is
     * used, not that the camera stops working. [hints] re-score every candidate, so a mode's prior can
     * make the second detector's answer the better one.
     */
    suspend fun detect(frame: LumaImage, hints: DetectionHints = DetectionHints.NONE): Detection {
        val ordered = detectors.filter { it.isAvailable }.sortedByDescending { it.source == preferredSource() }
        ordered.forEach { detector ->
            val result = hints.rescore(detector.detect(frame), frame.width, frame.height)
            if (result.isUsable) return result
        }
        return Detection.fullFrame(source = preferredSource())
    }

    /**
     * Every page in [frame], from whichever detector finds the most (M1 1.18-01). The learned detector finds one page; the classic
     * one can find several, so the camera's several-documents mode gets its answer from there when it finds more.
     *
     * [known] is what [detect] already returned for this same frame with the same [hints], when the caller has it. A detector
     * that finds one page at most ([DocumentDetector.findsSeveral] false) is then not run a second time: its answer is
     * [known] when [known] came from it, and nothing usable otherwise, because [detect] tries those detectors in this same
     * order and stops at the first usable answer. Running it again would cost a second model run per frame and, for a
     * tracking detector, move its tracker twice on one frame. A single-page detector is also skipped once an earlier one has
     * found a page, since it could only tie, and a tie goes to the earlier detector.
     */
    suspend fun detectAll(
        frame: LumaImage,
        hints: DetectionHints = DetectionHints.NONE,
        known: Detection? = null,
    ): List<Detection> {
        val ordered = detectors.filter { it.isAvailable }.sortedByDescending { it.source == preferredSource() }
        var best: List<Detection> = emptyList()
        for (detector in ordered) {
            val found = when {
                !detector.findsSeveral && best.isNotEmpty() -> {
                    continue
                }

                !detector.findsSeveral && known != null -> {
                    if (known.isUsable && known.source == detector.source) listOf(known) else emptyList()
                }

                else -> {
                    detector.detectAll(frame).map { hints.rescore(it, frame.width, frame.height) }.filter { it.isUsable }
                }
            }
            if (found.size > best.size) best = found
        }
        return best
    }

    /**
     * Like [detect], for a still picture: every detector looks afresh ([DocumentDetector.detectUntracked]), so the preview's
     * tracked outline is neither returned for the still nor moved by it.
     */
    suspend fun detectUntracked(frame: LumaImage, hints: DetectionHints = DetectionHints.NONE): Detection {
        val ordered = detectors.filter { it.isAvailable }.sortedByDescending { it.source == preferredSource() }
        ordered.forEach { detector ->
            val result = hints.rescore(detector.detectUntracked(frame), frame.width, frame.height)
            if (result.isUsable) return result
        }
        return Detection.fullFrame(source = preferredSource())
    }

    /**
     * Like [detectUntracked], for a look at a still ([DocumentDetector.detectStill], S4-005): the learned detector's answer judged by
     * the page mask when the app has one. The first outline and the look again on its crop come here (S8); the rescue's looks at
     * parts of the still use [detectUntracked].
     */
    suspend fun detectStill(frame: LumaImage, hints: DetectionHints = DetectionHints.NONE): Detection {
        val ordered = detectors.filter { it.isAvailable }.sortedByDescending { it.source == preferredSource() }
        ordered.forEach { detector ->
            val result = hints.rescore(detector.detectStill(frame), frame.width, frame.height)
            if (result.isUsable) return result
        }
        return Detection.fullFrame(source = preferredSource())
    }

    /**
     * [quad] with its corners put right in [still] by the first available detector that can (A2-D02, S1), or null when
     * none can. [still] is the still at about 640 pixels on its long side.
     */
    fun refineCorners(still: LumaImage, quad: Quad): Quad? =
        detectors.filter { it.isAvailable }.sortedByDescending { it.source == preferredSource() }
            .firstNotNullOfOrNull { it.refineCorners(still, quad) }

    /** [DocumentDetector.stillSpread] from the first available detector that knows [quad] (S8). */
    fun stillSpread(quad: Quad): Float? =
        detectors.filter { it.isAvailable }.sortedByDescending { it.source == preferredSource() }
            .firstNotNullOfOrNull { it.stillSpread(quad) }

    /** Forgets every detector's frame-to-frame memory; the camera calls this whenever the viewfinder restarts. */
    fun reset() = detectors.forEach { it.reset() }

    /** True when the learned detector is the one in use, for the diagnostics screen. */
    val isUsingMl: Boolean
        get() = preferMl && detectors.any { it.isAvailable && it.source == DetectionSource.ML }

    private fun preferredSource(): DetectionSource =
        if (preferMl) DetectionSource.ML else DetectionSource.CLASSIC
}

/** [this] turned clockwise by [quarters] quarter turns; 0 returns the same picture. */
fun LumaImage.turnedClockwise(quarters: Int): LumaImage {
    var current = this
    repeat(((quarters % QUARTER_TURNS) + QUARTER_TURNS) % QUARTER_TURNS) {
        val w = current.width
        val h = current.height
        val out = ByteArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) out[x * h + (h - 1 - y)] = current.luminance[row + x]
        }
        current = LumaImage(h, w, out)
    }
    return current
}

/**
 * [this] shrunk by a box filter so its longer side is at most [maxEdge]; the same picture when it already is. The detector
 * was tuned on preview-sized frames, so a still is shown to it at about that size.
 */
fun LumaImage.shrunkTo(maxEdge: Int): LumaImage {
    val longer = maxOf(width, height)
    if (longer <= maxEdge) return this
    val outW = maxOf(1, width * maxEdge / longer)
    val outH = maxOf(1, height * maxEdge / longer)
    val out = ByteArray(outW * outH)
    for (oy in 0 until outH) {
        val y0 = oy * height / outH
        val y1 = maxOf(y0 + 1, (oy + 1) * height / outH)
        for (ox in 0 until outW) {
            val x0 = ox * width / outW
            val x1 = maxOf(x0 + 1, (ox + 1) * width / outW)
            var sum = 0
            for (y in y0 until y1) {
                val row = y * width
                for (x in x0 until x1) sum += luminance[row + x].toInt() and 0xFF
            }
            out[oy * outW + ox] = (sum / ((y1 - y0) * (x1 - x0))).toByte()
        }
    }
    return LumaImage(outW, outH, out)
}

private const val QUARTER_TURNS = 4
