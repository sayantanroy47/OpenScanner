// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Several-documents mode must not run a one-page detector a second time on a frame [DetectorRegistry.detect] already saw. */
class DetectorRegistryDetectAllTest {
    private val page = Quad(Point(0.1f, 0.1f), Point(0.6f, 0.1f), Point(0.6f, 0.8f), Point(0.1f, 0.8f))
    private val frame = LumaImage(64, 48, ByteArray(64 * 48))

    private class Counting(
        override val source: DetectionSource,
        private val answer: List<Detection>,
        override val findsSeveral: Boolean,
    ) : DocumentDetector {
        var runs = 0

        override suspend fun detect(frame: LumaImage): Detection {
            runs++
            return answer.firstOrNull() ?: Detection.fullFrame(source = source)
        }

        override suspend fun detectAll(frame: LumaImage): List<Detection> {
            runs++
            return answer
        }
    }

    @Test
    fun a_known_answer_stands_in_for_the_one_page_detector() = runTest {
        val learned = Counting(DetectionSource.ML, listOf(Detection(page, 0.9f, DetectionSource.ML)), findsSeveral = false)
        val classic = Counting(
            DetectionSource.CLASSIC,
            listOf(Detection(page, 0.8f, DetectionSource.CLASSIC), Detection(page, 0.7f, DetectionSource.CLASSIC)),
            findsSeveral = true,
        )
        val registry = DetectorRegistry(listOf(learned, classic), preferMl = true)

        val known = registry.detect(frame)
        val all = registry.detectAll(frame, known = known)

        assertThat(learned.runs).isEqualTo(1)
        assertThat(all).hasSize(2)
    }

    @Test
    fun a_one_page_detector_after_a_page_was_found_is_skipped() = runTest {
        val classic = Counting(DetectionSource.CLASSIC, listOf(Detection(page, 0.8f, DetectionSource.CLASSIC)), findsSeveral = true)
        val learned = Counting(DetectionSource.ML, listOf(Detection(page, 0.9f, DetectionSource.ML)), findsSeveral = false)
        val registry = DetectorRegistry(listOf(learned, classic), preferMl = false)

        val all = registry.detectAll(frame)

        assertThat(learned.runs).isEqualTo(0)
        assertThat(all.single().source).isEqualTo(DetectionSource.CLASSIC)
    }
}
