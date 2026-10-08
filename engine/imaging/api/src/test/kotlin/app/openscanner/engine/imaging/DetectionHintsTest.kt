// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DetectionHintsTest {
    /** A 640x480 frame, so fractions are not pixels and the test has to do the arithmetic honestly. */
    private val w = 640
    private val h = 480

    private fun box(pixelsWide: Float, pixelsTall: Float) = Quad(
        Point(0.1f, 0.1f),
        Point(0.1f + pixelsWide / w, 0.1f),
        Point(0.1f + pixelsWide / w, 0.1f + pixelsTall / h),
        Point(0.1f, 0.1f + pixelsTall / h),
    )

    private fun detection(quad: Quad) = Detection(quad, 0.9f, DetectionSource.ML)

    @Test
    fun a_card_shaped_quad_keeps_its_confidence_under_a_card_prior() {
        val card = detection(box(317f, 200f)) // 1.585
        val scored = DetectionHints(aspectPrior = 1.586f).rescore(card, w, h)
        assertThat(scored.confidence).isWithin(0.01f).of(0.9f)
    }

    @Test
    fun a_page_of_the_wrong_shape_is_believed_less() {
        val tall = detection(box(150f, 400f))
        val scored = DetectionHints(aspectPrior = 1.586f).rescore(tall, w, h)
        assertThat(scored.confidence).isLessThan(0.7f)
        assertThat(scored.confidence).isGreaterThan(0f)
    }

    @Test
    fun the_prior_ignores_which_way_round_the_page_is_held() {
        val upright = detection(box(200f, 317f))
        val sideways = detection(box(317f, 200f))
        val hints = DetectionHints(aspectPrior = 1.586f)
        assertThat(hints.rescore(upright, w, h).confidence)
            .isWithin(0.01f).of(hints.rescore(sideways, w, h).confidence)
    }

    @Test
    fun no_hints_change_nothing() {
        val d = detection(box(150f, 400f))
        assertThat(DetectionHints.NONE.rescore(d, w, h)).isEqualTo(d)
    }

    @Test
    fun a_near_full_frame_page_is_not_distrusted_when_glare_is_expected() {
        val faint = Detection(box(600f, 440f), 0.4f, DetectionSource.ML)
        assertThat(DetectionHints(toleratesGlare = true).rescore(faint, w, h).confidence).isAtLeast(0.5f)
        assertThat(DetectionHints.NONE.rescore(faint, w, h).confidence).isEqualTo(0.4f)
    }

    @Test
    fun a_result_that_is_already_unusable_is_left_alone() {
        val none = Detection.fullFrame()
        assertThat(DetectionHints(aspectPrior = 1.586f, toleratesGlare = true).rescore(none, w, h)).isEqualTo(none)
    }

    @Test
    fun the_registry_applies_hints_before_deciding_a_result_is_usable() = runTest {
        // Only 0.4 to begin with; the card prior reduces it below the floor, so the registry falls back.
        val wrongShape = object : DocumentDetector {
            override val source = DetectionSource.ML
            override suspend fun detect(frame: LumaImage) = Detection(box(150f, 400f), 0.45f, DetectionSource.ML)
        }
        val registry = DetectorRegistry(listOf(wrongShape), preferMl = true)
        val frame = LumaImage(w, h, ByteArray(w * h))
        assertThat(registry.detect(frame).isUsable).isTrue()
        assertThat(registry.detect(frame, DetectionHints(aspectPrior = 1.586f)).isUsable).isFalse()
    }
}
