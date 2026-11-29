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
 * The second-stage corner model against the shipped file, on the host (A2-D02, S1).
 *
 * The fixtures are photographs the model never trained on (SmartDoc's *005 documents and the Mendeley hold-out, see
 * `tools/train/corner_refiner/cnn_data.py`), shrunk to the 640-pixel still the camera hands the model. Each row carries the detector's
 * corners and the corners the Python reference (`tools/train/corner_refiner/cnnref.py`, `refine_k`) gave for them, so the Kotlin patch
 * reading is held to the measured pipeline, not only to "better than before".
 */
class MlCornerRefinerTest {
    private val modelFile = File("src/main/assets/${CornerRefinerModel.ASSET_PATH}")
    private val runtime = OrtRuntime(DeviceTier.T1_STANDARD)

    @After
    fun close() = runtime.close()

    private class Fixture(val frame: LumaImage, val input: Quad, val python: Quad, val truth: Quad)

    private fun quad(cells: List<String>, from: Int) = Quad(
        Point(cells[from].toFloat(), cells[from + 1].toFloat()),
        Point(cells[from + 2].toFloat(), cells[from + 3].toFloat()),
        Point(cells[from + 4].toFloat(), cells[from + 5].toFloat()),
        Point(cells[from + 6].toFloat(), cells[from + 7].toFloat()),
    )

    private fun fixtures(): List<Fixture> {
        val dir = File("src/test/resources/corner_refiner")
        return File(dir, "labels.csv").readLines().filter { !it.startsWith("#") }.drop(1).map { line ->
            val cells = line.split(',')
            val image = ImageIO.read(File(dir, cells[0]))
            val pixels = ByteArray(image.width * image.height)
            for (y in 0 until image.height) {
                for (x in 0 until image.width) pixels[y * image.width + x] = image.raster.getSample(x, y, 0).toByte()
            }
            Fixture(LumaImage(image.width, image.height, pixels), quad(cells, 1), quad(cells, 9), quad(cells, 17))
        }
    }

    private fun refiner() = MlCornerRefiner(runtime, { modelFile.readBytes() })

    /** The largest corner distance between [a] and [b], in pixels of [frame]. */
    private fun worst(a: Quad, b: Quad, frame: LumaImage): Float = a.points.zip(b.points).maxOf { (p, q) ->
        hypot((p.x - q.x) * frame.width, (p.y - q.y) * frame.height)
    }

    @Test
    fun the_shipped_file_is_the_one_measured() {
        // Throws ModelIntegrityException when the asset and the recorded hash disagree.
        CornerRefinerModel.SPEC.verified(modelFile.readBytes())
        assertThat(modelFile.length()).isLessThan(1_000_000L)
    }

    @Test
    fun the_kotlin_answer_is_the_python_answer() {
        val refiner = refiner()
        fixtures().forEach { f ->
            val out = refiner.refine(f.frame, f.input)!!
            assertThat(worst(out, f.python, f.frame)).isLessThan(0.05f)
        }
    }

    @Test
    fun every_held_out_page_comes_closer_to_its_real_corners() {
        val refiner = refiner()
        fixtures().forEach { f ->
            val before = worst(f.input, f.truth, f.frame)
            val after = worst(refiner.refine(f.frame, f.input)!!, f.truth, f.frame)
            assertThat(after).isLessThan(before)
            assertThat(after).isLessThan(4f)
        }
    }

    @Test
    fun a_patch_is_read_mirrored_so_every_corner_looks_like_a_top_left_one() {
        // A picture brighter to the right and down: the top-right patch, mirrored across, must grow brighter to the left.
        val w = 200
        val h = 150
        val frame = LumaImage(w, h, ByteArray(w * h) { i -> ((i % w) + (i / w) / 2).coerceAtMost(255).toByte() })
        val buffer = java.nio.FloatBuffer.allocate(MlCornerRefiner.CORNERS * MlCornerRefiner.PATCH * MlCornerRefiner.PATCH)
        // The corners in the mirrored picture: top-right at x = 150 is at w - 150 = 50 once mirrored.
        MlCornerRefiner.fill(frame, floatArrayOf(50f, 50f, 50f, 50f, 50f, 50f, 50f, 50f), buffer)
        val p = MlCornerRefiner.PATCH
        val topLeftRow = (0 until p).map { buffer.get(64 * p + it) }
        val topRightRow = (0 until p).map { buffer.get(p * p + 64 * p + it) }
        assertThat(topLeftRow.last()).isGreaterThan(topLeftRow.first())
        assertThat(topRightRow.last()).isLessThan(topRightRow.first())
        // Mirroring is exact on the pixel grid: patch column k of the top-right corner reads column (w - 1) - (k + 50 - 64).
        val k = 10
        assertThat(abs(topRightRow[k] - (MlCornerRefiner.bilinear(frame, (w - 1) - (k + 50f - 64f), 50f) / 255f - 0.5f) / 0.5f))
            .isLessThan(1e-5f)
    }

    @Test
    fun a_file_that_fails_its_hash_turns_the_refiner_off() {
        var reason: String? = null
        val broken = MlCornerRefiner(runtime, { modelFile.readBytes() }, ModelSpec("corner_refiner_v1", "0".repeat(64))) {
            reason = it
        }
        val f = fixtures().first()
        assertThat(broken.refine(f.frame, f.input)).isNull()
        assertThat(broken.isAvailable).isFalse()
        assertThat(reason).isNotNull()
    }
}
