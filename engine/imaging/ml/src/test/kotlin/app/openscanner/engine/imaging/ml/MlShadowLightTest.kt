// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import app.openscanner.core.common.DeviceTier
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ml.onnx.OrtRuntime
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * The shadow model against the shipped file, on the host (SH1, S6-D01).
 *
 * The fixtures are three 384-pixel model inputs drawn by `tools/train/shadow_light/make_fixtures.py` (no photographs): text under
 * a hand-shaped shadow, text across a book gutter, and a dark printed coupon under even light. Each row of `lighting.csv` is what
 * the Python reference got from the same file: the lighting averaged over an 8 x 8 grid. The Kotlin is held to those numbers,
 * and to the guard that leaves a page with no shadow to the classic pass.
 */
class MlShadowLightTest {
    private val modelFile = File("src/main/assets/${ShadowLightModel.ASSET_PATH}")
    private val dir = File("src/test/resources/shadow_light")
    private val runtime = OrtRuntime(DeviceTier.T1_STANDARD)

    @After
    fun close() = runtime.close()

    private fun model() = MlShadowLight({ runtime }, { modelFile.readBytes() })

    /** The PNG as the model's input: R, G, B planes of value / 255. */
    private fun input(name: String): FloatArray {
        val image = ImageIO.read(File(dir, "$name.png"))
        val size = MlShadowLight.SIZE
        assertThat(image.width).isEqualTo(size)
        assertThat(image.height).isEqualTo(size)
        val planes = FloatArray(3 * size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                val rgb = image.getRGB(x, y)
                val at = y * size + x
                planes[at] = ((rgb shr 16) and 0xFF) / 255f
                planes[size * size + at] = ((rgb shr 8) and 0xFF) / 255f
                planes[2 * size * size + at] = (rgb and 0xFF) / 255f
            }
        }
        return planes
    }

    /** The mean of [lighting] over an 8 x 8 grid of 48-pixel cells, channel-major, as the reference wrote it. */
    private fun grid(lighting: FloatArray): DoubleArray {
        val size = MlShadowLight.SIZE
        val cell = size / GRID
        val out = DoubleArray(3 * GRID * GRID)
        for (c in 0 until 3) {
            for (gy in 0 until GRID) {
                for (gx in 0 until GRID) {
                    var sum = 0.0
                    for (y in gy * cell until (gy + 1) * cell) {
                        for (x in gx * cell until (gx + 1) * cell) sum += lighting[c * size * size + y * size + x]
                    }
                    out[c * GRID * GRID + gy * GRID + gx] = sum / (cell * cell)
                }
            }
        }
        return out
    }

    private fun reference(): Map<String, DoubleArray> =
        File(dir, "lighting.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.associate { line ->
            val cells = line.split(',')
            cells[0] to cells.drop(1).map(String::toDouble).toDoubleArray()
        }

    @Test
    fun the_shipped_file_is_the_one_measured() {
        ShadowLightModel.SPEC.verified(modelFile.readBytes())
        assertThat(modelFile.length()).isLessThan(3_000_000L)
    }

    @Test
    fun the_lighting_is_the_python_one() {
        val model = model()
        reference().forEach { (name, expected) ->
            val lighting = model.rawLighting(input(name))!!
            assertThat(lighting.size).isEqualTo(3 * MlShadowLight.SIZE * MlShadowLight.SIZE)
            grid(lighting).forEachIndexed { i, v -> assertThat(abs(v - expected[i])).isLessThan(2e-3) }
        }
    }

    @Test
    fun a_hand_and_a_gutter_are_shadows_and_a_dark_coupon_is_not() {
        val model = model()
        // The hand's palm sits left of the middle; the right of the page is fully lit.
        val hand = grid(model.rawLighting(input("hand"))!!)
        assertThat(hand[4 * GRID + 1]).isLessThan(0.6)
        assertThat(hand[4 * GRID + 7]).isGreaterThan(0.9)
        assertThat(model.lightingOf(input("hand"))).isNotNull()
        assertThat(model.lightingOf(input("gutter"))).isNotNull()
        // A dark printed coupon under even light: the model answers it as lit, so the colour look keeps today's classic pass.
        val coupon = model.rawLighting(input("dark_coupon"))!!
        assertThat(MlShadowLight.lowLight(coupon)).isAtLeast(MlShadowLight.NO_SHADOW_FLOOR)
        assertThat(model.lightingOf(input("dark_coupon"))).isNull()
    }

    @Test
    fun the_same_picture_gets_the_same_answer_and_a_copy_of_it() {
        val model = model()
        val first = model.lightingOf(input("hand"))!!
        first[0] = -1f
        val second = model.lightingOf(input("hand"))!!
        assertThat(second[0]).isGreaterThan(0f)
        assertThat(model.lightingOf(input("hand"))!!.contentEquals(second)).isTrue()
    }

    @Test
    fun a_file_that_fails_its_hash_turns_the_model_off_and_the_classic_pass_stays() {
        var reason: String? = null
        val wrongHash = ModelSpec("shadow_light_v1", "0".repeat(64))
        val broken = MlShadowLight({ runtime }, { modelFile.readBytes() }, wrongHash) { reason = it }
        assertThat(broken.lightingOf(input("hand"))).isNull()
        assertThat(broken.isAvailable).isFalse()
        assertThat(reason).isNotNull()
        // A wrongly sized input is not run at all.
        assertThat(model().lightingOf(FloatArray(12))).isNull()
    }

    @Test
    fun the_low_light_is_the_value_below_which_the_darkest_two_percent_lies() {
        val plane = 100
        val lighting = FloatArray(3 * plane) { i -> (i % plane + 1) / 100f }
        // Sorted luminance 0.01..1.00; index floor(0.02 * 99) = 1 holds 0.02.
        assertThat(MlShadowLight.lowLight(lighting)).isWithin(1e-6f).of(0.02f)
        assertThat(MlShadowLight.hasShadow(lighting)).isTrue()
        assertThat(MlShadowLight.hasShadow(FloatArray(3 * plane) { 0.9f })).isFalse()
    }

    private companion object {
        const val GRID = 8
    }
}
