// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PdfPathOverlayTest {
    private val rect = PdfRect(left = 10f, top = 20f, right = 110f, bottom = 70f)
    private val triangle = floatArrayOf(0f, 0f, 1f, 0f, 0.5f, 1f)

    @Test
    fun an_overlay_holds_its_shapes_colour_and_rectangle() {
        val overlay = PdfPathOverlay(pageIndex = 2, polygons = listOf(triangle), rect = rect, rotationDegrees = 15f, rgb = 0x1B2A4A)
        assertThat(overlay.pageIndex).isEqualTo(2)
        assertThat(overlay.polygons).hasSize(1)
        assertThat(overlay.polygons[0].toList()).containsExactly(0f, 0f, 1f, 0f, 0.5f, 1f).inOrder()
        assertThat(overlay.rect).isEqualTo(rect)
        assertThat(overlay.rotationDegrees).isEqualTo(15f)
        assertThat(overlay.rgb).isEqualTo(0x1B2A4A)
    }

    @Test
    fun the_rotation_and_the_colour_default_to_upright_and_black() {
        val overlay = PdfPathOverlay(0, listOf(triangle), rect)
        assertThat(overlay.rotationDegrees).isEqualTo(0f)
        assertThat(overlay.rgb).isEqualTo(0)
    }

    @Test
    fun an_overlay_is_checked_on_the_way_in() {
        assertThat(runCatching { PdfPathOverlay(-1, listOf(triangle), rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfPathOverlay(0, emptyList(), rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfPathOverlay(0, listOf(floatArrayOf(0f, 0f, 1f, 1f)), rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfPathOverlay(0, listOf(floatArrayOf(0f, 0f, Float.NaN, 0f, 0f, 1f)), rect) }.isFailure).isTrue()
        assertThat(runCatching { PdfPathOverlay(0, listOf(triangle), PdfRect(5f, 5f, 5f, 9f)) }.isFailure).isTrue()
        assertThat(runCatching { PdfPathOverlay(0, listOf(triangle), rect, Float.NaN) }.isFailure).isTrue()
        assertThat(runCatching { PdfPathOverlay(0, listOf(triangle), rect, 0f, 0x1000000) }.isFailure).isTrue()
    }

    @Test
    fun a_path_overlay_is_an_overlay_next_to_a_picture() {
        val overlays: List<PdfOverlay> = listOf(PdfImageOverlay(0, byteArrayOf(1), rect), PdfPathOverlay(0, listOf(triangle), rect))
        assertThat(overlays.filterIsInstance<PdfPathOverlay>()).hasSize(1)
    }
}
