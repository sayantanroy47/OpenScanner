// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.capture.book

import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeCaptureContext
import app.openscanner.engine.imaging.LumaImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** A photographed spread becomes two pages in reading order, cut where the book is bound (M1 1.7-04). */
class BookCaptureModeTest {
    private val width = 400
    private val height = 300

    /** A bright spread with a dark vertical valley around [gutterAt] of the width, as a binding casts. */
    private fun spread(gutterAt: Float, valleyDepth: Int = 70): LumaImage {
        val centre = (width * gutterAt).toInt()
        val pixels = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val distance = kotlin.math.abs(x - centre)
                val shade = if (distance < 18) valleyDepth * (18 - distance) / 18 else 0
                pixels[y * width + x] = (225 - shade).toByte()
            }
        }
        return LumaImage(width, height, pixels)
    }

    @Test
    fun the_finder_puts_the_gutter_at_the_binding_not_at_the_middle() {
        val gutter = GutterFinder.find(spread(gutterAt = 0.42f))

        assertThat(gutter.found).isTrue()
        assertThat(gutter.fraction).isWithin(0.01f).of(0.42f)
    }

    @Test
    fun the_finder_also_finds_a_binding_right_of_the_middle() {
        assertThat(GutterFinder.find(spread(gutterAt = 0.58f)).fraction).isWithin(0.01f).of(0.58f)
    }

    @Test
    fun a_picture_with_no_valley_is_cut_in_the_middle_and_says_it_guessed() {
        val flat = LumaImage(width, height, ByteArray(width * height) { 200.toByte() })

        val gutter = GutterFinder.find(flat)

        assertThat(gutter.found).isFalse()
        assertThat(gutter.fraction).isEqualTo(0.5f)
    }

    @Test
    fun a_page_lit_from_one_side_is_a_ramp_not_a_gutter() {
        val ramp = ByteArray(width * height) { index -> (120 + (index % width) * 100 / width).toByte() }

        assertThat(GutterFinder.find(LumaImage(width, height, ramp)).found).isFalse()
    }

    @Test
    fun a_left_to_right_book_is_split_into_left_then_right_at_the_gutter() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.BOOK, initialPages = 1)
        context.luma = spread(0.42f)
        val spreadId = context.lastPageId()

        LtrBookCaptureMode().onCaptured(context, 0)

        val (first, second) = context.pageIds()
        assertThat(first).isEqualTo(spreadId)
        val left = context.crops.getValue(first)
        val right = context.crops.getValue(second)
        assertThat(left.topLeft.x).isEqualTo(0f)
        assertThat(left.topRight.x).isWithin(0.012f).of(0.42f - BookCaptureMode.GUTTER_FRACTION)
        assertThat(right.topLeft.x).isWithin(0.012f).of(0.42f + BookCaptureMode.GUTTER_FRACTION)
        assertThat(right.topRight.x).isEqualTo(1f)
        assertThat(context.docType).isEqualTo(DocumentType.BOOK)
    }

    @Test
    fun both_pages_of_a_spread_get_the_clean_ups_a_book_needs_and_the_book_is_turned_by_hand() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.BOOK, initialPages = 1)
        context.luma = spread(0.42f)

        LtrBookCaptureMode().onCaptured(context, 0)

        val (first, second) = context.pageIds()
        for (page in listOf(first, second)) {
            assertThat(context.ops.getValue(page).map { it.op })
                .containsExactly(RecipeOpIds.DEWARP, RecipeOpIds.FINGER_REMOVAL).inOrder()
        }
        assertThat(LtrBookCaptureMode().pageTurnCapture).isTrue()
        assertThat(RtlBookCaptureMode().pageTurnCapture).isTrue()
    }

    @Test
    fun a_right_to_left_book_puts_the_right_hand_page_first() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.BOOK, initialPages = 1)
        context.luma = spread(0.45f)

        RtlBookCaptureMode().onCaptured(context, 0)

        val (first, second) = context.pageIds()
        // The first page of a manga is the one on the right of the spread.
        assertThat(context.crops.getValue(first).topLeft.x).isGreaterThan(0.45f)
        assertThat(context.crops.getValue(second).topRight.x).isLessThan(0.45f)
    }

    @Test
    fun an_unreadable_picture_falls_back_to_the_middle_cut() = runTest {
        val context = FakeCaptureContext(mode = SourceMode.BOOK, initialPages = 1)
        context.luma = null

        LtrBookCaptureMode().onCaptured(context, 0)

        val (first, second) = context.pageIds()
        assertThat(context.crops.getValue(first).topRight.x).isWithin(0.001f).of(0.5f - BookCaptureMode.GUTTER_FRACTION)
        assertThat(context.crops.getValue(second).topLeft.x).isWithin(0.001f).of(0.5f + BookCaptureMode.GUTTER_FRACTION)
    }

    @Test
    fun the_two_modes_have_distinct_ids() {
        assertThat(LtrBookCaptureMode().id).isEqualTo(BookCaptureMode.MODE_ID)
        assertThat(RtlBookCaptureMode().id).isEqualTo(BookCaptureMode.MODE_ID_RTL)
    }
}
