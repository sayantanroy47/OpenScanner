// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FingerprintsTest {
    /** A picture whose grey at each pixel is [grey]; the same value on all three channels. */
    private fun image(width: Int, height: Int, grey: (Int, Int) -> Int): PixelImage {
        val image = PixelImage(width, height, ByteArray(width * height * PixelImage.CHANNELS))
        for (y in 0 until height) {
            for (x in 0 until width) {
                val g = grey(x, y)
                image.set(x, y, g, g, g)
            }
        }
        return image
    }

    private fun white(width: Int = 200, height: Int = 280) = image(width, height) { _, _ -> 245 }

    // ------------------------------------------------------------------ the grid

    @Test
    fun a_uniform_picture_is_the_same_grey_in_every_cell() {
        val grid = GreyGrid.of(image(10, 10) { _, _ -> 100 }, 3, 3)

        assertThat(grid.toList()).containsExactlyElementsIn(List(9) { 100 })
    }

    @Test
    fun a_checkerboard_of_four_blocks_gives_each_quadrant_its_own_grey() {
        val picture = image(4, 4) { x, y -> if ((x < 2) == (y < 2)) 0 else 255 }

        assertThat(GreyGrid.of(picture, 2, 2).toList()).containsExactly(0, 255, 255, 0).inOrder()
    }

    @Test
    fun a_grid_needs_at_least_one_cell_each_way() {
        val failure = runCatching { GreyGrid.of(white(), 0, 3) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IllegalArgumentException::class.java)
    }

    // ------------------------------------------------------------------ the difference hash

    @Test
    fun the_same_picture_has_the_same_hash() {
        val a = image(128, 128) { x, _ -> x * 2 }
        val b = image(128, 128) { x, _ -> x * 2 }

        assertThat(PerceptualHash.dHash(a)).isEqualTo(PerceptualHash.dHash(b))
    }

    @Test
    fun a_brighter_scan_of_the_same_picture_has_the_same_hash() {
        val dark = image(128, 128) { x, _ -> if ((x / 16) % 2 == 0) 40 else 120 }
        val bright = image(128, 128) { x, _ -> if ((x / 16) % 2 == 0) 60 else 140 }

        assertThat(PerceptualHash.dHash(bright)).isEqualTo(PerceptualHash.dHash(dark))
    }

    @Test
    fun the_same_picture_at_two_sizes_has_the_same_hash() {
        val small = image(90, 120) { x, y -> if ((x / 10 + y / 10) % 2 == 0) 30 else 220 }
        val large = image(180, 240) { x, y -> if ((x / 20 + y / 20) % 2 == 0) 30 else 220 }

        assertThat(PerceptualHash.distance(PerceptualHash.dHash(small), PerceptualHash.dHash(large))).isEqualTo(0)
    }

    @Test
    fun a_picture_turned_to_its_negative_is_far_from_the_original() {
        val original = image(128, 128) { x, _ -> x * 2 }
        val negative = image(128, 128) { x, _ -> 255 - x * 2 }

        val distance = PerceptualHash.distance(PerceptualHash.dHash(original), PerceptualHash.dHash(negative))
        assertThat(distance).isAtLeast(60)
    }

    @Test
    fun the_distance_counts_the_bits_two_hashes_differ_in() {
        assertThat(PerceptualHash.distance(0L, 0L)).isEqualTo(0)
        assertThat(PerceptualHash.distance(0L, -1L)).isEqualTo(64)
        assertThat(PerceptualHash.distance(0b1011L, 0b0001L)).isEqualTo(2)
    }

    @Test
    fun a_picture_that_only_gets_lighter_to_the_right_has_no_bits_set() {
        // Every cell is lighter than the one to its left, so no cell is lighter than the one to its right: the hash is all zeros.
        assertThat(PerceptualHash.dHash(image(128, 128) { x, _ -> x * 2 })).isEqualTo(0L)
    }

    @Test
    fun a_picture_with_stripes_sets_bits_in_its_hash() {
        val stripes = image(128, 128) { x, _ -> if ((x / 16) % 2 == 0) 40 else 200 }

        assertThat(PerceptualHash.dHash(stripes)).isNotEqualTo(0L)
    }

    // ------------------------------------------------------------------ blank pages

    @Test
    fun a_white_page_with_no_words_is_blank() {
        assertThat(BlankPages.isBlank(white(), wordCount = 0)).isTrue()
    }

    @Test
    fun a_page_with_any_word_is_never_blank_however_faint_the_word() {
        assertThat(BlankPages.isBlank(white(), wordCount = 1)).isFalse()
    }

    @Test
    fun a_page_with_a_large_mark_on_it_is_not_blank() {
        val marked = image(200, 280) { x, y -> if (x in 40..160 && y in 60..200) 20 else 245 }

        assertThat(BlankPages.isBlank(marked, wordCount = 0)).isFalse()
    }

    @Test
    fun a_speck_too_small_to_be_ink_leaves_the_page_blank() {
        val speck = image(200, 280) { x, y -> if (x in 98..100 && y in 138..140) 0 else 245 }

        assertThat(BlankPages.isBlank(speck, wordCount = 0)).isTrue()
    }

    @Test
    fun a_dark_edge_around_the_page_is_scanner_margin_and_does_not_make_it_non_blank() {
        val framed = image(200, 280) { x, y ->
            if (x < 3 || y < 3 || x >= 197 || y >= 277) 10 else 245
        }

        assertThat(BlankPages.isBlank(framed, wordCount = 0)).isTrue()
    }

    @Test
    fun a_grey_sheet_is_judged_against_its_own_paper_and_is_still_blank() {
        assertThat(BlankPages.isBlank(image(200, 280) { _, _ -> 200 }, wordCount = 0)).isTrue()
    }

    @Test
    fun a_page_that_is_dark_all_over_is_a_photograph_or_a_frame_and_never_blank() {
        assertThat(BlankPages.isBlank(image(200, 280) { _, _ -> 40 }, wordCount = 0)).isFalse()
    }
}
