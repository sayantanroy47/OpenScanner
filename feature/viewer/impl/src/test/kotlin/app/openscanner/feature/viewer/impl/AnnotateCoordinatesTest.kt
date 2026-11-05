// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The page-to-page-point origin the annotate overlay and its centre use for a trimmed page (A7b-001, A7b-003). A trimmed page is laid out
 * from its crop's corner, so the page's own points start there.
 */
class AnnotateCoordinatesTest {
    private val crop = PdfRect(left = 20f, top = 30f, right = 220f, bottom = 130f)

    @Test
    fun a_whole_page_is_drawn_from_its_own_corner() {
        assertThat(AnnotateGeometry.drawnOrigin(null)).isEqualTo(PdfPoint(0f, 0f))
    }

    @Test
    fun a_trimmed_page_is_drawn_from_the_corner_of_its_crop() {
        assertThat(AnnotateGeometry.drawnOrigin(crop)).isEqualTo(PdfPoint(20f, 30f))
    }

    @Test
    fun the_middle_of_a_whole_page_is_half_its_size() {
        assertThat(AnnotateGeometry.centreOf(width = 200f, height = 100f, crop = null)).isEqualTo(PdfPoint(100f, 50f))
    }

    @Test
    fun the_middle_of_a_trimmed_page_is_in_the_whole_page_points_not_the_crop() {
        // The crop is 200 by 100 points at (20, 30): its middle is (120, 80) in the page's own points.
        assertThat(AnnotateGeometry.centreOf(width = 200f, height = 100f, crop = crop)).isEqualTo(PdfPoint(120f, 80f))
    }
}
