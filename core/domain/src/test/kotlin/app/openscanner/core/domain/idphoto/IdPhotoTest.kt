// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.presets.IdPhotoPreset
import app.openscanner.core.presets.IdPhotoPresets
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * Identity photographs (M1 1.20-02, FR-EDT-020): every preset's output conforms, the background is replaced on a plain wall and
 * refused on a busy one, the print sheet fits the copies it says, and the file fits the kilobytes.
 *
 * The portraits are drawn here (an oval head, hair and shoulders on a wall); they show the arithmetic and the algorithms, not
 * how a real face against a real wall fares.
 */
class IdPhotoTest {
    private val presets = IdPhotoPresets.all

    /** A drawn head-and-shoulders portrait on a wall that shades a little from side to side. */
    private fun portrait(
        wall: (Int, Int) -> IntArray = { x, _ -> intArrayOf(196 + x / 80, 202 + x / 80, 214) },
    ): PixelImage {
        val image = PixelImage.filled(800, 1000, 0, 0, 0)
        val noise = Random(3)
        fun inside(x: Int, y: Int, cx: Int, cy: Int, rx: Int, ry: Int): Boolean {
            val dx = (x - cx).toDouble() / rx
            val dy = (y - cy).toDouble() / ry
            return dx * dx + dy * dy <= 1.0
        }
        for (y in 0 until 1000) {
            for (x in 0 until 800) {
                val n = noise.nextInt(-3, 4)
                val colour = when {
                    inside(x, y, 400, 330, 140, 180) -> intArrayOf(224, 172, 140)
                    inside(x, y, 400, 215, 150, 120) -> intArrayOf(45, 35, 30)
                    inside(x, y, 400, 1010, 340, 260) -> intArrayOf(40, 60, 110)
                    else -> wall(x, y)
                }
                image.set(
                    x,
                    y,
                    (colour[0] + n).coerceIn(0, 255),
                    (colour[1] + n).coerceIn(0, 255),
                    (colour[2] + n).coerceIn(0, 255),
                )
            }
        }
        return image
    }

    // ---- presets -----------------------------------------------------------------------------------------------------

    @Test
    fun the_shipped_pack_is_read_and_every_preset_is_internally_consistent() {
        assertThat(presets).isNotEmpty()
        assertThat(presets.map { it.id }.toSet()).hasSize(presets.size)
        for (preset in presets) {
            val (w, h) = preset.pixelsFromMillimetres()
            assertThat(abs(w - preset.widthPx)).isAtMost(1)
            assertThat(abs(h - preset.heightPx)).isAtMost(1)
            assertThat(preset.headMinPercent).isLessThan(preset.headMaxPercent)
            assertThat(preset.headMinPercent).isAtLeast(30)
            assertThat(preset.headMaxPercent).isAtMost(90)
            assertThat(preset.background).matches("#[0-9A-Fa-f]{6}")
            assertThat(preset.country).matches("([A-Z]{2})?")
            assertThat(preset.maxKb == 0 || preset.maxKb > preset.minKb).isTrue()
        }
    }

    @Test
    fun a_pack_that_is_newer_than_this_build_or_damaged_is_not_read() {
        assertThat(IdPhotoPresets.parse("""{"version": 2, "presets": []}""")).isEmpty()
        assertThat(IdPhotoPresets.parse("not json")).isEmpty()
        assertThat(
            IdPhotoPresets.parse(
                """{"version": 1, "presets": [{"id": "x", "widthMm": 1, "heightMm": 1, "widthPx": 0, "heightPx": 0,""" +
                    """ "headMinPercent": 10, "headMaxPercent": 20}]}""",
            ),
        ).isEmpty()
    }

    @Test
    fun the_guide_of_every_preset_puts_the_head_inside_what_the_preset_allows() {
        for (preset in presets) {
            val guide = IdPhotoGeometry.guide(preset)
            assertThat(IdPhotoGeometry.conforms(preset, guide.headShare)).isTrue()
            assertThat(guide.crown).isGreaterThan(0.02f)
            assertThat(guide.chin).isLessThan(0.98f)
            assertThat(guide.eyeLine).isGreaterThan(guide.crown)
            assertThat(guide.eyeLine).isLessThan(guide.chin)
        }
    }

    @Test
    fun a_crop_made_from_a_found_head_puts_the_crown_and_chin_on_the_guide() {
        val preset = IdPhotoPresets.byId("uk_passport")!!
        val crop = IdPhotoGeometry.cropFromHead(preset, crownY = 150f, chinY = 520f, centreX = 400f)!!
        val guide = IdPhotoGeometry.guide(preset)

        assertThat((150f - crop.top) / crop.height).isWithin(1e-4f).of(guide.crown)
        assertThat((520f - crop.top) / crop.height).isWithin(1e-4f).of(guide.chin)
        assertThat(crop.width / crop.height).isWithin(1e-3f).of(preset.aspect)
        assertThat(crop.left + crop.width / 2f).isWithin(1e-3f).of(400f)
        assertThat(IdPhotoGeometry.cropFromHead(preset, 500f, 100f, 400f)).isNull()
    }

    @Test
    fun the_frame_a_person_sets_keeps_the_preset_shape_at_any_zoom() {
        val preset = IdPhotoPresets.byId("canada_passport")!!
        for (zoom in listOf(0.7f, 1f, 2.5f, 8f)) {
            val crop = IdPhotoGeometry.cropFor(800, 1000, preset, zoom, 0.5f, 0.4f)
            assertThat(crop.width / crop.height).isWithin(1e-3f).of(preset.aspect)
        }
        val whole = IdPhotoGeometry.cropFor(800, 1000, preset, 1f, 0.5f, 0.5f)
        assertThat(whole.width).isAtMost(800f)
        assertThat(whole.height).isAtMost(1000f)
        val doubled = IdPhotoGeometry.cropFor(800, 1000, preset, 2f, 0.5f, 0.5f)
        assertThat(doubled.height).isWithin(1e-2f).of(whole.height / 2f)
    }

    // ---- rendering ---------------------------------------------------------------------------------------------------

    @Test
    fun every_preset_renders_at_exactly_its_size_with_its_own_background() {
        val source = portrait()
        for (preset in presets) {
            val crop = IdPhotoGeometry.cropFromHead(preset, crownY = 150f, chinY = 520f, centreX = 400f)!!

            val result = IdPhotoRenderer.render(source, crop, preset, BackgroundChoice.Colour(preset.backgroundRgb))

            assertThat(result.image.width).isEqualTo(preset.widthPx)
            assertThat(result.image.height).isEqualTo(preset.heightPx)
            assertThat(result.backgroundReplaced).isTrue()
            val want = preset.backgroundRgb
            for ((x, y) in listOf(
                2 to 2, preset.widthPx - 3 to 2, 2 to preset.heightPx / 3,
                preset.widthPx - 3 to preset.heightPx / 3,
            )) {
                assertThat(abs(result.image.red(x, y) - ((want shr 16) and 0xFF))).isAtMost(2)
                assertThat(abs(result.image.green(x, y) - ((want shr 8) and 0xFF))).isAtMost(2)
                assertThat(abs(result.image.blue(x, y) - (want and 0xFF))).isAtMost(2)
            }
            // The face is where the guide put it, and is still skin.
            val guide = IdPhotoGeometry.guide(preset)
            val faceY = ((guide.crown + guide.chin) / 2f * preset.heightPx).toInt()
            assertThat(result.image.red(preset.widthPx / 2, faceY)).isAtLeast(200)
        }
    }

    @Test
    fun a_different_colour_goes_behind_the_head_and_the_head_is_not_changed() {
        val source = portrait()
        val preset = IdPhotoPresets.byId("us_passport_visa")!!
        val crop = IdPhotoGeometry.cropFromHead(preset, 150f, 520f, 400f)!!
        val kept = IdPhotoRenderer.render(source, crop, preset, BackgroundChoice.Keep)

        val blue = IdPhotoRenderer.render(source, crop, preset, BackgroundChoice.Colour(0x87CEFA))

        assertThat(kept.backgroundReplaced).isFalse()
        assertThat(blue.image.red(5, 5)).isEqualTo(0x87)
        assertThat(blue.image.blue(preset.widthPx - 6, 50)).isEqualTo(0xFA)
        // The middle of the face is untouched.
        val faceX = preset.widthPx / 2
        val faceY = (IdPhotoGeometry.guide(preset).let { (it.crown + it.chin) / 2f } * preset.heightPx).toInt()
        assertThat(blue.image.red(faceX, faceY)).isEqualTo(kept.image.red(faceX, faceY))
        assertThat(blue.image.green(faceX, faceY)).isEqualTo(kept.image.green(faceX, faceY))
    }

    @Test
    fun the_frame_preview_shows_the_chosen_background_and_is_no_larger_than_its_edge() {
        // The frame drew the photograph as it was taken, so the person could not see the background before Make (R11b-007).
        val source = portrait()

        val preview = IdPhotoRenderer.preview(source, BackgroundChoice.Colour(0x87CEFA), previewEdge = 500)

        assertThat(preview.height).isEqualTo(500)
        assertThat(preview.width).isEqualTo(400)
        assertThat(preview.red(2, 2)).isEqualTo(0x87)
        assertThat(preview.blue(2, 2)).isEqualTo(0xFA)
    }

    @Test
    fun the_frame_preview_of_keep_is_the_picture_as_taken() {
        val source = portrait()

        val kept = IdPhotoRenderer.preview(source, BackgroundChoice.Keep)

        assertThat(kept).isSameInstanceAs(source)
    }

    @Test
    fun the_subject_is_found_to_within_a_few_pixels_on_a_shaded_wall() {
        val source = portrait()
        val result = BackgroundReplacer.replace(source, 0xFFFFFF) as BackgroundReplacer.Result.Replaced

        var disagree = 0
        var subject = 0
        for (y in 0 until 1000 step 2) {
            for (x in 0 until 800 step 2) {
                val dx = (x - 400).toDouble() / 140
                val dy = (y - 330).toDouble() / 180
                val face = dx * dx + dy * dy <= 1.0
                val changed =
                    result.image.red(x, y) > 235 && result.image.green(x, y) > 235 && result.image.blue(x, y) > 235
                if (face) subject++
                if (face && changed) disagree++
            }
        }
        assertThat(disagree.toFloat() / subject).isLessThan(0.01f)
        // The wall away from the subject became white.
        assertThat(result.image.red(20, 500)).isAtLeast(250)
        assertThat(result.backgroundShare).isGreaterThan(0.3f)
    }

    @Test
    fun the_wall_colour_is_the_median_of_the_margins_to_the_level() {
        val image = PixelImage.filled(200, 250, 200, 210, 220)
        for (y in 100 until 250) for (x in 60 until 140) image.set(x, y, 40, 60, 110)
        // A wall with a darker and a lighter half: the median is the level where half the samples are reached.
        val halves = PixelImage.filled(200, 250, 100, 100, 100)
        for (y in 0 until 250) for (x in 100 until 200) halves.set(x, y, 120, 120, 120)

        assertThat(BackgroundReplacer.wallColour(image, 8)!!.toList()).containsExactly(200, 210, 220).inOrder()
        assertThat(BackgroundReplacer.wallColour(halves, 8)!!.toList()).containsExactly(100, 100, 100).inOrder()
    }

    @Test
    fun a_busy_background_is_refused_and_a_picture_with_no_wall_left_is_refused() {
        val noise = Random(8)
        val busy = portrait { _, _ -> intArrayOf(noise.nextInt(0, 255), noise.nextInt(0, 255), noise.nextInt(0, 255)) }
        val refused = BackgroundReplacer.replace(busy, 0xFFFFFF)
        assertThat((refused as BackgroundReplacer.Result.Refused).reason)
            .isEqualTo(BackgroundReplacer.Failure.NO_PLAIN_BACKGROUND)

        // A person who fills the whole frame: the "wall" is the person, and nothing is left to keep.
        val filled = PixelImage.filled(400, 500, 224, 172, 140)
        val none = BackgroundReplacer.replace(filled, 0xFFFFFF)
        assertThat((none as BackgroundReplacer.Result.Refused).reason).isEqualTo(BackgroundReplacer.Failure.NO_SUBJECT)
    }

    @Test
    fun a_refused_replacement_still_gives_the_crop_at_the_right_size() {
        val noise = Random(9)
        val busy = portrait { _, _ -> intArrayOf(noise.nextInt(0, 255), noise.nextInt(0, 255), noise.nextInt(0, 255)) }
        val preset = IdPhotoPresets.byId("uk_passport")!!
        val crop = IdPhotoGeometry.cropFromHead(preset, 150f, 520f, 400f)!!

        val result = IdPhotoRenderer.render(busy, crop, preset, BackgroundChoice.Colour(preset.backgroundRgb))

        assertThat(result.backgroundReplaced).isFalse()
        assertThat(result.backgroundFailure).isEqualTo(BackgroundReplacer.Failure.NO_PLAIN_BACKGROUND)
        assertThat(result.image.width).isEqualTo(preset.widthPx)
    }

    // ---- print sheet -------------------------------------------------------------------------------------------------

    @Test
    fun a_four_by_six_print_takes_eight_copies_of_a_passport_photo_turned_and_an_a4_page_thirty_six() {
        val preset = IdPhotoPresets.byId("uk_passport")!!

        assertThat(PrintSheet.layout(preset, PrintSheet.Sheet.FOUR_BY_SIX)!!.count).isEqualTo(8)
        assertThat(PrintSheet.layout(preset, PrintSheet.Sheet.A4)!!.count).isEqualTo(36)
    }

    @Test
    fun a_square_photograph_takes_six_copies_on_a_borderless_four_by_six_print() {
        val preset = IdPhotoPresets.byId("us_passport_visa")!!

        val layout = PrintSheet.layout(preset, PrintSheet.Sheet.FOUR_BY_SIX)!!

        assertThat(layout.count).isEqualTo(6)
        assertThat(layout.gap).isEqualTo(0)
    }

    @Test
    fun every_copy_is_inside_the_sheet_and_the_copies_do_not_overlap() {
        for (preset in presets) {
            for (sheet in PrintSheet.Sheet.entries) {
                val layout = PrintSheet.layout(preset, sheet) ?: continue
                assertThat(layout.left).isAtLeast(0)
                assertThat(layout.top).isAtLeast(0)
                assertThat(layout.left + layout.columns * layout.copyWidth + (layout.columns - 1) * layout.gap)
                    .isAtMost(layout.sheetWidth)
                assertThat(layout.top + layout.rows * layout.copyHeight + (layout.rows - 1) * layout.gap)
                    .isAtMost(layout.sheetHeight)
                assertThat(layout.gap).isAtLeast(0)
                assertThat(layout.count).isAtLeast(1)
            }
        }
    }

    @Test
    fun the_sheet_has_the_photograph_at_each_place_and_a_cut_line_round_it() {
        val preset = IdPhotoPresets.byId("uk_passport")!!
        val photo = PixelImage.filled(preset.widthPx, preset.heightPx, 10, 120, 200)
        // A roomy layout (the real one is borderless, which has no gaps to draw a line in).
        val layout = PrintSheet.Layout(
            sheetWidth = 1200,
            sheetHeight = 1800,
            turned = false,
            columns = 2,
            rows = 3,
            copyWidth = preset.widthPx,
            copyHeight = preset.heightPx,
            left = 100,
            top = 60,
            gap = 24,
        )

        val sheet = PrintSheet.render(photo, layout)

        assertThat(sheet.width).isEqualTo(layout.sheetWidth)
        for (row in 0 until layout.rows) {
            for (column in 0 until layout.columns) {
                val x = layout.left + column * (layout.copyWidth + layout.gap)
                val y = layout.top + row * (layout.copyHeight + layout.gap)
                val centre = layout.copyWidth / 2
                val sideways = layout.turned
                val inside = sheet.red(x + centre, y + layout.copyHeight / 2)
                assertThat(inside).isEqualTo(10)
                assertThat(sheet.red(x - 1, y + layout.copyHeight / 2)).isEqualTo(170)
                assertThat(sideways).isFalse()
            }
        }
        // Between the copies the sheet is white.
        assertThat(sheet.red(layout.left + layout.copyWidth + layout.gap / 2, layout.top + 100)).isEqualTo(255)
    }

    // ---- the file ----------------------------------------------------------------------------------------------------

    /** A codec whose "JPEG" is as big as a real one roughly is: pixels times a factor that grows with the quality. */
    private class SizedCodec(private val bytesPerPixelAtTop: Float) : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? = null

        override fun encode(image: PixelImage, quality: Int): ByteArray {
            val factor = 0.04f + 0.96f * (quality / 100f) * (quality / 100f) * (quality / 100f)
            return ByteArray((image.width * image.height * bytesPerPixelAtTop * factor).toInt().coerceAtLeast(1))
        }
    }

    @Test
    fun the_file_is_made_to_fit_the_kilobytes_by_lowering_only_the_quality() = runTest {
        val preset = IdPhotoPresets.byId("us_passport_visa")!!
        val photo = PixelImage.filled(preset.widthPx, preset.heightPx, 200, 200, 200)
        // 600 x 600 x 1.2 = 432 KB at the top quality; the limit is 240.
        val exporter = IdPhotoExporter(SizedCodec(1.2f), TestDispatchers(eager = true))

        val exported = exporter.export(photo, preset)!!

        assertThat(exported.fits).isTrue()
        assertThat(exported.jpeg.size).isAtMost(240 * 1024)
        assertThat(exported.quality).isLessThan(95)
        // Not lowered more than it had to be: one step up would not have fitted.
        assertThat(SizedCodec(1.2f).encode(photo, exported.quality + 5).size).isGreaterThan(240 * 1024)
    }

    @Test
    fun a_file_already_under_the_limit_is_kept_at_the_best_quality() = runTest {
        val preset = IdPhotoPresets.byId("us_passport_visa")!!
        val photo = PixelImage.filled(preset.widthPx, preset.heightPx, 200, 200, 200)

        val exported = IdPhotoExporter(SizedCodec(0.3f), TestDispatchers(eager = true)).export(photo, preset)!!

        assertThat(exported.quality).isEqualTo(95)
        assertThat(exported.fits).isTrue()
    }

    @Test
    fun a_limit_that_cannot_be_met_gives_the_smallest_file_and_says_so() = runTest {
        val preset = IdPhotoPresets.byId("us_passport_visa")!!
        val photo = PixelImage.filled(preset.widthPx, preset.heightPx, 200, 200, 200)

        val exported = IdPhotoExporter(SizedCodec(20f), TestDispatchers(eager = true)).export(photo, preset)!!

        assertThat(exported.fits).isFalse()
        assertThat(exported.quality).isEqualTo(35)
    }

    @Test
    fun a_preset_with_no_limit_is_encoded_once_at_the_top_quality() = runTest {
        val preset = IdPhotoPresets.byId("canada_passport")!!
        val photo = PixelImage.filled(preset.widthPx, preset.heightPx, 200, 200, 200)

        val exported = IdPhotoExporter(SizedCodec(5f), TestDispatchers(eager = true)).export(photo, preset)!!

        assertThat(exported.quality).isEqualTo(95)
        assertThat(exported.fits).isTrue()
    }

    @Test
    fun the_preset_data_class_reads_its_background() {
        val preset = IdPhotoPreset(
            id = "x",
            widthMm = 35f,
            heightMm = 45f,
            widthPx = 413,
            heightPx = 531,
            headMinPercent = 70,
            headMaxPercent = 80,
            background = "#E6E6E6",
        )
        assertThat(preset.backgroundRgb).isEqualTo(0xE6E6E6)
        assertThat(preset.copy(background = "oops").backgroundRgb).isEqualTo(0xFFFFFF)
    }
}
