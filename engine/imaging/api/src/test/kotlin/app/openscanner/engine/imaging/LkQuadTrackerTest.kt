// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class LkQuadTrackerTest {
    private val width = 320
    private val height = 240

    /**
     * A light page on a dark desk, with soft edges and a little texture, whose top-left corner is at
     * ([left], [top]) pixels. Soft edges matter: a hard step has gradient only on the edge pixel itself, and a
     * real camera never delivers one.
     */
    private fun frame(left: Float, top: Float, pageWidth: Float = 170f, pageHeight: Float = 120f): LumaImage {
        val data = ByteArray(width * height)
        val random = java.util.Random(3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val dx = minOf(x - left, left + pageWidth - x)
                val dy = minOf(y - top, top + pageHeight - y)
                val inside = (minOf(dx, dy) / 3f + 0.5f).coerceIn(0f, 1f)
                val texture = ((x * 7 + y * 13) % 11) * 0.8f + random.nextInt(2)
                val value = 60f + inside * (150f + texture)
                data[y * width + x] = value.toInt().coerceIn(0, 255).toByte()
            }
        }
        return LumaImage(width, height, data)
    }

    private fun quadAt(left: Float, top: Float, pageWidth: Float = 170f, pageHeight: Float = 120f) = Quad(
        Point(left / width, top / height),
        Point((left + pageWidth) / width, top / height),
        Point((left + pageWidth) / width, (top + pageHeight) / height),
        Point(left / width, (top + pageHeight) / height),
    )

    private fun maxCornerErrorPx(a: Quad, b: Quad): Float =
        a.points.zip(b.points).maxOf { (p, q) -> hypot((p.x - q.x) * width, (p.y - q.y) * height) }

    @Test
    fun a_small_shift_is_followed_to_a_fraction_of_a_pixel() {
        val tracker = LkQuadTracker()
        tracker.reset(frame(60f, 50f), quadAt(60f, 50f))
        val tracked = tracker.track(frame(64f, 53f))
        assertThat(tracked).isNotNull()
        assertThat(maxCornerErrorPx(tracked!!, quadAt(64f, 53f))).isLessThan(0.7f)
    }

    @Test
    fun a_quick_pan_is_followed_through_the_pyramid() {
        val tracker = LkQuadTracker()
        tracker.reset(frame(60f, 50f), quadAt(60f, 50f))
        val tracked = tracker.track(frame(75f, 62f))
        assertThat(tracked).isNotNull()
        assertThat(maxCornerErrorPx(tracked!!, quadAt(75f, 62f))).isLessThan(1.0f)
    }

    @Test
    fun a_run_of_frames_does_not_drift() {
        val tracker = LkQuadTracker()
        tracker.reset(frame(60f, 50f), quadAt(60f, 50f))
        var tracked: Quad? = null
        for (step in 1..20) tracked = tracker.track(frame(60f + step * 2f, 50f + step))
        assertThat(tracked).isNotNull()
        assertThat(maxCornerErrorPx(tracked!!, quadAt(100f, 70f))).isLessThan(1.5f)
    }

    @Test
    fun a_blank_frame_means_the_page_is_lost() {
        val tracker = LkQuadTracker()
        tracker.reset(frame(60f, 50f), quadAt(60f, 50f))
        val blank = LumaImage(width, height, ByteArray(width * height) { 100 })
        assertThat(tracker.track(blank)).isNull()
        // Once lost it stays lost: asking again must not resurrect the old quad.
        assertThat(tracker.track(frame(60f, 50f))).isNull()
    }

    @Test
    fun before_a_reset_there_is_nothing_to_track() {
        assertThat(LkQuadTracker().track(frame(60f, 50f))).isNull()
    }

    @Test
    fun a_page_that_changed_shape_wildly_is_rejected() {
        val tracker = LkQuadTracker()
        tracker.reset(frame(60f, 50f), quadAt(60f, 50f))
        // A different page entirely, far from where the corners were: the windows have nothing in common.
        val other = frame(190f, 120f, pageWidth = 100f, pageHeight = 90f)
        assertThat(tracker.track(other)).isNull()
    }

    @Test
    fun the_tracked_detector_detects_every_third_frame_and_tracks_between() = runTest {
        var detections = 0
        val inner = object : DocumentDetector {
            override val source = DetectionSource.ML
            override suspend fun detect(frame: LumaImage): Detection {
                detections++
                return Detection(quadAt(60f, 50f), 0.9f, DetectionSource.ML)
            }
        }
        val detector = TrackedDetector(inner, LkQuadTracker(), detectEvery = 3)
        val results = (0 until 6).map { detector.detect(frame(60f + it, 50f)) }
        assertThat(detections).isEqualTo(2)
        assertThat(results.all { it.isUsable }).isTrue()
        // The tracked frames moved with the page, so the quad is no longer the detector's original answer.
        assertThat(abs(results[1].quad.topLeft.x - quadAt(60f, 50f).topLeft.x)).isGreaterThan(0.001f)
    }

    @Test
    fun a_lost_page_is_detected_again_on_the_very_next_frame() = runTest {
        var detections = 0
        val inner = object : DocumentDetector {
            override val source = DetectionSource.ML
            override suspend fun detect(frame: LumaImage): Detection {
                detections++
                return Detection(quadAt(60f, 50f), 0.9f, DetectionSource.ML)
            }
        }
        val detector = TrackedDetector(inner, LkQuadTracker(), detectEvery = 5)
        detector.detect(frame(60f, 50f))
        detector.detect(LumaImage(width, height, ByteArray(width * height) { 100 }))
        assertThat(detections).isEqualTo(2)
    }
}
