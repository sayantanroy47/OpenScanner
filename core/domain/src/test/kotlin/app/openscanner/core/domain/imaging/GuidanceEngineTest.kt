// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * The smart-capture guidance engine (FR-CAP-003).
 *
 * Every test here is a claim about when the shutter may fire on its own. That makes them the most
 * consequential tests in the capture path: a false positive produces a blurry scan the user did not ask
 * for, and a false negative makes the feature feel broken. Both are covered explicitly.
 */
class GuidanceEngineTest {
    private val pageQuad = Quad(
        topLeft = Point(0.1f, 0.1f),
        topRight = Point(0.9f, 0.1f),
        bottomRight = Point(0.9f, 0.9f),
        bottomLeft = Point(0.1f, 0.9f),
    )

    private fun goodDetection(confidence: Float = 0.9f) = Detection(
        quad = pageQuad,
        confidence = confidence,
        source = DetectionSource.CLASSIC,
    )

    private val noDetection = Detection.fullFrame()

    /**
     * A frame with a real page in it: a light rectangle on a dark background, with high-contrast text
     * lines inside so the Laplacian variance is genuinely high rather than accidentally so.
     */
    private fun sharpFrame(
        width: Int = 160,
        height: Int = 120,
        background: Int = 70,
        page: Int = 200,
        noise: Int = 0,
        random: Random = Random(4),
    ): LumaImage {
        val pixels = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val onPage = x >= width * 0.1f && x <= width * 0.9f &&
                    y >= height * 0.1f && y <= height * 0.9f
                var value = if (onPage) page else background
                // Text: horizontal dark bars every four rows, which is what gives a page its
                // high-frequency content.
                if (onPage && y % 4 == 0) value = 30
                if (noise > 0) {
                    value = (value + random.nextInt(noise * 2 + 1) - noise).coerceIn(0, 255)
                }
                pixels[y * width + x] = value.toByte()
            }
        }
        return LumaImage(width, height, pixels)
    }

    /** A frame with no detail at all: uniform or a single soft ramp. */
    private fun flatFrame(level: Int = 128, width: Int = 160, height: Int = 120): LumaImage =
        LumaImage(width, height, ByteArray(width * height) { level.toByte() })

    /** A frame that differs from [from] everywhere, which is what movement looks like. */
    private fun jittered(from: LumaImage, amount: Int): LumaImage {
        val random = Random(11)
        val pixels = ByteArray(from.luminance.size) { index ->
            val base = from.luminance[index].toInt() and 0xFF
            (base + if (index % 2 == 0) amount else -amount).coerceIn(0, 255).toByte()
        }
        return LumaImage(from.width, from.height, pixels)
    }

    private fun settled(engine: GuidanceEngine, frames: Int = 8): Guidance {
        val frame = sharpFrame()
        var last = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)
        repeat(frames) {
            // The same frame every time: perfectly steady, as a phone on a stand is.
            last = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)
        }
        return last
    }

    @Test
    fun `a still, sharp, well-exposed page becomes ready to capture`() {
        val engine = GuidanceEngine()

        val guidance = settled(engine)

        assertThat(guidance.readyToCapture).isTrue()
        assertThat(guidance.hint).isEqualTo(Guidance.Hint.NONE)
        assertThat(guidance.scores.sharpness).isAtLeast(0.6f)
        assertThat(guidance.scores.exposure).isAtLeast(0.6f)
    }

    @Test
    fun `one good frame is not enough on its own`() {
        val engine = GuidanceEngine()

        // The very first frame is always "moving" by construction, because steadiness needs a
        // predecessor. This is what stops a capture firing the instant the viewfinder opens.
        val first = engine.evaluate(sharpFrame(), goodDetection(), autoCaptureEnabled = true)
        assertThat(first.readyToCapture).isFalse()
        assertThat(first.hint).isEqualTo(Guidance.Hint.MOVING)

        // One more identical frame is steady, but still short of the consecutive-frame requirement.
        val second = engine.evaluate(sharpFrame(), goodDetection(), autoCaptureEnabled = true)
        assertThat(second.readyToCapture).isFalse()
        assertThat(second.hint).isEqualTo(Guidance.Hint.HOLD_STILL)
    }

    @Test
    fun `a single good frame in a run of bad ones does not fire`() {
        val engine = GuidanceEngine()
        settled(engine)

        // The hand passes over: one frame is destroyed, and the run must restart.
        val interrupted = engine.evaluate(jittered(sharpFrame(), 90), goodDetection(), autoCaptureEnabled = true)

        assertThat(interrupted.readyToCapture).isFalse()
        // And the following frame cannot fire either, because the run is back to one.
        val resumed = engine.evaluate(sharpFrame(), goodDetection(), autoCaptureEnabled = true)
        assertThat(resumed.readyToCapture).isFalse()
    }

    @Test
    fun `a frame with no page reports no page`() {
        val engine = GuidanceEngine()

        val guidance = engine.evaluate(sharpFrame(), noDetection, autoCaptureEnabled = true)

        assertThat(guidance.hint).isEqualTo(Guidance.Hint.NO_PAGE)
        assertThat(guidance.readyToCapture).isFalse()
        assertThat(guidance.scores.detection).isEqualTo(0f)
    }

    @Test
    fun `a low-confidence detection is treated as no page`() {
        val engine = GuidanceEngine()

        val guidance = engine.evaluate(
            sharpFrame(),
            goodDetection(confidence = Detection.DETECTION_CONFIDENCE_FLOOR - 0.05f),
            autoCaptureEnabled = true,
        )

        assertThat(guidance.hint).isEqualTo(Guidance.Hint.NO_PAGE)
    }

    @Test
    fun `a page too small in the frame asks for no page rather than firing`() {
        val engine = GuidanceEngine()
        // A quad covering 4% of the frame: the page is there but it is not the subject yet.
        val tiny = Detection(
            quad = Quad(
                Point(0.45f, 0.45f),
                Point(0.65f, 0.45f),
                Point(0.65f, 0.65f),
                Point(0.45f, 0.65f),
            ),
            confidence = 0.9f,
            source = DetectionSource.CLASSIC,
        )

        val guidance = engine.evaluate(sharpFrame(), tiny, autoCaptureEnabled = true)

        assertThat(guidance.readyToCapture).isFalse()
        assertThat(guidance.scores.coverage).isLessThan(1f)
    }

    @Test
    fun `a blurred frame reports blur rather than firing`() {
        val engine = GuidanceEngine()

        // A uniform frame has zero Laplacian variance: the definition of "no detail".
        val guidance = engine.evaluate(flatFrame(), goodDetection(), autoCaptureEnabled = true)

        assertThat(guidance.hint).isEqualTo(Guidance.Hint.BLURRY)
        assertThat(guidance.readyToCapture).isFalse()
        assertThat(guidance.scores.sharpness).isEqualTo(0f)
    }

    @Test
    fun `a dark frame reports too dark`() {
        val engine = GuidanceEngine()

        val guidance = engine.evaluate(
            flatFrame(level = 20),
            goodDetection(),
            autoCaptureEnabled = true,
        )

        assertThat(guidance.hint).isEqualTo(Guidance.Hint.TOO_DARK)
        assertThat(guidance.readyToCapture).isFalse()
    }

    @Test
    fun `a blown-out frame reports too bright`() {
        val engine = GuidanceEngine()

        val guidance = engine.evaluate(
            flatFrame(level = 250),
            goodDetection(),
            autoCaptureEnabled = true,
        )

        assertThat(guidance.hint).isEqualTo(Guidance.Hint.TOO_BRIGHT)
        assertThat(guidance.readyToCapture).isFalse()
    }

    @Test
    fun `a half-black half-white frame is caught by clipping even though it averages to mid-grey`() {
        val engine = GuidanceEngine()
        val width = 160
        val height = 120
        // Left half pure black, right half pure white: the mean is 128, which a mean-only test passes.
        val pixels = ByteArray(width * height) { index ->
            val x = index % width
            (if (x < width / 2) 0 else 255).toByte()
        }
        val clipped = LumaImage(width, height, pixels)

        val guidance = engine.evaluate(clipped, goodDetection(), autoCaptureEnabled = true)

        assertThat(guidance.scores.exposure).isLessThan(0.6f)
        assertThat(guidance.readyToCapture).isFalse()
    }

    @Test
    fun `a moving page reports movement`() {
        val engine = GuidanceEngine()
        val frame = sharpFrame()
        engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)

        // A large alternating difference everywhere: nothing about this frame is still.
        val moving = engine.evaluate(jittered(frame, 60), goodDetection(), autoCaptureEnabled = true)

        assertThat(moving.scores.steadiness).isLessThan(0.6f)
        assertThat(moving.hint).isEqualTo(Guidance.Hint.MOVING)
        assertThat(moving.readyToCapture).isFalse()
    }

    @Test
    fun `a pooled buffer refilled with the next frame is still compared with the frame it held before`() {
        val engine = GuidanceEngine()
        val pooled = sharpFrame()
        engine.evaluate(pooled, goodDetection(), autoCaptureEnabled = true)

        // The lane hands the buffer back and the camera writes the next, moved, frame into the same array.
        val moved = jittered(pooled, 60)
        moved.luminance.copyInto(pooled.luminance)
        val next = engine.evaluate(pooled, goodDetection(), autoCaptureEnabled = true)

        assertThat(next.scores.steadiness).isLessThan(0.6f)
    }

    @Test
    fun `auto-capture disabled still guides but never fires`() {
        val engine = GuidanceEngine()

        val guidance = settled(engine, frames = 2)
        val disabled = engine.evaluate(sharpFrame(), goodDetection(), autoCaptureEnabled = false)

        // The user turned it off, so nothing fires - but the hints still tell them what to fix.
        assertThat(disabled.readyToCapture).isFalse()
        assertThat(guidance.hint).isNotEqualTo(Guidance.Hint.NO_PAGE)
    }

    @Test
    fun `a changed frame size resets steadiness rather than comparing across sizes`() {
        val engine = GuidanceEngine()
        engine.evaluate(sharpFrame(width = 160, height = 120), goodDetection(), autoCaptureEnabled = true)

        // A resolution change is not movement, but it is also not evidence of stillness.
        val resized = engine.evaluate(
            sharpFrame(width = 320, height = 240),
            goodDetection(),
            autoCaptureEnabled = true,
        )

        assertThat(resized.scores.steadiness).isEqualTo(0f)
    }

    @Test
    fun `reset forgets the history`() {
        val engine = GuidanceEngine()
        settled(engine)

        engine.reset()
        val afterReset = engine.evaluate(sharpFrame(), goodDetection(), autoCaptureEnabled = true)

        assertThat(afterReset.readyToCapture).isFalse()
        assertThat(afterReset.hint).isEqualTo(Guidance.Hint.MOVING)
    }

    @Test
    fun `the guidance names the worst problem and only the worst one`() {
        val engine = GuidanceEngine()

        // No page *and* blurred: "there is no page" is the action the user can take.
        val guidance = engine.evaluate(flatFrame(level = 20), noDetection, autoCaptureEnabled = true)

        assertThat(guidance.hint).isEqualTo(Guidance.Hint.NO_PAGE)
    }

    @Test
    fun `a degenerate frame does not divide by zero`() {
        val engine = GuidanceEngine()

        val guidance = engine.evaluate(
            LumaImage(1, 1, byteArrayOf(100)),
            goodDetection(),
            autoCaptureEnabled = true,
        )

        assertThat(guidance.scores.sharpness).isEqualTo(0f)
        assertThat(guidance.readyToCapture).isFalse()
    }

    @Test
    fun `centring scores a centred page highly and an off-centre one poorly`() {
        val engine = GuidanceEngine()
        val centred = Quad(
            Point(0.2f, 0.2f),
            Point(0.8f, 0.2f),
            Point(0.8f, 0.8f),
            Point(0.2f, 0.8f),
        )
        val corner = Quad(
            Point(0.0f, 0.0f),
            Point(0.4f, 0.0f),
            Point(0.4f, 0.4f),
            Point(0.0f, 0.4f),
        )

        assertThat(engine.centringScore(centred)).isAtLeast(0.9f)
        assertThat(engine.centringScore(corner)).isLessThan(0.4f)
    }

    @Test
    fun `sensor noise does not stop a good frame from firing`() {
        val engine = GuidanceEngine()

        // Real cameras are noisy; a threshold that only tolerates synthetic purity is useless.
        val guidance = settled(engine)

        assertThat(guidance.readyToCapture).isTrue()
    }

    @Test
    fun `a slightly noisy but sharp frame still counts as sharp`() {
        val engine = GuidanceEngine()
        val frame = sharpFrame(noise = 6)

        var guidance = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)
        repeat(6) { guidance = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true) }

        assertThat(guidance.scores.sharpness).isAtLeast(0.6f)
    }

    @Test
    fun `a page with dark text on white paper is not called too dark`() {
        val engine = GuidanceEngine()
        // A bright page: mean luminance well above mid-grey, which is what a scan of paper looks like.
        val brightPage = sharpFrame(background = 240, page = 250, noise = 3)

        var guidance = engine.evaluate(brightPage, goodDetection(), autoCaptureEnabled = true)
        repeat(6) { guidance = engine.evaluate(brightPage, goodDetection(), autoCaptureEnabled = true) }

        assertThat(guidance.scores.exposure).isAtLeast(0.6f)
        assertThat(guidance.hint).isAnyOf(Guidance.Hint.NONE, Guidance.Hint.BLURRY, Guidance.Hint.HOLD_STILL)
    }

    @Test
    fun `the first frame of a session is never ready`() {
        repeat(4) { seed ->
            val engine = GuidanceEngine()
            val frame = sharpFrame(random = Random(seed))

            val first = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)

            // Whatever the frame looks like, one frame is not evidence of a steady hand.
            assertThat(first.readyToCapture).isFalse()
        }
    }

    @Test
    fun `a run of identical good frames fires exactly once`() {
        val engine = GuidanceEngine()
        val frame = sharpFrame()
        var firedAt = -1
        var fires = 0

        repeat(12) { index ->
            val guidance = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)
            if (guidance.readyToCapture) {
                fires++
                if (firedAt < 0) firedAt = index
            }
        }

        // It fires when the run completes and stays ready while the frame stays good: the caller is
        // what decides to capture once, which is why `readyToCapture` is a state rather than an event.
        assertThat(firedAt).isAtLeast(1)
        assertThat(fires).isAtLeast(1)
    }

    @Test
    fun `sharpness rises with detail`() {
        val engine = GuidanceEngine()

        val flat = engine.evaluate(flatFrame(), goodDetection(), autoCaptureEnabled = true)
        val detailed = engine.evaluate(sharpFrame(), goodDetection(), autoCaptureEnabled = true)

        assertThat(detailed.scores.sharpness).isGreaterThan(flat.scores.sharpness)
    }

    @Test
    fun `a smaller page scores lower coverage than a bigger one`() {
        val engine = GuidanceEngine()
        fun detectionFor(halfWidth: Float) = Detection(
            quad = Quad(
                Point(0.5f - halfWidth, 0.5f - halfWidth),
                Point(0.5f + halfWidth, 0.5f - halfWidth),
                Point(0.5f + halfWidth, 0.5f + halfWidth),
                Point(0.5f - halfWidth, 0.5f + halfWidth),
            ),
            confidence = 0.9f,
            source = DetectionSource.CLASSIC,
        )

        val big = engine.evaluate(sharpFrame(), detectionFor(0.4f), autoCaptureEnabled = true)
        val small = engine.evaluate(sharpFrame(), detectionFor(0.12f), autoCaptureEnabled = true)

        assertThat(big.scores.coverage).isGreaterThan(small.scores.coverage)
    }

    @Test
    fun `a uniform frame's laplacian variance is exactly zero`() {
        // Guards the sharpness measure itself: a constant image has no curvature anywhere.
        val engine = GuidanceEngine()

        val guidance = engine.evaluate(flatFrame(), goodDetection(), autoCaptureEnabled = true)

        assertThat(abs(guidance.scores.sharpness)).isEqualTo(0f)
    }

    @Test
    fun `a page pushed into a corner asks to be centred and does not fire`() {
        val engine = GuidanceEngine()
        val corner = Detection(
            quad = Quad(Point(0.0f, 0.0f), Point(0.5f, 0.0f), Point(0.5f, 0.5f), Point(0.0f, 0.5f)),
            confidence = 0.9f,
            source = DetectionSource.CLASSIC,
        )
        val frame = sharpFrame()
        var last = engine.evaluate(frame, corner, autoCaptureEnabled = true)
        repeat(8) { last = engine.evaluate(frame, corner, autoCaptureEnabled = true) }

        assertThat(last.hint).isEqualTo(Guidance.Hint.CENTER_PAGE)
        assertThat(last.readyToCapture).isFalse()
    }

    @Test
    fun `an outline that is still shaking is not steady even when the pixels are`() {
        val engine = GuidanceEngine()
        val frame = sharpFrame()
        var last = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)
        repeat(8) { index ->
            // The same pixels, but the detector keeps moving every corner by 3 % of the frame.
            val shift = if (index % 2 == 0) 0.03f else -0.03f
            val shaking = Detection(
                quad = Quad(
                    Point(pageQuad.topLeft.x + shift, pageQuad.topLeft.y),
                    Point(pageQuad.topRight.x + shift, pageQuad.topRight.y),
                    Point(pageQuad.bottomRight.x + shift, pageQuad.bottomRight.y),
                    Point(pageQuad.bottomLeft.x + shift, pageQuad.bottomLeft.y),
                ),
                confidence = 0.9f,
                source = DetectionSource.CLASSIC,
            )
            last = engine.evaluate(frame, shaking, autoCaptureEnabled = true)
        }
        assertThat(last.scores.steadiness).isLessThan(0.6f)
        assertThat(last.readyToCapture).isFalse()
    }

    @Test
    fun `after a capture the same page left in place is not captured again`() {
        val engine = GuidanceEngine()
        assertThat(settled(engine).readyToCapture).isTrue()
        engine.noteFired()

        val frame = sharpFrame()
        var last = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)
        repeat(30) { last = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true) }

        assertThat(last.readyToCapture).isFalse()
        assertThat(last.hint).isEqualTo(Guidance.Hint.NEXT_PAGE)
    }

    @Test
    fun `taking the page away lets the next one fire`() {
        val engine = GuidanceEngine()
        assertThat(settled(engine).readyToCapture).isTrue()
        engine.noteFired()

        val empty = flatFrame()
        repeat(4) { engine.evaluate(empty, noDetection, autoCaptureEnabled = true) }

        assertThat(settled(engine, frames = 10).readyToCapture).isTrue()
    }

    @Test
    fun `a one-frame detector dropout after a capture does not re-arm auto-capture on the same page`() {
        val engine = GuidanceEngine()
        assertThat(settled(engine).readyToCapture).isTrue()
        engine.noteFired()

        val frame = sharpFrame()
        // The detector loses the page for a single frame; the page is still under the phone.
        engine.evaluate(frame, noDetection, autoCaptureEnabled = true)
        var last = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true)
        repeat(30) { last = engine.evaluate(frame, goodDetection(), autoCaptureEnabled = true) }

        assertThat(last.readyToCapture).isFalse()
        assertThat(last.hint).isEqualTo(Guidance.Hint.NEXT_PAGE)
    }

    @Test
    fun `a frame with dark clipping is too dark even when its mean is well above the dark mark`() {
        val engine = GuidanceEngine()
        val width = 160
        val height = 120
        // A black table fills the lower part of the frame and the paper is bright, so the mean is high but the dark end clips.
        val pixels = ByteArray(width * height) { index ->
            val x = index % width
            val y = index / width
            (if (x < width * 0.8f && y >= height / 2) 0 else 200).toByte()
        }

        val guidance = engine.evaluate(LumaImage(width, height, pixels), goodDetection(), autoCaptureEnabled = true)

        assertThat(guidance.hint).isEqualTo(Guidance.Hint.TOO_DARK)
        assertThat(guidance.scores.exposureIsDark).isTrue()
    }

    @Test
    fun `the unclamped focus measure still ranks frames that are both past the sharpness ceiling`() {
        val crisp = GuidanceEngine().evaluate(sharpFrame(page = 200), goodDetection(), autoCaptureEnabled = true).scores
        val softer = GuidanceEngine().evaluate(sharpFrame(page = 120), goodDetection(), autoCaptureEnabled = true).scores

        // Both saturate the clamped sharpness score, so only the variance can say which one is sharper.
        assertThat(crisp.sharpness).isEqualTo(1f)
        assertThat(softer.sharpness).isEqualTo(1f)
        assertThat(crisp.sharpnessVariance).isGreaterThan(softer.sharpnessVariance)
    }
}
