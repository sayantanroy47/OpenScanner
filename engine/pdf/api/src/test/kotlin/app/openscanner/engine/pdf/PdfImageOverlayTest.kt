// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfImageOverlayTest {
    private val rect = PdfRect(left = 10f, top = 20f, right = 110f, bottom = 70f)

    @Test
    fun an_overlay_holds_its_page_picture_and_rectangle() {
        val overlay = PdfImageOverlay(pageIndex = 2, png = byteArrayOf(1, 2, 3), rect = rect, rotationDegrees = 15f)
        assertThat(overlay.pageIndex).isEqualTo(2)
        assertThat(overlay.png.toList()).containsExactly(1.toByte(), 2.toByte(), 3.toByte()).inOrder()
        assertThat(overlay.rect).isEqualTo(rect)
        assertThat(overlay.rotationDegrees).isEqualTo(15f)
    }

    @Test
    fun the_rotation_defaults_to_upright() {
        assertThat(PdfImageOverlay(0, byteArrayOf(1), rect).rotationDegrees).isEqualTo(0f)
    }

    @Test
    fun an_overlay_is_checked_on_the_way_in() {
        assertThat(runCatching { PdfImageOverlay(-1, byteArrayOf(1), rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfImageOverlay(0, ByteArray(0), rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfImageOverlay(0, byteArrayOf(1), PdfRect(5f, 5f, 5f, 9f)) }.isFailure).isTrue()
        assertThat(runCatching { PdfImageOverlay(0, byteArrayOf(1), rect, Float.NaN) }.isFailure).isTrue()
    }

    @Test
    fun overlays_are_equal_by_content_not_by_array_identity() {
        val a = PdfImageOverlay(1, byteArrayOf(9, 8), rect, 90f)
        val b = PdfImageOverlay(1, byteArrayOf(9, 8), rect, 90f)
        assertThat(a).isEqualTo(b)
        assertThat(a.hashCode()).isEqualTo(b.hashCode())
        assertThat(a).isNotEqualTo(PdfImageOverlay(1, byteArrayOf(9, 7), rect, 90f))
    }
}
