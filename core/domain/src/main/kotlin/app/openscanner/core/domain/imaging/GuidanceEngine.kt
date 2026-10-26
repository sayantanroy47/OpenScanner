// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.LumaImage
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * What the viewfinder tells the user, and whether the shutter may fire on its own.
 *
 * One value, not several: "hold steady" and "too dark" are mutually exclusive instructions, and a
 * screen that shows both at once is worse than one that shows neither. Whatever the frame's worst
 * problem is, that is the only thing said (FR-CAP-003).
 */
data class Guidance(
    /** The one instruction to show, or [Hint.NONE] when everything is fine. */
    val hint: Hint,
    /** 0-1 per term, for the diagnostics screen and for a test to assert against. */
    val scores: GuidanceScores,
    /** True when an automatic capture may fire on this frame. */
    val readyToCapture: Boolean,
) {
    /** The single instruction the user sees. */
    enum class Hint {
        /** Nothing to say: the frame is good. */
        NONE,

        /** No page was found in the frame (FR-CAP-002). */
        NO_PAGE,

        /** The frame is blurred, usually by movement (FR-CAP-003). */
        BLURRY,

        /** Too dark to read the page. */
        TOO_DARK,

        /** Too bright: highlights are clipped and the text washes out. */
        TOO_BRIGHT,

        /** The page is found and sharp but the phone is still moving. */
        MOVING,

        /** The page is found but sits too far from the middle of the frame (FR-CAP-004). */
        CENTER_PAGE,

        /** A page was just captured; auto-capture waits for the next one to be brought in (FR-CAP-003). */
        NEXT_PAGE,

        /** Everything is good but the frame has not been good for long enough yet. */
        HOLD_STILL,
    }
}

/** The individual measurements behind a [Guidance], so a decision is never a bare boolean. */
data class GuidanceScores(
    /** 1 when a page was found with confidence, 0 when nothing was. */
    val detection: Float = 0f,
    /** 1 for a crisp frame, 0 for heavy motion blur. */
    val sharpness: Float = 0f,
    /** 1 for a well-exposed frame; falls off towards both ends. */
    val exposure: Float = 0f,
    /** True when the exposure failure is darkness rather than brightness. */
    val exposureIsDark: Boolean = false,
    /** 1 when the frame is similar to the last one, 0 when the scene jumped. */
    val steadiness: Float = 0f,
    /** How much of the frame's area the detected page covers. */
    val coverage: Float = 0f,
    /**
     * The unclamped focus measure, the variance of the Laplacian. [sharpness] saturates at 1 from the ceiling upwards, so a
     * page that is sharper than the ceiling looks the same at every frame; a ranking of frames by sharpness needs this.
     */
    val sharpnessVariance: Float = 0f,
) {
    /** The weakest term, which is what the guidance is about. */
    val weakest: Float get() = minOf(detection, sharpness, exposure, steadiness)
}

/**
 * The smart-capture guidance engine (FR-CAP-003, ARD 8).
 *
 * It answers one question per frame: *may the shutter fire, and if not, what should the user do?* The
 * answer comes from four measurements that between them cover every way a scan goes wrong:
 *
 * - **detection** - is there a page? A capture with no page in it is a photo of a desk.
 * - **sharpness** - is it in focus? Measured as the variance of the Laplacian, which is the standard
 *   focus measure and is cheap: one 3x3 convolution and a variance.
 * - **exposure** - is it readable? Measured from the luminance histogram: clipping at either end and a
 *   mean that is nowhere near mid-grey are both failures, and a dark page of black text on white paper
 *   is *correct*, so the test is deliberately loose.
 * - **steadiness** - has it stopped moving? Measured as the mean absolute difference against the
 *   previous frame, which is what "hold still" needs and what a motion-blur test alone cannot give.
 *
 * Auto-capture then requires [AUTO_CAPTURE_CONSECUTIVE_FRAMES] consecutive good frames. One good frame
 * is luck - a hand passing over the page produces one sharp frame - and firing on it produces the
 * blurry photo the whole feature exists to prevent.
 *
 * The engine is stateful in exactly one way, the previous frame, and it is a normal class rather than a
 * coroutine-driven service so a test can feed it frames and assert on the decisions.
 */
class GuidanceEngine(
    private val config: Config = Config(),
) {
    private var previousFrame: LumaImage? = null

    /** The bytes behind [previousFrame]: the engine's own, never the pooled buffer the frame arrived in. */
    private var previousBytes: ByteArray = ByteArray(0)
    private var previousQuad: Quad? = null
    private var consecutiveGoodFrames: Int = 0

    /** True after a capture fires, until the page has visibly been taken away or the scene has changed. */
    private var awaitingMoveAway: Boolean = false
    private var framesWithoutPage: Int = 0
    private var framesSceneMoved: Int = 0

    /** The tuning, exposed so a test can pin behaviour without reaching into the algorithm. */
    data class Config(
        /** Below this Laplacian variance the frame counts as blurred. */
        val sharpnessFloor: Float = 28f,
        /** The variance at which sharpness scores a full 1. */
        val sharpnessCeiling: Float = 220f,
        /** Mean luminance below this is too dark to read. */
        val darkMean: Float = 60f,
        /**
         * Mean luminance above which the frame is washed out.
         *
         * Deliberately close to white. A scan of paper under a desk lamp has a mean around 240, and an
         * earlier value of 205 marked those frames as badly exposed - which is backwards, because a
         * bright page is what a good scan looks like. The mean term is a backstop for a frame that is
         * genuinely blown out; clipping is what catches real highlight loss.
         */
        val brightMean: Float = 242f,
        /** Fraction of pixels at either extreme that counts as clipping. */
        val clippingTolerance: Float = 0.18f,
        /** Mean absolute difference per pixel above which the scene counts as moving, in 0-255. */
        val motionCeiling: Float = 9f,
        /** How many good frames in a row auto-capture needs. */
        val consecutiveFrames: Int = 4,
        /** The detection confidence below which "no page" is the guidance. */
        val detectionFloor: Float = Detection.DETECTION_CONFIDENCE_FLOOR,
        /** The area fraction of the frame the page must cover to be worth capturing. */
        val minimumCoverage: Float = 0.12f,
        /** The centring score below which the page counts as off to one side. 0 disables the check. */
        val centringFloor: Float = 0.3f,
        /**
         * The largest corner movement between two detections, as a fraction of the frame, that still counts as
         * steady. The detector's quad shakes before the pixels visibly differ, so this catches a hand that has
         * not settled when a frame difference would already call it still.
         */
        val jitterCeiling: Float = 0.02f,
        /**
         * Consecutive frames without a usable page, or with the scene changed, that count as the page having been taken
         * away. One frame is not enough: a detector that drops a page for a single frame has not moved the page.
         */
        val moveAwayFrames: Int = 3,
    )

    /** Forgets the history; called when the viewfinder restarts. */
    fun reset() {
        previousFrame = null
        previousQuad = null
        consecutiveGoodFrames = 0
        awaitingMoveAway = false
        framesWithoutPage = 0
        framesSceneMoved = 0
    }

    /**
     * Tells the engine a capture fired.
     *
     * A page that is still sitting under the phone is a good frame, and without this the engine would fire
     * on it again as soon as its streak rebuilt: ten photographs of one page. After a fire the engine stays
     * quiet until the page is gone (no detection for [Config.moveAwayFrames] frames) or the scene has moved
     * enough to be a different page, and says so with [Guidance.Hint.NEXT_PAGE].
     */
    fun noteFired() {
        consecutiveGoodFrames = 0
        awaitingMoveAway = true
        framesWithoutPage = 0
        framesSceneMoved = 0
    }

    /**
     * Scores one frame.
     *
     * @param frame the analysis-resolution luminance frame, the same one the detector sees.
     * @param detection what the detector found in it.
     * @param autoCaptureEnabled false when the user turned auto-capture off or the mode forbids it, in
     *   which case the guidance still runs - the hints are useful either way - but nothing fires.
     */
    fun evaluate(
        frame: LumaImage,
        detection: Detection,
        autoCaptureEnabled: Boolean,
    ): Guidance {
        val detectionScore = if (detection.isUsable) {
            ((detection.confidence - config.detectionFloor) / (1f - config.detectionFloor))
                .coerceIn(0f, 1f)
        } else {
            0f
        }
        val coverage = if (detection.isUsable) {
            (quadArea(detection.quad) / config.minimumCoverage).coerceIn(0f, 1f)
        } else {
            0f
        }
        val sharpness = sharpnessScore(frame)
        val exposure = exposureScore(frame)
        val frameChange = steadinessScore(frame)
        val steadiness = min(frameChange, jitterScore(detection))
        val centring = if (detection.isUsable) centringScore(detection.quad) else 0f
        previousQuad = detection.quad.takeIf { detection.isUsable }

        val scores = GuidanceScores(
            detection = detectionScore,
            sharpness = sharpness,
            exposure = exposure,
            exposureIsDark = lastExposureIsDark,
            steadiness = steadiness,
            coverage = coverage,
            sharpnessVariance = lastSharpnessVariance,
        )

        previousFrame = keepCopy(frame)

        if (awaitingMoveAway) {
            // The outline term is left out on purpose: a dropped detection scores 0 there, and one dropout must not count
            // as the page being moved away. The page is still under the phone, so its pixels barely change either.
            framesWithoutPage = if (detection.isUsable) 0 else framesWithoutPage + 1
            framesSceneMoved = if (frameChange < MOVED_SCENE) framesSceneMoved + 1 else 0
            if (framesWithoutPage >= config.moveAwayFrames || framesSceneMoved >= config.moveAwayFrames) {
                awaitingMoveAway = false
            }
        }

        val good = detection.isUsable &&
            coverage >= 1f &&
            centring >= config.centringFloor &&
            !awaitingMoveAway &&
            sharpness >= config.readyThreshold &&
            exposure >= config.readyThreshold &&
            steadiness >= config.readyThreshold

        consecutiveGoodFrames = if (good) consecutiveGoodFrames + 1 else 0

        val hint = if (awaitingMoveAway && detection.isUsable) {
            Guidance.Hint.NEXT_PAGE
        } else {
            hintFor(detection, sharpness, exposure, steadiness, coverage, centring)
        }
        val ready = autoCaptureEnabled && good && consecutiveGoodFrames >= config.consecutiveFrames

        return Guidance(hint = hint, scores = scores, readyToCapture = ready)
    }

    /**
     * The one instruction to show.
     *
     * The order is the order a user can act in: "there is no page" comes before "it is blurry", because
     * sharpening a frame with no page in it is pointless; "move less" comes before "hold still", because
     * holding still is what makes the movement stop.
     */
    private fun hintFor(
        detection: Detection,
        sharpness: Float,
        exposure: Float,
        steadiness: Float,
        coverage: Float,
        centring: Float,
    ): Guidance.Hint = when {
        !detection.isUsable || coverage < 1f -> Guidance.Hint.NO_PAGE
        centring < config.centringFloor -> Guidance.Hint.CENTER_PAGE
        exposure < config.readyThreshold && lastExposureIsDark -> Guidance.Hint.TOO_DARK
        exposure < config.readyThreshold -> Guidance.Hint.TOO_BRIGHT
        sharpness < config.readyThreshold -> Guidance.Hint.BLURRY
        steadiness < config.readyThreshold -> Guidance.Hint.MOVING
        consecutiveGoodFrames < config.consecutiveFrames -> Guidance.Hint.HOLD_STILL
        else -> Guidance.Hint.NONE
    }

    /** The unclamped focus measure of the most recent frame, exposed through [GuidanceScores.sharpnessVariance]. */
    private var lastSharpnessVariance: Float = 0f

    /**
     * True when the most recent exposure failure is darkness, which is decided by the side that fails: a frame with dark
     * clipping (a black table) is too dark even when its mean is well above [Config.darkMean].
     */
    private var lastExposureIsDark: Boolean = false

    /**
     * Focus, as the variance of the Laplacian.
     *
     * A sharp edge has a large second derivative and a blurred one has a small one, so the variance of
     * the Laplacian rises steeply with focus. The 4-neighbour kernel is used rather than the 8-neighbour
     * one because it is separable and half the work, and the threshold is calibrated against it.
     */
    private fun sharpnessScore(frame: LumaImage): Float {
        val width = frame.width
        val height = frame.height
        if (width < 3 || height < 3) return 0f

        // Sampling every other pixel: a focus measure does not need every pixel, and this halves the
        // cost of the most expensive term in the engine.
        var sum = 0.0
        var sumSquares = 0.0
        var count = 0
        var y = 1
        while (y < height - 1) {
            var x = 1
            while (x < width - 1) {
                val laplacian = 4 * frame[x, y] -
                    frame[x - 1, y] - frame[x + 1, y] - frame[x, y - 1] - frame[x, y + 1]
                sum += laplacian
                sumSquares += laplacian.toDouble() * laplacian
                count++
                x += 2
            }
            y += 2
        }
        if (count == 0) return 0f
        val mean = sum / count
        val variance = (sumSquares / count - mean * mean).coerceAtLeast(0.0).toFloat()
        lastSharpnessVariance = variance
        return ((variance - config.sharpnessFloor) / (config.sharpnessCeiling - config.sharpnessFloor))
            .coerceIn(0f, 1f)
    }

    /**
     * Exposure, from the histogram.
     *
     * Two failures, both of which a mean alone misses: a frame can average out to mid-grey while being
     * half pure black and half pure white, and its text is unreadable. So clipping is measured
     * separately from the mean, and either one failing is enough.
     */
    private fun exposureScore(frame: LumaImage): Float {
        val width = frame.width
        val height = frame.height
        if (width <= 0 || height <= 0) return 0f

        var sum = 0.0
        var dark = 0
        var bright = 0
        var count = 0
        var y = 1
        while (y < height - 1) {
            var x = 1
            while (x < width - 1) {
                val value = frame[x, y]
                sum += value
                if (value <= CLIP_LOW) dark++
                if (value >= CLIP_HIGH) bright++
                count++
                x += 2
            }
            y += 2
        }
        if (count == 0) return 0f
        val mean = (sum / count).toFloat()
        val darkFraction = dark.toFloat() / count
        val brightFraction = bright.toFloat() / count

        // Clipping is the harder failure: it cannot be fixed by a filter afterwards.
        val clippingScore = if (darkFraction <= config.clippingTolerance &&
            brightFraction <= config.clippingTolerance
        ) {
            1f
        } else {
            val excess = max(
                darkFraction - config.clippingTolerance,
                brightFraction - config.clippingTolerance,
            )
            (1f - excess / config.clippingTolerance).coerceIn(0f, 1f)
        }

        // The mean is a soft term: a page of black text on white paper sits high, and that is correct.
        val meanScore = when {
            mean < config.darkMean -> {
                (mean / config.darkMean).coerceIn(0f, 1f)
            }

            mean > config.brightMean -> {
                ((255f - mean) / (255f - config.brightMean)).coerceIn(0f, 1f)
            }

            else -> {
                1f
            }
        }

        // The side that is failing decides the hint: clipping at the dark end is darkness even when the mean sits high.
        lastExposureIsDark = when {
            clippingScore >= 1f && meanScore >= 1f -> false
            clippingScore <= meanScore -> darkFraction >= brightFraction
            else -> mean < config.darkMean
        }
        return min(clippingScore, meanScore)
    }

    /**
     * Movement, as the mean absolute difference against the previous frame.
     *
     * A difference rather than optical flow: the question is only "did the scene stop changing", and a
     * per-pixel difference answers it for a fraction of the cost. The first frame of a session scores 0,
     * so a capture can never fire before the engine has seen two frames.
     */
    /**
     * The engine's own copy of [frame], for the next frame's steadiness. The frame's bytes belong to a pooled buffer the lane
     * hands back as soon as this frame is scored, and the camera may refill that same array with a newer frame before the next
     * call; comparing against it could then compare a frame with itself and call a moving phone still. One array, sized to the
     * frame, is reused.
     */
    private fun keepCopy(frame: LumaImage): LumaImage {
        val size = frame.width * frame.height
        val kept = previousFrame
        if (kept != null && kept.width == frame.width && kept.height == frame.height && kept.luminance === previousBytes) {
            frame.luminance.copyInto(previousBytes, 0, 0, size)
            return kept
        }
        if (previousBytes.size != size) previousBytes = ByteArray(size)
        frame.luminance.copyInto(previousBytes, 0, 0, size)
        return LumaImage(frame.width, frame.height, previousBytes)
    }

    private fun steadinessScore(frame: LumaImage): Float {
        val previous = previousFrame ?: return 0f
        if (previous.width != frame.width || previous.height != frame.height) return 0f

        var total = 0L
        var count = 0
        var y = 1
        while (y < frame.height - 1) {
            var x = 1
            while (x < frame.width - 1) {
                total += abs(frame[x, y] - previous[x, y])
                count++
                x += 2
            }
            y += 2
        }
        if (count == 0) return 0f
        val meanDifference = total.toFloat() / count
        return (1f - meanDifference / config.motionCeiling).coerceIn(0f, 1f)
    }

    /**
     * Steadiness of the detected outline itself: the largest corner movement since the last detection.
     * A page the user is still moving jitters here before its pixels differ enough to show in the frame
     * difference, and a missing previous quad (the first detection, or one after a loss) is not evidence of
     * stillness, so it scores 0 rather than 1.
     */
    private fun jitterScore(detection: Detection): Float {
        if (!detection.isUsable) return 0f
        val before = previousQuad ?: return 0f
        // Corner by corner, without the lists `Quad.points` builds: this runs on every analysed frame.
        val now = detection.quad
        val moved = maxOf(
            maxOf(distance(before.topLeft, now.topLeft), distance(before.topRight, now.topRight)),
            maxOf(distance(before.bottomRight, now.bottomRight), distance(before.bottomLeft, now.bottomLeft)),
        )
        return (1f - moved / config.jitterCeiling).coerceIn(0f, 1f)
    }

    /**
     * Nudges a detected quad towards the frame's centre and fills more of it (FR-CAP-004).
     *
     * A detector finds the page; it does not know that a page half out of frame is worth a hint. This
     * returns the score the camera uses to decide whether to suggest moving closer, which the guidance
     * hint surfaces as [Guidance.Hint.NO_PAGE] while the coverage term is still low.
     */
    fun centringScore(quad: Quad): Float {
        val centreX = (quad.topLeft.x + quad.topRight.x + quad.bottomRight.x + quad.bottomLeft.x) / CORNERS
        val centreY = (quad.topLeft.y + quad.topRight.y + quad.bottomRight.y + quad.bottomLeft.y) / CORNERS
        val offset = hypot(centreX - 0.5f, centreY - 0.5f)
        return (1f - offset / MAX_CENTRE_OFFSET).coerceIn(0f, 1f)
    }

    private fun distance(a: Point, b: Point): Float = hypot(a.x - b.x, a.y - b.y)

    private val Config.readyThreshold: Float get() = READY_THRESHOLD

    private companion object {
        /**
         * The score a term must reach to count as good.
         *
         * 0.6 rather than 0.5: at 0.5 a frame is visibly marginal, and auto-capture firing on marginal
         * frames is the failure mode the whole feature has to avoid. Manual capture is never blocked.
         */
        const val READY_THRESHOLD = 0.6f
        /**
         * What counts as clipped.
         *
         * True saturation only. A first attempt used 6 and 249, which called a scan of white paper
         * "clipped": 250 is what paper looks like under a lamp, and treating it as lost highlights
         * would have blocked auto-capture on exactly the documents the feature is for. The test that
         * caught it is `a page with dark text on white paper is not called too dark`.
         */
        const val CLIP_LOW = 2
        const val CLIP_HIGH = 253

        /** How far off-centre a page may be before centring scores 0. */
        const val MAX_CENTRE_OFFSET = 0.35f

        /** A steadiness below this after a capture means the scene changed: the next page is coming in. */
        const val MOVED_SCENE = 0.3f

        const val CORNERS = 4f
    }
}
/**
 * A quad's area in normalised units, by the shoelace formula.
 *
 * Local to this file on purpose: `engine:imaging` has its own copy for pixel-space quads, and a shared
 * helper would mean `core:domain` depending on a detector module for four lines of arithmetic.
 */
internal fun quadArea(quad: Quad): Float {
    // Written out corner by corner rather than over `Quad.points`, which builds a list on every read: this runs per frame.
    val a = quad.topLeft
    val b = quad.topRight
    val c = quad.bottomRight
    val d = quad.bottomLeft
    val sum = (a.x * b.y - b.x * a.y) + (b.x * c.y - c.x * b.y) + (c.x * d.y - d.x * c.y) + (d.x * a.y - a.x * d.y)
    return abs(sum) / 2f
}
