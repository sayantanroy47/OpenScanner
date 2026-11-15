// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import app.openscanner.core.common.DeviceTier
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The page-mask still judge against the shipped files, on the host (S4-005).
 *
 * The fixtures are D2's six device photographs and four held-out ones, at the 640-pixel grey size the still chain hands the
 * detector. Each row carries what the Python reference (`tools/train/page_mask/judge_ref.py`, the same shrink, the same models)
 * gave: the mask model's presence, the outline read off its mask, its corner head, page_corners_v3's outline, how well each covers
 * the mask, and which one won. The Kotlin is held to those numbers.
 */
class MlPageMaskTest {
    private val maskFile = File("src/main/assets/${PageMaskModel.ASSET_PATH}")
    private val cornerFile = File("src/main/assets/${PageCornerModel.ASSET_PATH}")
    private val runtime = OrtRuntime(DeviceTier.T1_STANDARD)

    @After
    fun close() = runtime.close()

    private class Fixture(
        val frame: LumaImage,
        val presence: Float,
        val fit: Quad?,
        val head: Quad?,
        val regressor: Quad?,
        val covers: List<Double?>,
        val pick: String,
    )

    private fun quad(cells: List<String>, from: Int): Quad? {
        if (cells[from].isEmpty()) return null
        return Quad(
            Point(cells[from].toFloat(), cells[from + 1].toFloat()),
            Point(cells[from + 2].toFloat(), cells[from + 3].toFloat()),
            Point(cells[from + 4].toFloat(), cells[from + 5].toFloat()),
            Point(cells[from + 6].toFloat(), cells[from + 7].toFloat()),
        )
    }

    private fun fixtures(): List<Fixture> {
        val dir = File("src/test/resources/page_mask")
        return File(dir, "labels.csv").readLines().filter { !it.startsWith("#") }.drop(1).filter { it.isNotBlank() }.map { line ->
            val cells = line.split(',')
            val image = ImageIO.read(File(dir, cells[0]))
            val pixels = ByteArray(image.width * image.height)
            for (y in 0 until image.height) {
                for (x in 0 until image.width) pixels[y * image.width + x] = image.raster.getSample(x, y, 0).toByte()
            }
            Fixture(
                frame = LumaImage(image.width, image.height, pixels),
                presence = cells[1].toFloat(),
                fit = quad(cells, 2),
                head = quad(cells, 10),
                regressor = quad(cells, 18),
                covers = (26..28).map { cells[it].takeIf(String::isNotEmpty)?.toDouble() },
                pick = cells[29],
            )
        }
    }

    private fun mask() = MlPageMask(runtime, { maskFile.readBytes() })

    private fun detector(pages: MlPageMask?) = MlDocumentDetector(runtime, { cornerFile.readBytes() }, stillPages = pages)

    /** [this] outline with each corner held inside the picture, as the judge holds its fit ([MlStillJudge]). */
    private fun Quad.clippedToPicture(): Quad {
        fun Point.inside() = Point(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        return Quad(points[0].inside(), points[1].inside(), points[2].inside(), points[3].inside())
    }

    /** The largest corner distance between [a] and [b], as a share of the picture. */
    private fun apart(a: Quad, b: Quad): Float = a.points.zip(b.points).maxOf { (p, q) -> hypot(p.x - q.x, p.y - q.y) }

    @Test
    fun the_shipped_file_is_the_one_measured() {
        PageMaskModel.SPEC.verified(maskFile.readBytes())
        assertThat(maskFile.length()).isLessThan(4_000_000L)
    }

    @Test
    fun the_mask_and_its_outline_are_the_python_ones() {
        val model = mask()
        fixtures().forEach { f ->
            val answer = model.run(f.frame)!!
            assertThat(abs(answer.presence - f.presence)).isLessThan(1e-3f)
            if (f.presence >= 0.35f) assertThat(apart(answer.head, f.head!!)).isLessThan(1e-3f)
            // The golden fit is the judge's, which clips its outline to the picture (judge_ref.py, np.clip) before it keeps it; MaskQuad.quad
            // is maskquad.py's outline, which does not clip. A corner the mask puts past the edge is 0 or 1 in the golden, not past it.
            val fitted = MaskQuad.quad(answer.logits, MlPageMask.MASK, f.frame.width, f.frame.height)?.clippedToPicture()
            if (f.fit != null) assertThat(apart(fitted!!, f.fit)).isLessThan(2e-3f)
        }
    }

    @Test
    fun each_outline_covers_the_mask_as_in_python_and_the_same_one_wins() {
        val model = mask()
        val corners = detector(null)
        fixtures().forEach { f ->
            val answer = model.run(f.frame)!!
            val regressor = corners.detectBlocking(f.frame)
            if (f.regressor != null) assertThat(apart(regressor.quad, f.regressor)).isLessThan(1e-3f)
            val p = MaskQuad.probabilities(answer.logits, MlPageMask.MASK)
            listOf(f.fit, f.head, f.regressor).zip(f.covers).forEach { (q, cover) ->
                if (q != null && cover != null) assertThat(abs(MaskQuad.cover(p, MlPageMask.MASK, q) - cover)).isLessThan(1e-4)
            }
            // The winner must match wherever the reference's margin is wider than the two runtimes can disagree by.
            val known = f.covers.filterNotNull().sortedDescending()
            val judged = MlStillJudge.pick(answer, regressor, f.frame.width, f.frame.height)
            if (known.size < 2 || known[0] - known[1] > 2e-3) {
                val expected = when (f.pick) {
                    "fit" -> MlStillJudge.Pick.MASK
                    "head" -> MlStillJudge.Pick.HEAD
                    "reg" -> MlStillJudge.Pick.REGRESSOR
                    else -> MlStillJudge.Pick.NONE
                }
                assertThat(judged.pick).isEqualTo(expected)
            }
            assertThat(judged.detection.isUsable).isEqualTo(f.pick.isNotEmpty())
        }
    }

    @Test
    fun a_still_is_judged_but_without_the_mask_model_it_is_found_as_before() = kotlinx.coroutines.test.runTest {
        val f = fixtures()[5] // D2's (812), the leaflet on green cloth: the mask's outline beats the corner detector's
        val plain = detector(null).detectStill(f.frame)
        assertThat(plain.quad).isEqualTo(detector(null).detectBlocking(f.frame).quad)
        val judged = detector(mask()).detectStill(f.frame)
        assertThat(judged.isUsable).isTrue()
        assertThat(apart(judged.quad, f.fit!!)).isLessThan(2e-3f)
        // A mask file that fails its hash turns the judge off, and the still is found by the corner detector alone.
        var reason: String? = null
        val broken = MlPageMask(runtime, { maskFile.readBytes() }, ModelSpec("page_mask_v2", "0".repeat(64))) { reason = it }
        assertThat(detector(broken).detectStill(f.frame).quad).isEqualTo(plain.quad)
        assertThat(broken.isAvailable).isFalse()
        assertThat(reason).isNotNull()
    }

    @Test
    fun the_judges_spread_is_how_far_the_other_outlines_are_from_the_one_it_picked() {
        val model = mask()
        val corners = detector(null)
        fixtures().forEach { f ->
            val answer = model.run(f.frame)!!
            val regressor = corners.detectBlocking(f.frame)
            val judged = MlStillJudge.pick(answer, regressor, f.frame.width, f.frame.height)
            if (!judged.detection.isUsable) return@forEach
            val fitted = MaskQuad.quad(answer.logits, MlPageMask.MASK, f.frame.width, f.frame.height)?.clippedToPicture()
            val others = listOfNotNull(
                fitted.takeIf { answer.presence >= 0.35f && judged.pick != MlStillJudge.Pick.MASK },
                answer.head.takeIf { answer.presence >= 0.35f && judged.pick != MlStillJudge.Pick.HEAD },
                regressor.quad.takeIf { regressor.isUsable && judged.pick != MlStillJudge.Pick.REGRESSOR },
            ).filter { MlDocumentDetector.isConvex(it) && MlDocumentDetector.area(it) >= 0.02f }
            val expected = others.maxOfOrNull { apart(judged.detection.quad, it) } ?: 0f
            assertThat(judged.spread).isWithin(1e-5f).of(expected)
        }
    }

    @Test
    fun the_still_detector_tells_the_spread_of_the_outline_it_answered_and_of_no_other() = kotlinx.coroutines.test.runTest {
        val f = fixtures()[5]
        val ml = detector(mask())
        val found = ml.detectStill(f.frame)
        assertThat(ml.stillSpread(found.quad)).isNotNull()
        assertThat(ml.stillSpread(Quad.FULL)).isNull()
    }
}

