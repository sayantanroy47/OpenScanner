// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.ml.onnx.OrtRuntime
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * The orientation model on pages turned every way (FR-EDT-003, M1 1.6-09), on the host with the shipped weights.
 *
 * The pages are 16 rendered text pages (`tools/train/detector/synth.py`, grey). Each is turned a quarter at a time by
 * the test's own rotation, so the right answer for every sample is known exactly. The gate is deliberately below the
 * 98 % the acceptance criterion asks for: these are rendered pages in one set of stroke fonts, and the criterion needs
 * photographed ones. What the test does guarantee is that the *mapping* is right - a page turned 90 degrees clockwise
 * is reported as 90, and `correction` undoes it - which a wrong class order or a wrong rotation direction would break
 * completely, not marginally.
 */
class MlOrientationClassifierTest {
    private val modelFile = File("src/main/assets/${MlOrientationClassifier.ASSET_PATH}")
    private val runtime = OrtRuntime(DeviceTier.T1_STANDARD)

    @After
    fun close() = runtime.close()

    private fun classifier() = MlOrientationClassifier(runtime, { modelFile.readBytes() })

    private fun pages(): List<LumaImage> = File("src/test/resources/orientation")
        .listFiles { f -> f.extension == "png" }!!
        .sortedBy { it.name }
        .map { file ->
            val image = ImageIO.read(file)
            LumaImage(
                image.width,
                image.height,
                ByteArray(image.width * image.height) {
                    image.raster.getSample(it % image.width, it / image.width, 0).toByte()
                },
            )
        }

    /** The page turned clockwise by [quarters] quarter turns. */
    private fun turned(page: LumaImage, quarters: Int): LumaImage {
        var current = page
        repeat(quarters) {
            val w = current.width
            val h = current.height
            val out = ByteArray(w * h)
            for (y in 0 until h) for (x in 0 until w) out[x * h + (h - 1 - y)] = current.luminance[y * w + x]
            current = LumaImage(h, w, out)
        }
        return current
    }

    @Test
    fun the_shipped_model_is_the_one_the_register_names() {
        MlOrientationClassifier.SPEC.verified(modelFile.readBytes())
    }

    @Test
    fun a_page_turned_each_way_is_reported_the_way_it_is_turned() {
        val classifier = classifier()
        var right = 0
        var total = 0
        val confusion = Array(4) { IntArray(4) }
        pages().forEach { page ->
            for (quarters in 0 until 4) {
                val verdict = classifier.classifyBlocking(turned(page, quarters))!!
                confusion[quarters][verdict.turnedClockwise / 90]++
                if (verdict.turnedClockwise == quarters * 90) right++
                total++
            }
        }
        File("build/eval").apply {
            mkdirs()
        }.resolve("orientation.txt").writeText(confusion.joinToString("\n") { it.joinToString(" ") })
        assertThat(total).isEqualTo(64)
        assertThat(right.toFloat() / total).isAtLeast(0.75f)
    }

    @Test
    fun the_correction_is_the_turn_that_undoes_the_page() {
        val classifier = classifier()
        val page = pages().first()
        // A page turned 90 clockwise needs 270 clockwise (= 90 counter-clockwise) to be upright again.
        val verdict = classifier.classifyBlocking(turned(page, 1))!!
        if (verdict.turnedClockwise == 90) assertThat(verdict.correction).isEqualTo(270)
        assertThat((verdict.turnedClockwise + verdict.correction) % 360).isEqualTo(0)
    }

    @Test
    fun the_closer_look_reads_the_three_by_three_lattice_inside_the_page() {
        // A page 512 wide when drawn: its crops start at the left, the middle and the right, and never leave it.
        assertThat(MlOrientationClassifier.closeOrigin(0, 512f)).isWithin(1e-3f).of(0f)
        assertThat(MlOrientationClassifier.closeOrigin(1, 512f)).isWithin(1e-3f).of(144f)
        assertThat(MlOrientationClassifier.closeOrigin(2, 512f)).isWithin(1e-3f).of(288f)
        // 724 tall: 4 % in from each end, less half a crop, inside the page.
        assertThat(MlOrientationClassifier.closeOrigin(0, 724f)).isWithin(1e-3f).of(0f)
        assertThat(MlOrientationClassifier.closeOrigin(2, 724f)).isWithin(1e-2f).of(500f)
    }

    @Test
    fun the_closer_look_sees_a_page_turned_upside_down_more_often_than_one_the_right_way_up() {
        val classifier = classifier()
        val upside = pages().count { classifier.confirmsHalfTurnBlocking(turned(it, 2)) }
        val upright = pages().count { classifier.confirmsHalfTurnBlocking(it) }
        assertThat(upside).isGreaterThan(upright)
    }

    @Test
    fun a_closer_look_that_cannot_run_refuses_the_turn() {
        val broken = MlOrientationClassifier(runtime, { ByteArray(64) })
        assertThat(broken.confirmsHalfTurnBlocking(pages().first())).isFalse()
    }

    @Test
    fun a_picture_too_small_to_read_is_not_classified() {
        assertThat(classifier().classifyBlocking(LumaImage(8, 8, ByteArray(64)))).isNull()
    }

    @Test
    fun a_corrupt_model_makes_the_classifier_unavailable_rather_than_wrong() {
        val reasons = mutableListOf<String>()
        val broken = MlOrientationClassifier(runtime, { ByteArray(64) }, onUnavailable = { reasons += it })
        assertThat(broken.classifyBlocking(pages().first())).isNull()
        assertThat(broken.isAvailable).isFalse()
        assertThat(reasons).hasSize(1)
    }
}
