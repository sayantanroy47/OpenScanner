// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pipeline

import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.PageAnalysis
import app.openscanner.engine.imaging.PageOrientation
import app.openscanner.engine.imaging.PageOrientationClassifier
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class OrientationStageTest {
    private val w = 480
    private val h = 640

    /** Ruled text lines turned 4 degrees clockwise: what the old automatic deskew would have levelled. */
    private fun tiltedPage(): PageAnalysis {
        val radians = Math.toRadians(4.0)
        val pixels = ByteArray(w * h) { 235.toByte() }
        for (line in 0 until 28) {
            for (dash in 0 until 40) {
                for (dx in 0 until 6) {
                    for (dy in 0 until 4) {
                        val px = 50.0 + dash * 9.2 + dx - w / 2.0
                        val py = 70.0 + line * 18.0 + dy - h / 2.0
                        val x = (px * cos(radians) - py * sin(radians) + w / 2.0).toInt()
                        val y = (px * sin(radians) + py * cos(radians) + h / 2.0).toInt()
                        if (x in 0 until w && y in 0 until h) pixels[y * w + x] = 40
                    }
                }
            }
        }
        return PageAnalysis(w, h, pixels, ByteArray(w * h), ByteArray(w * h))
    }

    private class Classifier(
        private val answer: PageOrientation?,
        override val isAvailable: Boolean = true,
        private val closerLook: Boolean = true,
    ) : PageOrientationClassifier {
        var asked = 0
        var lookedCloser = 0
        override suspend fun classify(page: LumaImage): PageOrientation? {
            asked++
            return answer
        }

        override suspend fun confirmsHalfTurn(page: LumaImage): Boolean {
            lookedCloser++
            return closerLook
        }
    }

    @Test
    fun a_tilted_page_is_never_levelled_automatically() = runTest {
        val stage = OrientationStage({ tiltedPage() }, Classifier(PageOrientation(turnedClockwise = 0, confidence = 0.99f)))

        val decision = stage.decide(ByteArray(0))

        assertThat(decision.straighten).isNull()
        assertThat(decision.quarterTurn).isEqualTo(0)
    }

    @Test
    fun a_sure_quarter_turn_is_still_made() = runTest {
        val stage = OrientationStage({ tiltedPage() }, Classifier(PageOrientation(turnedClockwise = 90, confidence = 0.97f)))

        val decision = stage.decide(ByteArray(0))

        assertThat(decision.quarterTurn).isEqualTo(270)
        assertThat(decision.straighten).isNull()
    }

    @Test
    fun a_half_turn_the_closer_look_agrees_with_is_made_below_the_quarter_turn_bar() = runTest {
        val classifier = Classifier(PageOrientation(turnedClockwise = 180, confidence = 0.5f))
        val stage = OrientationStage({ tiltedPage() }, classifier)

        assertThat(stage.decide(ByteArray(0)).quarterTurn).isEqualTo(180)
        assertThat(classifier.lookedCloser).isEqualTo(1)
    }

    @Test
    fun a_half_turn_the_closer_look_refuses_leaves_the_page_alone() = runTest {
        val stage = OrientationStage(
            { tiltedPage() },
            Classifier(PageOrientation(turnedClockwise = 180, confidence = 0.91f), closerLook = false),
        )

        assertThat(stage.decide(ByteArray(0)).quarterTurn).isNull()
    }

    @Test
    fun a_half_turn_said_too_faintly_is_not_even_looked_at_again() = runTest {
        val classifier = Classifier(PageOrientation(turnedClockwise = 180, confidence = 0.3f))
        val stage = OrientationStage({ tiltedPage() }, classifier)

        assertThat(stage.decide(ByteArray(0)).quarterTurn).isNull()
        assertThat(classifier.lookedCloser).isEqualTo(0)
    }

    @Test
    fun a_quarter_turn_below_the_bar_gets_no_closer_look_and_no_turn() = runTest {
        val classifier = Classifier(PageOrientation(turnedClockwise = 90, confidence = 0.6f))
        val stage = OrientationStage({ tiltedPage() }, classifier)

        assertThat(stage.decide(ByteArray(0)).quarterTurn).isNull()
        assertThat(classifier.lookedCloser).isEqualTo(0)
    }

    @Test
    fun with_no_classifier_the_page_is_not_even_looked_at() = runTest {
        var analysed = 0
        val classifier = Classifier(null, isAvailable = false)
        val stage = OrientationStage({
            analysed++
            tiltedPage()
        }, classifier)

        val decision = stage.decide(ByteArray(0))

        assertThat(decision).isEqualTo(OrientationStage.Decision(null, null))
        assertThat(analysed).isEqualTo(0)
        assertThat(classifier.asked).isEqualTo(0)
    }
}
