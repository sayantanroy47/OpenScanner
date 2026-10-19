// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.viewer.PdfSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ViewerLayoutTest {
    private val letter = PdfSize(612f, 792f)
    private val viewportWidth = 400f
    private val viewportHeight = 700f
    private val gap = ViewerLayout.GAP_PX

    private fun build(
        mode: PdfViewMode,
        pages: Int = 3,
        zoom: Float = 1f,
        sizes: Map<Int, PdfSize> = emptyMap(),
    ) = ViewerLayout.build(
        mode = mode,
        pageCount = pages,
        sizeOf = { sizes[it] ?: letter },
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        zoom = zoom,
    )

    @Test
    fun a_document_with_no_pages_has_no_frames() {
        val layout = ViewerLayout.build(PdfViewMode.CONTINUOUS, 0, { null }, viewportWidth, viewportHeight, 1f)
        assertThat(layout.frames).isEmpty()
        assertThat(layout.currentPage(0f, 0f)).isNull()
    }

    @Test
    fun a_viewport_with_no_width_has_no_frames() {
        val layout = ViewerLayout.build(PdfViewMode.CONTINUOUS, 3, { letter }, 0f, viewportHeight, 1f)
        assertThat(layout.frames).isEmpty()
    }

    @Test
    fun at_fit_width_a_continuous_page_is_as_wide_as_the_viewport_less_nothing() {
        val layout = build(PdfViewMode.CONTINUOUS)
        val first = layout.frames[0]
        assertThat(first.width).isWithin(0.01f).of(viewportWidth)
        // The scale is viewport width over the first page's width.
        assertThat(layout.pixelsPerPoint).isWithin(1e-4f).of(viewportWidth / letter.width)
        assertThat(first.height).isWithin(0.01f).of(letter.height * layout.pixelsPerPoint)
    }

    @Test
    fun continuous_pages_run_down_with_the_gap_between_them() {
        val layout = build(PdfViewMode.CONTINUOUS)
        val frames = layout.frames
        assertThat(frames.map { it.page }).containsExactly(0, 1, 2).inOrder()
        for (i in 1 until frames.size) {
            assertThat(frames[i].top - frames[i - 1].bottom).isWithin(0.01f).of(gap)
        }
        assertThat(frames.first().top).isWithin(0.01f).of(gap)
    }

    @Test
    fun a_page_narrower_than_the_content_is_centred_across_it() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 1, zoom = 1f, sizes = mapOf(0 to PdfSize(300f, 400f)))
        val frame = layout.frames.single()
        assertThat(frame.centreX).isWithin(0.01f).of(layout.contentWidth / 2f)
    }

    @Test
    fun zooming_in_widens_the_content_past_the_viewport() {
        val layout = build(PdfViewMode.CONTINUOUS, zoom = 2f)
        assertThat(layout.contentWidth).isGreaterThan(viewportWidth)
        assertThat(layout.frames.first().width).isWithin(0.01f).of(viewportWidth * 2f)
    }

    @Test
    fun an_unknown_page_size_takes_the_first_pages() {
        val known = build(PdfViewMode.CONTINUOUS, pages = 3)
        val withUnknown = ViewerLayout.build(
            PdfViewMode.CONTINUOUS,
            3,
            { if (it == 0) letter else null },
            viewportWidth,
            viewportHeight,
            1f,
        )
        assertThat(withUnknown.frames.map { it.height }).isEqualTo(known.frames.map { it.height })
    }

    @Test
    fun a_page_with_a_zero_size_is_read_as_the_reference_page() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 2, sizes = mapOf(1 to PdfSize(0f, 0f)))
        assertThat(layout.frames[1].height).isWithin(0.01f).of(letter.height * layout.pixelsPerPoint)
    }

    @Test
    fun a_short_document_is_centred_vertically_in_a_tall_viewport() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 1, zoom = 0.25f)
        val frame = layout.frames.single()
        assertThat(layout.contentHeight).isAtLeast(viewportHeight)
        assertThat(frame.top).isGreaterThan(gap)
        assertThat(frame.top + frame.height / 2f).isWithin(0.5f).of(layout.contentHeight / 2f)
    }

    @Test
    fun single_page_gives_each_page_its_own_slot_one_viewport_wide() {
        val layout = build(PdfViewMode.SINGLE_PAGE)
        val frames = layout.frames
        assertThat(frames.map { it.page }).containsExactly(0, 1, 2).inOrder()
        assertThat(frames[1].left - frames[0].left).isWithin(0.01f).of(viewportWidth + gap)
        assertThat(layout.contentWidth).isWithin(0.01f).of(3 * viewportWidth + 2 * gap)
    }

    @Test
    fun single_page_centres_each_page_in_its_slot() {
        val layout = build(PdfViewMode.SINGLE_PAGE, pages = 1, sizes = mapOf(0 to PdfSize(200f, 400f)))
        val frame = layout.frames.single()
        assertThat(frame.centreX).isWithin(0.01f).of(viewportWidth / 2f)
    }

    @Test
    fun single_page_centres_a_short_page_vertically() {
        val layout = build(PdfViewMode.SINGLE_PAGE, pages = 1, sizes = mapOf(0 to PdfSize(612f, 100f)))
        val frame = layout.frames.single()
        assertThat(frame.centreY).isWithin(0.5f).of(layout.contentHeight / 2f)
    }

    @Test
    fun spread_puts_the_first_page_alone_on_the_right_and_then_pairs() {
        val layout = build(PdfViewMode.SPREAD, pages = 5)
        val byPage = layout.frames.associateBy { it.page }
        // Page 0 is alone in row 0, on the right of the centre line.
        val centre = layout.contentWidth / 2f
        assertThat(byPage.getValue(0).left).isGreaterThan(centre - 1f)
        // Pages 1 and 2 share row 1: 1 on the left, 2 on the right, and they have the same top.
        assertThat(byPage.getValue(1).right).isLessThan(byPage.getValue(2).left)
        assertThat(byPage.getValue(1).top).isWithin(0.01f).of(byPage.getValue(2).top)
        assertThat(byPage.getValue(1).right).isLessThan(centre + 1f)
        // Pages 3 and 4 share row 2, below row 1.
        assertThat(byPage.getValue(3).top).isGreaterThan(byPage.getValue(1).bottom - 1f)
        assertThat(byPage.getValue(4).top).isWithin(0.01f).of(byPage.getValue(3).top)
    }

    @Test
    fun spread_with_an_odd_last_page_leaves_its_partner_out() {
        val layout = build(PdfViewMode.SPREAD, pages = 4)
        assertThat(layout.frames.map { it.page }).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(layout.frames.count { it.top == layout.frames.last().top }).isEqualTo(1)
    }

    @Test
    fun spread_fits_two_pages_across_the_viewport_at_fit_width() {
        val layout = build(PdfViewMode.SPREAD, pages = 2)
        val pair = layout.frames.filter { it.page >= 0 }
        val left = pair.minOf { it.left }
        val right = pair.maxOf { it.right }
        assertThat(right - left).isAtMost(viewportWidth)
        assertThat(layout.contentWidth).isAtLeast(viewportWidth)
    }

    @Test
    fun the_current_page_is_the_one_whose_middle_is_nearest_the_viewport_middle() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 5)
        val middleOfPageTwo = layout.frames[2].centreY
        assertThat(layout.currentPage(layout.contentWidth / 2f, middleOfPageTwo)).isEqualTo(2)
        assertThat(layout.currentPage(layout.contentWidth / 2f, layout.frames[4].centreY)).isEqualTo(4)
    }

    @Test
    fun frame_at_finds_the_page_under_a_point_and_nothing_in_the_margin() {
        val layout = build(PdfViewMode.CONTINUOUS)
        val first = layout.frames[0]
        assertThat(layout.frameAt(first.centreX, first.centreY)?.page).isEqualTo(0)
        assertThat(layout.frameAt(0f, 0f)).isNull()
    }

    @Test
    fun frames_in_returns_the_pages_a_rectangle_touches() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 6)
        val visible = layout.framesIn(0f, layout.frames[2].top, viewportWidth, layout.frames[3].bottom)
        assertThat(visible.map { it.page }).containsExactly(2, 3).inOrder()
    }

    @Test
    fun scroll_to_a_page_puts_its_top_at_the_top_of_a_continuous_viewport() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 4, zoom = 2f)
        val scroll = layout.scrollTo(2, 0f, viewportWidth, viewportHeight)
        assertThat(scroll.y).isWithin(0.01f).of(layout.frames[2].top)
    }

    @Test
    fun scroll_to_a_fraction_of_a_page_moves_further_down_it() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 4, zoom = 2f)
        val top = layout.scrollTo(1, 0f, viewportWidth, viewportHeight).y
        val half = layout.scrollTo(1, 0.5f, viewportWidth, viewportHeight).y
        assertThat(half).isGreaterThan(top)
    }

    @Test
    fun scroll_is_clamped_to_the_content() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 2, zoom = 2f)
        val far = layout.scrollTo(1, 1f, viewportWidth, viewportHeight)
        assertThat(far.y).isAtMost(layout.contentHeight - viewportHeight)
        val beyond = Scroll(-50f, 1e6f).clamped(layout, viewportWidth, viewportHeight)
        assertThat(beyond.x).isEqualTo(0f)
        assertThat(beyond.y).isEqualTo(layout.contentHeight - viewportHeight)
    }

    @Test
    fun a_scroll_along_an_axis_the_content_does_not_fill_is_zero() {
        // Half of fit-width is 200 pixels wide, so the content is narrower than the viewport and cannot scroll sideways.
        val layout = build(PdfViewMode.CONTINUOUS, pages = 1, zoom = 0.5f)
        assertThat(Scroll(120f, 0f).clamped(layout, viewportWidth, viewportHeight).x).isEqualTo(0f)
    }

    @Test
    fun a_scroll_to_an_unknown_page_is_the_top() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 2)
        assertThat(layout.scrollTo(9, 0.5f, viewportWidth, viewportHeight)).isEqualTo(Scroll(0f, 0f))
    }

    @Test
    fun the_position_of_a_scroll_is_its_page_and_how_far_down_it() {
        val layout = build(PdfViewMode.CONTINUOUS, pages = 3, zoom = 2f)
        val target = layout.scrollTo(1, 0.25f, viewportWidth, viewportHeight)
        val position = layout.positionOf(target, viewportWidth, viewportHeight)
        assertThat(position?.page).isEqualTo(1)
        assertThat(position?.fraction ?: -1f).isWithin(0.05f).of(0.25f)
    }

    @Test
    fun a_position_with_no_pages_is_null() {
        val layout = ViewerLayout.build(PdfViewMode.CONTINUOUS, 0, { null }, viewportWidth, viewportHeight, 1f)
        assertThat(layout.positionOf(Scroll(0f, 0f), viewportWidth, viewportHeight)).isNull()
    }
}

class ViewerZoomTest {
    @Test
    fun zoom_is_kept_between_a_quarter_and_sixteen_times_fit_width() {
        assertThat(ViewerZoom.clamp(0.01f)).isEqualTo(0.25f)
        assertThat(ViewerZoom.clamp(40f)).isEqualTo(16f)
        assertThat(ViewerZoom.clamp(1.5f)).isEqualTo(1.5f)
        assertThat(ViewerZoom.clamp(Float.NaN)).isEqualTo(1f)
    }

    @Test
    fun the_percentage_reads_from_fit_width() {
        assertThat(ViewerZoom.percent(1f)).isEqualTo(100)
        assertThat(ViewerZoom.percent(0.25f)).isEqualTo(25)
        assertThat(ViewerZoom.percent(16f)).isEqualTo(1600)
    }

    @Test
    fun the_content_point_under_the_focus_stays_under_it() {
        val before = Scroll(100f, 300f)
        val after = ViewerZoom.keepFocus(before, focusX = 200f, focusY = 150f, from = 1f, to = 2f)
        // The content point (100+200, 300+150) doubles: the focus now sits on (600, 900) - focus = (400, 750).
        assertThat(after.x).isWithin(0.01f).of(400f)
        assertThat(after.y).isWithin(0.01f).of(750f)
    }

    @Test
    fun a_zoom_from_nothing_changes_no_scroll() {
        val scroll = Scroll(10f, 20f)
        assertThat(ViewerZoom.keepFocus(scroll, 0f, 0f, from = 0f, to = 2f)).isEqualTo(scroll)
    }

    @Test
    fun a_double_tap_goes_to_reading_size_and_back_to_fit() {
        assertThat(ViewerZoom.afterDoubleTap(1f)).isEqualTo(ViewerZoom.DOUBLE_TAP)
        assertThat(ViewerZoom.afterDoubleTap(ViewerZoom.DOUBLE_TAP)).isEqualTo(1f)
        assertThat(ViewerZoom.afterDoubleTap(ViewerZoom.DOUBLE_TAP)).isEqualTo(1f)
    }
}

class JumpHistoryTest {
    @Test
    fun going_back_returns_the_place_before_the_jump() {
        val history = JumpHistory<String>()
        history.record("start")
        assertThat(history.back(current = "outline target")).isEqualTo("start")
        assertThat(history.canGoBack).isFalse()
    }

    @Test
    fun forward_returns_to_where_back_left() {
        val history = JumpHistory<String>()
        history.record("start")
        history.back(current = "after jump")
        assertThat(history.canGoForward).isTrue()
        assertThat(history.forward(current = "start")).isEqualTo("after jump")
    }

    @Test
    fun a_new_jump_after_going_back_clears_the_forward_places() {
        val history = JumpHistory<String>()
        history.record("a")
        history.back(current = "b")
        history.record("a")
        assertThat(history.canGoForward).isFalse()
    }

    @Test
    fun several_jumps_go_back_in_reverse_order() {
        val history = JumpHistory<Int>()
        history.record(1)
        history.record(2)
        history.record(3)
        assertThat(history.back(4)).isEqualTo(3)
        assertThat(history.back(3)).isEqualTo(2)
        assertThat(history.back(2)).isEqualTo(1)
        assertThat(history.back(1)).isNull()
    }

    @Test
    fun the_same_place_on_top_is_not_recorded_twice() {
        val history = JumpHistory<Int>()
        history.record(7)
        history.record(7)
        history.record(7)
        assertThat(history.back(8)).isEqualTo(7)
        assertThat(history.canGoBack).isFalse()
    }

    @Test
    fun an_empty_history_has_nowhere_to_go() {
        val history = JumpHistory<Int>()
        assertThat(history.back(1)).isNull()
        assertThat(history.forward(1)).isNull()
    }

    @Test
    fun the_oldest_places_fall_off_past_the_limit() {
        val history = JumpHistory<Int>(limit = 2)
        history.record(1)
        history.record(2)
        history.record(3)
        assertThat(history.back(4)).isEqualTo(3)
        assertThat(history.back(3)).isEqualTo(2)
        assertThat(history.back(2)).isNull()
    }

    @Test
    fun clear_forgets_both_directions() {
        val history = JumpHistory<Int>()
        history.record(1)
        history.back(2)
        history.clear()
        assertThat(history.canGoBack).isFalse()
        assertThat(history.canGoForward).isFalse()
    }

    @Test
    fun a_limit_of_zero_is_refused() {
        assertThat(runCatching { JumpHistory<Int>(limit = 0) }.isFailure).isTrue()
    }
}
