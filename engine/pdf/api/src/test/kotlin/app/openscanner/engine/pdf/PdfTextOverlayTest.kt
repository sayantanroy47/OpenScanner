// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A text overlay is a date stamp or a stamp word, written as text into a standard font (M3 3.4, FR-SIG-003). */
class PdfTextOverlayTest {
    private val rect = PdfRect(left = 10f, top = 20f, right = 130f, bottom = 38f)

    @Test
    fun a_text_overlay_holds_its_text_page_rectangle_colour_and_turn() {
        val text = PdfTextOverlay(pageIndex = 1, text = "17 Oct 2026", rect = rect, rotationDegrees = 0f, rgb = 0xB3261E)
        assertThat(text.pageIndex).isEqualTo(1)
        assertThat(text.text).isEqualTo("17 Oct 2026")
        assertThat(text.rect).isEqualTo(rect)
        assertThat(text.rgb).isEqualTo(0xB3261E)
        assertThat(text.rotationDegrees).isEqualTo(0f)
    }

    @Test
    fun the_colour_defaults_to_black_and_the_turn_to_upright() {
        val text = PdfTextOverlay(0, "OK", rect)
        assertThat(text.rgb).isEqualTo(0)
        assertThat(text.rotationDegrees).isEqualTo(0f)
    }

    @Test
    fun printable_ascii_including_space_and_punctuation_is_accepted() {
        assertThat(runCatching { PdfTextOverlay(0, "Oct 17, 2026 (draft) \\ ~", rect) }.isSuccess).isTrue()
    }

    @Test
    fun anything_outside_printable_ascii_is_refused() {
        assertThat(runCatching { PdfTextOverlay(0, "café", rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfTextOverlay(0, "tab\there", rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfTextOverlay(0, "line\nbreak", rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfTextOverlay(0, "", rect) }.isFailure).isTrue()
    }

    @Test
    fun the_checks_on_position_colour_and_turn_hold() {
        assertThat(runCatching { PdfTextOverlay(-1, "x", rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfTextOverlay(0, "x", PdfRect(5f, 5f, 5f, 9f)) }.isFailure).isTrue()
        assertThat(runCatching { PdfTextOverlay(0, "x", rect, rgb = 0x1000000) }.isFailure).isTrue()
        assertThat(runCatching { PdfTextOverlay(0, "x", rect, rotationDegrees = Float.NaN) }.isFailure).isTrue()
    }

    @Test
    fun a_picture_and_a_text_are_both_overlays_of_one_page_writer() {
        val picture: PdfOverlay = PdfImageOverlay(0, byteArrayOf(1), rect)
        val text: PdfOverlay = PdfTextOverlay(0, "x", rect)
        assertThat(listOf(picture, text).map { it.pageIndex }).containsExactly(0, 0).inOrder()
        assertThat(listOf(picture, text).map { it.rect }).containsExactly(rect, rect).inOrder()
    }
}
