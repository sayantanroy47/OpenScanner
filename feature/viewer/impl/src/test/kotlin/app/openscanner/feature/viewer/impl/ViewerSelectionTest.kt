// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import androidx.compose.ui.geometry.Offset
import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ViewerSelectionTest {
    private val letter = PdfSize(612f, 792f)

    /** A continuous document of two letter pages on a 400 by 800 pixel viewport, at fit-width, scrolled to the top. */
    private fun state(): PdfViewerState {
        val layout = ViewerLayout.build(
            mode = PdfViewMode.CONTINUOUS,
            pageCount = 2,
            sizeOf = { letter },
            viewportWidth = 400f,
            viewportHeight = 800f,
            zoom = 1f,
        )
        return PdfViewerState(
            loading = false,
            pageCount = 2,
            layout = layout,
            viewportWidth = 400f,
            viewportHeight = 800f,
            sizes = mapOf(0 to letter, 1 to letter),
            scroll = Scroll(0f, 0f),
        )
    }

    @Test
    fun a_drag_on_a_page_is_a_rectangle_in_that_pages_points() {
        val s = state()
        val frame = s.layout!!.framesIn(0f, 0f, 400f, 800f).first()
        val scale = s.layout!!.pixelsPerPoint

        val selection = selectionOf(s, Offset(frame.left + 10f, frame.top + 10f), Offset(frame.left + 110f, frame.top + 60f))!!

        assertThat(selection.first).isEqualTo(frame.page)
        assertThat(selection.second.left).isWithin(0.5f).of(10f / scale)
        assertThat(selection.second.top).isWithin(0.5f).of(10f / scale)
        assertThat(selection.second.right).isWithin(0.5f).of(110f / scale)
        assertThat(selection.second.bottom).isWithin(0.5f).of(60f / scale)
    }

    @Test
    fun a_drag_that_runs_backwards_is_still_the_same_rectangle() {
        val s = state()
        val frame = s.layout!!.framesIn(0f, 0f, 400f, 800f).first()

        val forwards = selectionOf(s, Offset(frame.left + 10f, frame.top + 10f), Offset(frame.left + 110f, frame.top + 60f))
        val backwards = selectionOf(s, Offset(frame.left + 110f, frame.top + 60f), Offset(frame.left + 10f, frame.top + 10f))

        assertThat(backwards).isEqualTo(forwards)
    }

    @Test
    fun a_drag_too_small_to_hold_anything_is_no_selection() {
        val s = state()
        val frame = s.layout!!.framesIn(0f, 0f, 400f, 800f).first()

        assertThat(selectionOf(s, Offset(frame.left + 10f, frame.top + 10f), Offset(frame.left + 10f, frame.top + 10f))).isNull()
    }

    @Test
    fun a_drag_that_starts_off_every_page_is_no_selection() {
        val s = state()

        assertThat(selectionOf(s, Offset(-5000f, -5000f), Offset(10f, 10f))).isNull()
    }

    @Test
    fun without_a_layout_there_is_no_selection() {
        val s = PdfViewerState(loading = false)

        assertThat(selectionOf(s, Offset(1f, 1f), Offset(50f, 50f))).isNull()
    }

    @Test
    fun a_drag_on_a_trimmed_page_is_in_the_whole_page_points_not_the_content_box() {
        // The content box starts 72 points in from the page's corner, and the page is laid out at the box's size.
        val box = PdfRect(72f, 72f, 540f, 720f)
        val layout = ViewerLayout.build(
            mode = PdfViewMode.CONTINUOUS,
            pageCount = 1,
            sizeOf = { PdfSize(box.width, box.height) },
            viewportWidth = 400f,
            viewportHeight = 800f,
            zoom = 1f,
        )
        val s = PdfViewerState(
            loading = false,
            pageCount = 1,
            layout = layout,
            viewportWidth = 400f,
            viewportHeight = 800f,
            sizes = mapOf(0 to letter),
            scroll = Scroll(0f, 0f),
            trimMargins = true,
            trimBoxes = mapOf(0 to box),
        )
        val frame = layout.framesIn(0f, 0f, 400f, 800f).first()
        val scale = layout.pixelsPerPoint

        val selection = selectionOf(s, Offset(frame.left + 10f, frame.top + 10f), Offset(frame.left + 110f, frame.top + 60f))!!

        // The table is read from the page's own text, so the drag's corners are 72 points further in than the box's own corner.
        assertThat(selection.second.left).isWithin(0.5f).of(72f + 10f / scale)
        assertThat(selection.second.top).isWithin(0.5f).of(72f + 10f / scale)
        assertThat(selection.second.right).isWithin(0.5f).of(72f + 110f / scale)
        assertThat(selection.second.bottom).isWithin(0.5f).of(72f + 60f / scale)
    }
}
