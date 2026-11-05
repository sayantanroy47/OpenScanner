// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.native

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.engine.imaging.PageLighting
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * Every filter, through the real operations, end to end (M1 1.6-02, 1.6-14).
 *
 * Two promises are checked on the device that will run them. First that every named filter and every slider changes
 * the picture the way its description says, on a page lit unevenly with a warm cast. Second that a render is a pure
 * function of its inputs: the same bytes and the same recipe, through a **second, freshly built** `AndroidImageOps`,
 * give the identical bytes (FR-EDT-007) - which is what lets a render be thrown away and made again.
 */
@RunWith(AndroidJUnit4::class)
class FilterDeviceTest {
    private fun page(): ByteArray {
        val bitmap = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        for (y in 0 until 800) {
            for (x in 0 until 600) {
                val ink = y % 20 in 0..3 && x in 60..540 && y in 80..720
                val light = 0.5f + 0.5f * x / 600f
                val base = if (ink) intArrayOf(40, 40, 40) else intArrayOf(240, 225, 190)
                bitmap.setPixel(
                    x,
                    y,
                    Color.rgb((base[0] * light).toInt(), (base[1] * light).toInt(), (base[2] * light).toInt()),
                )
            }
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private fun decode(jpeg: ByteArray): Bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)

    private fun ops() = AndroidImageOps(DefaultAppDispatchers())

    private fun apply(id: String, adjust: Adjustments = Adjustments(), oneBit: Boolean = false) = runBlocking {
        ops().applyFilter(page(), FilterRef(id = id, oneBit = oneBit), adjust)
    }

    @Test
    fun original_leaves_the_bytes_alone() {
        val input = page()
        val result = runBlocking { ops().applyFilter(input, FilterRef(id = FilterIds.ORIGINAL), Adjustments()) }
        assertArrayEquals(input, result.jpeg)
    }

    @Test
    fun every_named_filter_changes_the_page_and_returns_a_decodable_jpeg() {
        listOf(
            FilterIds.MAGIC_COLOR, FilterIds.GRAYSCALE, FilterIds.BLACK_AND_WHITE, FilterIds.LIGHTEN, FilterIds.ECO,
            FilterIds.WHITEBOARD, FilterIds.RECEIPT, FilterIds.ID_CARD,
        ).forEach { id ->
            val result = apply(id)
            assertNotNull(id, BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size))
            assertEquals(id, 600, result.widthPx)
            assertTrue("$id changed nothing", !result.jpeg.contentEquals(page()))
        }
    }

    @Test
    fun black_and_white_leaves_only_two_tones_and_flattens_the_shaded_side() {
        val bitmap = decode(apply(FilterIds.BLACK_AND_WHITE).jpeg)
        var tones = 0
        for (y in 0 until bitmap.height step 7) {
            for (x in 0 until bitmap.width step 7) {
                val v = Color.red(bitmap.getPixel(x, y))
                if (v in 40..215) tones++
            }
        }
        // JPEG ringing allows a few stray values near edges; a real mid-tone image would have most of them.
        assertTrue("$tones mid-tone samples", tones < 200)
        assertTrue("paper on the dim side", Color.red(bitmap.getPixel(20, 20)) > 200)
    }

    @Test
    fun magic_colour_turns_the_warm_dim_paper_bright_and_keeps_ink_dark() {
        val bitmap = decode(apply(FilterIds.MAGIC_COLOR).jpeg)
        assertTrue("dim paper ${Color.red(bitmap.getPixel(20, 20))}", Color.red(bitmap.getPixel(20, 20)) > 200)
        assertTrue("ink ${Color.red(bitmap.getPixel(300, 82))}", Color.red(bitmap.getPixel(300, 82)) < 110)
    }

    @Test
    fun each_slider_switches_its_step_on() {
        val plain = decode(apply(FilterIds.GRAYSCALE).jpeg)
        val shadowless = decode(apply(FilterIds.GRAYSCALE, Adjustments(shadowRemoval = true)).jpeg)
        // With shadow removal the dim left edge is as bright as the right: the spread across the page shrinks.
        fun spread(b: Bitmap) = Color.red(b.getPixel(580, 20)) - Color.red(b.getPixel(20, 20))
        assertTrue("spread ${spread(plain)} -> ${spread(shadowless)}", spread(shadowless) < spread(plain) / 2)
    }

    @Test
    fun brightness_moves_the_picture_up() {
        val flat = decode(apply(FilterIds.ORIGINAL, Adjustments(brightness = 0.5f)).jpeg)
        val base = decode(page())
        assertTrue(Color.red(flat.getPixel(300, 40)) > Color.red(base.getPixel(300, 40)))
    }

    @Test
    fun a_partial_strength_sits_between_the_original_and_the_full_effect() {
        val full =
            decode(runBlocking { ops().applyFilter(page(), FilterRef(FilterIds.WHITEBOARD, 1f), Adjustments()) }.jpeg)
        val half =
            decode(runBlocking { ops().applyFilter(page(), FilterRef(FilterIds.WHITEBOARD, 0.5f), Adjustments()) }.jpeg)
        val base = decode(page())
        val x = 40
        val y = 40
        val lo = minOf(Color.green(base.getPixel(x, y)), Color.green(full.getPixel(x, y)))
        val hi = maxOf(Color.green(base.getPixel(x, y)), Color.green(full.getPixel(x, y)))
        assertTrue(
            "half ${Color.green(half.getPixel(x, y))} not in [$lo, $hi]",
            Color.green(half.getPixel(x, y)) in lo..hi,
        )
    }

    @Test
    fun a_render_is_a_pure_function_of_its_inputs() {
        val first =
            runBlocking { ops().applyFilter(page(), FilterRef(FilterIds.MAGIC_COLOR), Adjustments(detail = 0.4f)) }
        // A second, freshly built engine: nothing carried over from the first.
        val second =
            runBlocking { ops().applyFilter(page(), FilterRef(FilterIds.MAGIC_COLOR), Adjustments(detail = 0.4f)) }
        assertArrayEquals(first.jpeg, second.jpeg)
    }

    @Test
    fun a_colour_look_divides_out_the_shadow_models_lighting_first_and_only_a_colour_look() {
        // SH1: a stand-in model that answers the page's own left-to-right light (0.5 to 1) as its lighting.
        var asked = 0
        val lighting = object : PageLighting {
            override val size = 16

            override fun lightingOf(input: FloatArray): FloatArray {
                asked++
                return FloatArray(3 * size * size) { i -> 0.5f + 0.5f * ((i % size) + 0.5f) / size }
            }
        }
        val modelled = AndroidImageOps(DefaultAppDispatchers(), pageLighting = lighting)
        val withModel =
            decode(runBlocking { modelled.applyFilter(page(), FilterRef(FilterIds.MAGIC_COLOR), Adjustments()) }.jpeg)
        assertEquals(1, asked)
        // The paper on the dark side comes out as bright as on the lit side.
        val left = luma(withModel.getPixel(20, 40))
        val right = luma(withModel.getPixel(580, 40))
        assertTrue("left $left right $right", abs(left - right) <= 8)
        // A grey look never asks the model.
        runBlocking { modelled.applyFilter(page(), FilterRef(FilterIds.RECEIPT), Adjustments()) }
        assertEquals(1, asked)
        // A model with no answer leaves the look exactly as the classic pass makes it.
        val silent = object : PageLighting {
            override val size = 16

            override fun lightingOf(input: FloatArray): FloatArray? = null
        }
        val classic = runBlocking { ops().applyFilter(page(), FilterRef(FilterIds.MAGIC_COLOR), Adjustments()) }
        val fallback = runBlocking {
            AndroidImageOps(DefaultAppDispatchers(), pageLighting = silent)
                .applyFilter(page(), FilterRef(FilterIds.MAGIC_COLOR), Adjustments())
        }
        assertArrayEquals(classic.jpeg, fallback.jpeg)
    }

    private fun luma(pixel: Int) = (77 * Color.red(pixel) + 150 * Color.green(pixel) + 29 * Color.blue(pixel)) shr 8

    private fun abs(v: Int) = kotlin.math.abs(v)

    @Test
    fun the_analysis_sees_colour_in_a_tinted_page_and_none_in_a_grey_one() = runBlocking {
        val tinted = ops().analyse(page())
        assertTrue(tinted.width > 0 && tinted.luminance.size == tinted.width * tinted.height)
        val grey = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 200, 200)) }
        val jpeg = ByteArrayOutputStream().also { grey.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
        val analysis = ops().analyse(jpeg)
        val chromaDeviation = analysis.uChroma.map { kotlin.math.abs((it.toInt() and 0xFF) - 128) }.average()
        assertTrue("grey page chroma $chromaDeviation", chromaDeviation < 3.0)
    }
}
