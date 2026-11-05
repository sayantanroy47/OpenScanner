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
        coverAlone: Boolean = false,
    ) = ViewerLayout.build(
        mode = mode,
        pageCount = pages,
        sizeOf = { sizes[it] ?: letter },
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        zoom = zoom,
        coverAlone = coverAlone,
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
    fun at_fit_width_a_continuous_page_fills_the_viewport_inside_its_gutters() {
        val layout = build(PdfViewMode.CONTINUOUS)
        val first = layout.frames[0]
        // The page is the viewport less a gutter on each side, so nothing is clipped and the page sits centred.
        assertThat(first.width).isWithin(0.01f).of(viewportWidth - 2 * gap)
        assertThat(first.left).isWithin(0.01f).of(gap)
        assertThat(layout.contentWidth).isWithin(0.01f).of(viewportWidth)
        // The scale is the viewport less the two gutters, over the first page's width.
        assertThat(layout.pixelsPerPoint).isWithin(1e-4f).of((viewportWidth - 2 * gap) / letter.width)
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
        assertThat(layout.frames.first().width).isWithin(0.01f).of((viewportWidth - 2 * gap) * 2f)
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
    fun spread_with_the_cover_alone_puts_the_first_page_on_the_right_and_then_pairs() {
        val layout = build(PdfViewMode.SPREAD, pages = 5, coverAlone = true)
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
    fun spread_pairs_the_first_two_pages_by_default_with_page_one_on_the_left() {
        val layout = build(PdfViewMode.SPREAD, pages = 4)
        val byPage = layout.frames.associateBy { it.page }
        val centre = layout.contentWidth / 2f
        // Pages 0 and 1 share row 0: 0 on the left of the centre line, 1 on the right.
        assertThat(byPage.getValue(0).right).isLessThan(centre + 1f)
        assertThat(byPage.getValue(1).left).isGreaterThan(centre - 1f)
        assertThat(byPage.getValue(0).top).isWithin(0.01f).of(byPage.getValue(1).top)
        // Pages 2 and 3 share row 1, below row 0.
        assertThat(byPage.getValue(2).top).isGreaterThan(byPage.getValue(0).bottom - 1f)
        assertThat(byPage.getValue(3).top).isWithin(0.01f).of(byPage.getValue(2).top)
    }

    @Test
    fun spread_with_an_odd_page_count_leaves_the_last_page_alone_on_the_left() {
        val layout = build(PdfViewMode.SPREAD, pages = 3)
        val byPage = layout.frames.associateBy { it.page }
        val centre = layout.contentWidth / 2f
        assertThat(layout.frames.map { it.page }).containsExactly(0, 1, 2).inOrder()
        assertThat(byPage.getValue(2).top).isGreaterThan(byPage.getValue(0).bottom - 1f)
        assertThat(byPage.getValue(2).right).isLessThan(centre + 1f)
        assertThat(layout.frames.count { it.top == byPage.getValue(2).top }).isEqualTo(1)
    }

    @Test
    fun spread_with_the_cover_alone_and_an_odd_last_page_leaves_that_page_alone() {
        val layout = build(PdfViewMode.SPREAD, pages = 4, coverAlone = true)
        assertThat(layout.frames.map { it.page }).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(layout.frames.count { it.top == layout.frames.last().top }).isEqualTo(1)
    }

    @Test
    fun the_cover_alone_does_not_change_the_pages_of_a_single_page_or_continuous_layout() {
        val single = build(PdfViewMode.SINGLE_PAGE, pages = 3, coverAlone = true)
        assertThat(single.frames).isEqualTo(build(PdfViewMode.SINGLE_PAGE, pages = 3).frames)
        val continuous = build(PdfViewMode.CONTINUOUS, pages = 3, coverAlone = true)
        assertThat(continuous.frames).isEqualTo(build(PdfViewMode.CONTINUOUS, pages = 3).frames)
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
    /** The scale of a 400-point-wide viewport at fit-width for a 612-point page: 400 / 612 pixels a point. */
    private val fitWidthScale = 400f / 612f

    @Test
    fun a_tall_page_is_zoomed_out_until_its_whole_height_is_in_the_viewport() {
        // The page is 1200 points tall: at fit-width it is 784 pixels, taller than the 700 pixel viewport.
        val zoom = ViewerZoom.fitPage(viewportHeight = 700f, pageHeight = 1200f, pixelsPerPoint = fitWidthScale, zoom = 1f)!!

        assertThat(zoom).isWithin(0.001f).of(700f / (1200f * fitWidthScale))
        assertThat(1200f * fitWidthScale * zoom).isWithin(0.5f).of(700f)
    }

    @Test
    fun a_letter_page_is_whole_at_fit_width_so_fit_page_stays_there() {
        // 792 points tall is 517 pixels at fit-width, which is shorter than the viewport: nothing is zoomed in past fit-width.
        assertThat(ViewerZoom.fitPage(700f, 792f, fitWidthScale, 1f)).isEqualTo(1f)
    }

    @Test
    fun a_landscape_page_is_never_zoomed_in_past_its_width() {
        // 612 points tall on a 792 point wide page: the width limits the page, so fit page is fit-width.
        assertThat(ViewerZoom.fitPage(700f, 612f, 400f / 792f, 1f)).isEqualTo(1f)
    }

    @Test
    fun the_zoom_the_page_is_drawn_at_is_taken_out_of_the_scale() {
        // At 200 % the layout draws at twice the fit-width scale; fit page must give the same answer as at 100 %.
        val at100 = ViewerZoom.fitPage(700f, 1200f, fitWidthScale, 1f)
        val at200 = ViewerZoom.fitPage(700f, 1200f, fitWidthScale * 2f, 2f)

        assertThat(at200).isWithin(0.0001f).of(at100!!)
    }

    @Test
    fun a_page_too_tall_for_the_minimum_zoom_stops_at_the_minimum() {
        assertThat(ViewerZoom.fitPage(700f, 20_000f, fitWidthScale, 1f)).isEqualTo(ViewerZoom.MIN)
    }

    @Test
    fun fit_page_is_not_known_without_a_page_or_a_viewport() {
        assertThat(ViewerZoom.fitPage(700f, 0f, fitWidthScale, 1f)).isNull()
        assertThat(ViewerZoom.fitPage(0f, 1200f, fitWidthScale, 1f)).isNull()
        assertThat(ViewerZoom.fitPage(700f, 1200f, 0f, 1f)).isNull()
    }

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
    fun a_zoom_keeps_the_place_under_the_focus_on_a_long_document() {
        // The gaps between pages stay 16 px at every zoom, so a content point scaled from far down a long document drifts away from the
        // finger. Held as a place on its page, the point stays under the focus.
        val viewportWidth = 400f
        val viewportHeight = 700f
        val letter = PdfSize(612f, 792f)
        fun layoutAt(zoom: Float) =
            ViewerLayout.build(PdfViewMode.CONTINUOUS, 200, { letter }, viewportWidth, viewportHeight, zoom)
        val focusX = 120f
        val focusY = 300f
        val before = layoutAt(1f)
        val scroll = Scroll(20f, before.frames[150].top + 40f)
        val point = before.pagePointAt(scroll.x + focusX, scroll.y + focusY)!!
        assertThat(point.page).isEqualTo(150)

        val after = layoutAt(2f)
        val kept = after.scrollKeeping(point, focusX, focusY, viewportWidth, viewportHeight)!!
        val nowUnder = after.pagePointAt(kept.x + focusX, kept.y + focusY)!!
        assertThat(nowUnder.page).isEqualTo(150)
        assertThat(nowUnder.fx).isWithin(0.001f).of(point.fx)
        assertThat(nowUnder.fy).isWithin(0.001f).of(point.fy)

        // Scaling the content point itself lands two pages further on.
        val scaled = ViewerZoom.keepFocus(scroll, focusX, focusY, from = 1f, to = 2f)
        assertThat(after.pagePointAt(scaled.x + focusX, scaled.y + focusY)!!.page).isNotEqualTo(150)
    }

    @Test
    fun a_change_of_viewport_keeps_the_page_at_the_middle_of_it() {
        val letter = PdfSize(612f, 792f)
        val portrait = ViewerLayout.build(PdfViewMode.CONTINUOUS, 100, { letter }, 400f, 700f, 1f)
        val scroll = Scroll(0f, portrait.frames[42].top + 100f)
        // The middle of the portrait viewport: 350 px down, which is inside page 42.
        val middle = portrait.pagePointAt(scroll.x + 200f, scroll.y + 350f)!!
        assertThat(middle.page).isEqualTo(42)

        val landscape = ViewerLayout.build(PdfViewMode.CONTINUOUS, 100, { letter }, 700f, 400f, 1f)
        val kept = landscape.scrollKeeping(middle, 350f, 200f, 700f, 400f)!!
        val nowMiddle = landscape.pagePointAt(kept.x + 350f, kept.y + 200f)!!
        assertThat(nowMiddle.page).isEqualTo(42)
        assertThat(nowMiddle.fy).isWithin(0.001f).of(middle.fy)
    }

    @Test
    fun a_point_in_the_gap_beside_a_page_keeps_its_offset_from_that_page() {
        val layout = ViewerLayout.build(PdfViewMode.CONTINUOUS, 3, { PdfSize(612f, 792f) }, 400f, 700f, 1f)
        val gapY = layout.frames[0].bottom + ViewerLayout.GAP_PX / 2f
        val point = layout.pagePointAt(200f, gapY)!!
        // Just below page 0, so it is measured from page 0's foot: a fraction past 1 that a zoom carries over unchanged.
        assertThat(point.page).isEqualTo(0)
        assertThat(point.fy).isGreaterThan(1f)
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

    @Test
    fun a_search_step_keeps_one_place_per_page_not_one_per_hit() {
        val history = JumpHistory<ViewerPosition>()
        val onePerPage: (ViewerPosition, ViewerPosition) -> Boolean = { top, place -> top.page == place.page }
        history.record(ViewerPosition(0, 0f), onePerPage)
        history.record(ViewerPosition(3, 0.1f), onePerPage)
        history.record(ViewerPosition(3, 0.5f), onePerPage)
        history.record(ViewerPosition(3, 0.9f), onePerPage)

        assertThat(history.back(ViewerPosition(5, 0.2f))).isEqualTo(ViewerPosition(3, 0.1f))
        assertThat(history.back(ViewerPosition(3, 0.1f))).isEqualTo(ViewerPosition(0, 0f))
        assertThat(history.canGoBack).isFalse()
    }
}
