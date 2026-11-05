// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.datastore.annotation.AnnotationStyleSettings
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The pure parts of annotate mode: history, geometry, text choice, ink, remembered styles, tools and their settings. */
class AnnotateLogicTest {
    private fun rect(left: Float, top: Float, right: Float, bottom: Float) = PdfRect(left, top, right, bottom)

    private fun point(x: Float, y: Float) = PdfPoint(x, y)

    private fun annotation(
        kind: AnnotationKind,
        rect: PdfRect = PdfRect(0f, 0f, 10f, 10f),
        border: Float = 1f,
        vertices: List<PdfPoint> = emptyList(),
        strokes: List<List<PdfPoint>> = emptyList(),
        quads: List<PdfQuad> = emptyList(),
    ) = PdfAnnotation(
        id = 1,
        page = 0,
        kind = kind,
        rect = rect,
        borderWidth = border,
        vertices = vertices,
        strokes = strokes,
        quads = quads,
    )

    // ---- UndoHistory ----

    @Test
    fun a_new_history_can_neither_undo_nor_redo() {
        val history = UndoHistory<String>()
        assertThat(history.canUndo).isFalse()
        assertThat(history.canRedo).isFalse()
        assertThat(history.peekUndo()).isNull()
    }

    @Test
    fun recording_a_step_makes_it_undoable() {
        val history = UndoHistory<String>()
        history.record("a")
        assertThat(history.peekUndo()).isEqualTo("a")
        history.undone()
        assertThat(history.peekRedo()).isEqualTo("a")
        assertThat(history.canUndo).isFalse()
    }

    @Test
    fun redoing_moves_the_step_back_to_the_undo_side() {
        val history = UndoHistory<String>()
        history.record("a")
        history.undone()
        history.redone()
        assertThat(history.canUndo).isTrue()
        assertThat(history.canRedo).isFalse()
    }

    @Test
    fun the_history_forgets_the_oldest_step_beyond_its_limit() {
        val history = UndoHistory<Int>(limit = 3)
        (1..5).forEach { history.record(it) }
        assertThat(history.undoCount).isEqualTo(3)
        assertThat(history.peekUndo()).isEqualTo(5)
        history.undone()
        history.undone()
        history.undone()
        assertThat(history.canUndo).isFalse()
    }

    @Test
    fun the_default_limit_is_at_least_the_fifty_steps_the_requirement_names() {
        assertThat(ANNOTATE_UNDO_STEPS).isAtLeast(50)
        val history = UndoHistory<Int>()
        repeat(ANNOTATE_UNDO_STEPS + 10) { history.record(it) }
        assertThat(history.undoCount).isEqualTo(ANNOTATE_UNDO_STEPS)
    }

    @Test
    fun recording_clears_the_redo_side() {
        val history = UndoHistory<String>()
        history.record("a")
        history.undone()
        history.record("b")
        assertThat(history.canRedo).isFalse()
    }

    @Test
    fun undone_and_redone_do_nothing_when_there_is_nothing_to_move() {
        val history = UndoHistory<String>()
        history.undone()
        history.redone()
        assertThat(history.canUndo).isFalse()
        assertThat(history.canRedo).isFalse()
    }

    @Test
    fun a_zero_limit_is_refused() {
        val refused = runCatching { UndoHistory<String>(limit = 0) }
        assertThat(refused.isFailure).isTrue()
    }

    @Test
    fun clearing_empties_both_sides() {
        val history = UndoHistory<String>()
        history.record("a")
        history.record("b")
        history.undone()
        history.clear()
        assertThat(history.canUndo).isFalse()
        assertThat(history.canRedo).isFalse()
    }

    // ---- AnnotateGeometry ----

    @Test
    fun a_drag_gives_a_box_whichever_corner_it_started_from() {
        assertThat(AnnotateGeometry.normalized(point(90f, 80f), point(20f, 30f))).isEqualTo(rect(20f, 30f, 90f, 80f))
        assertThat(AnnotateGeometry.normalized(point(20f, 30f), point(90f, 80f))).isEqualTo(rect(20f, 30f, 90f, 80f))
    }

    @Test
    fun padding_grows_a_box_on_every_side() {
        assertThat(AnnotateGeometry.padded(rect(10f, 10f, 20f, 20f), 2f)).isEqualTo(rect(8f, 8f, 22f, 22f))
    }

    @Test
    fun the_bounds_of_ink_include_half_its_border_and_a_margin() {
        val ink = annotation(
            AnnotationKind.INK,
            border = 4f,
            strokes = listOf(listOf(point(10f, 10f), point(30f, 40f))),
        )
        // Half the border (2) on every side; ink has no arrow head to allow for.
        assertThat(AnnotateGeometry.boundsOf(ink)).isEqualTo(rect(8f, 8f, 32f, 42f))
    }

    @Test
    fun the_bounds_of_a_markup_are_its_quads() {
        val quad = PdfQuad(point(5f, 5f), point(25f, 5f), point(5f, 15f), point(25f, 15f))
        val markup = annotation(AnnotationKind.HIGHLIGHT, quads = listOf(quad))
        assertThat(AnnotateGeometry.boundsOf(markup)).isEqualTo(rect(5f, 5f, 25f, 15f))
    }

    @Test
    fun a_shape_without_geometry_is_bounded_by_its_rectangle() {
        val box = annotation(AnnotationKind.RECTANGLE, rect = rect(1f, 2f, 3f, 4f))
        assertThat(AnnotateGeometry.boundsOf(box)).isEqualTo(rect(1f, 2f, 3f, 4f))
    }

    @Test
    fun the_bounds_of_points_of_nothing_are_empty() {
        assertThat(AnnotateGeometry.boundsOfPoints(emptyList()).isEmpty).isTrue()
    }

    @Test
    fun a_point_on_an_ink_stroke_touches_it_and_one_far_away_does_not() {
        val ink = annotation(AnnotationKind.INK, border = 2f, strokes = listOf(listOf(point(0f, 0f), point(100f, 0f))))
        assertThat(AnnotateGeometry.touches(ink, point(50f, 3f))).isTrue()
        assertThat(AnnotateGeometry.touches(ink, point(50f, 40f))).isFalse()
    }

    @Test
    fun a_line_is_touched_along_its_length_only() {
        val line = annotation(AnnotationKind.LINE, vertices = listOf(point(0f, 0f), point(50f, 50f)))
        assertThat(AnnotateGeometry.touches(line, point(25f, 25f))).isTrue()
        assertThat(AnnotateGeometry.touches(line, point(50f, 0f))).isFalse()
    }

    @Test
    fun a_polygon_is_touched_along_its_closing_edge() {
        val triangle = annotation(
            AnnotationKind.POLYGON,
            vertices = listOf(point(0f, 0f), point(100f, 0f), point(0f, 100f)),
        )
        // The closing edge runs from (0, 100) back to (0, 0): along x = 0.
        assertThat(AnnotateGeometry.touches(triangle, point(0f, 50f))).isTrue()
    }

    @Test
    fun an_ellipse_is_touched_inside_its_curve_and_not_at_its_corner() {
        val oval = annotation(AnnotationKind.ELLIPSE, rect = rect(0f, 0f, 100f, 50f))
        assertThat(AnnotateGeometry.touches(oval, point(50f, 25f), slop = 0f)).isTrue()
        assertThat(AnnotateGeometry.touches(oval, point(2f, 2f), slop = 0f)).isFalse()
    }

    @Test
    fun a_box_is_touched_inside_it_and_within_the_slop_outside_it() {
        val box = annotation(AnnotationKind.RECTANGLE, rect = rect(10f, 10f, 20f, 20f))
        assertThat(AnnotateGeometry.touches(box, point(15f, 15f))).isTrue()
        assertThat(AnnotateGeometry.touches(box, point(25f, 15f), slop = 8f)).isTrue()
        assertThat(AnnotateGeometry.touches(box, point(40f, 15f), slop = 8f)).isFalse()
    }

    @Test
    fun the_annotation_drawn_on_top_wins_when_two_are_touched() {
        val lower = annotation(AnnotationKind.RECTANGLE, rect = rect(0f, 0f, 100f, 100f)).copy(id = 1)
        val upper = annotation(AnnotationKind.NOTE, rect = rect(40f, 40f, 60f, 60f)).copy(id = 2)
        assertThat(AnnotateGeometry.topmostAt(listOf(lower, upper), point(50f, 50f))?.id).isEqualTo(2)
        assertThat(AnnotateGeometry.topmostAt(listOf(lower, upper), point(500f, 50f))).isNull()
    }

    @Test
    fun the_resize_handle_is_the_bottom_right_corner() {
        val box = rect(10f, 10f, 100f, 60f)
        assertThat(AnnotateGeometry.isOnResizeHandle(box, point(100f, 60f))).isTrue()
        assertThat(AnnotateGeometry.isOnResizeHandle(box, point(10f, 10f))).isFalse()
    }

    @Test
    fun a_resized_box_never_gets_smaller_than_the_minimum() {
        val box = rect(10f, 10f, 100f, 60f)
        val shrunk = AnnotateGeometry.resizedTo(box, point(11f, 11f))
        assertThat(shrunk.width).isAtLeast(AnnotateGeometry.MIN_SIZE)
        assertThat(shrunk.height).isAtLeast(AnnotateGeometry.MIN_SIZE)
        assertThat(AnnotateGeometry.resizedTo(box, point(150f, 90f))).isEqualTo(rect(10f, 10f, 150f, 90f))
    }

    @Test
    fun the_distance_to_a_segment_is_to_its_nearest_point_even_past_the_ends() {
        assertThat(AnnotateGeometry.segmentDistance(point(0f, 0f), point(10f, 0f), point(13f, 4f))).isWithin(1e-5f).of(5f)
        assertThat(AnnotateGeometry.segmentDistance(point(5f, 5f), point(5f, 5f), point(8f, 9f))).isWithin(1e-5f).of(5f)
    }

    @Test
    fun a_moved_annotation_keeps_its_shape_and_moves_every_place_its_geometry_is() {
        val ink = annotation(
            AnnotationKind.INK,
            rect = rect(0f, 0f, 10f, 10f),
            strokes = listOf(listOf(point(1f, 1f), point(2f, 2f))),
        )
        val moved = ink.movedBy(5f, -3f)
        assertThat(moved.rect).isEqualTo(rect(5f, -3f, 15f, 7f))
        assertThat(moved.strokes.single()).containsExactly(point(6f, -2f), point(7f, -1f)).inOrder()
    }

    // ---- AnnotateTextSelection ----

    private fun text(line: String): PdfTextQuads {
        val codes = line.codePoints().toArray() + PdfTextQuads.NEWLINE
        val quads = FloatArray(codes.size * 8)
        codes.indices.forEach { index ->
            val left = index * 10f
            val top = 0f
            val at = 8 * index
            quads.setAll(at, floatArrayOf(left, top, left + 10f, top, left, top + 12f, left + 10f, top + 12f))
        }
        return PdfTextQuads(codes, quads)
    }

    private fun FloatArray.setAll(at: Int, values: FloatArray) {
        values.forEachIndexed { offset, value -> this[at + offset] = value }
    }

    /** The characters of [this] followed by those of [other], as one page. */
    private operator fun PdfTextQuads.plus(other: PdfTextQuads): PdfTextQuads =
        PdfTextQuads(codePoints + other.codePoints, quads + other.quads)

    @Test
    fun the_nearest_character_is_the_one_under_the_point() {
        val page = text("hello")
        assertThat(AnnotateTextSelection.nearestCharacter(page, point(25f, 5f))).isEqualTo(2)
    }

    @Test
    fun a_point_beside_the_text_takes_the_nearest_character() {
        val page = text("hello")
        assertThat(AnnotateTextSelection.nearestCharacter(page, point(500f, 5f))).isEqualTo(4)
    }

    @Test
    fun a_page_with_no_characters_has_no_nearest_character() {
        assertThat(AnnotateTextSelection.nearestCharacter(PdfTextQuads.EMPTY, point(1f, 1f))).isNull()
    }

    @Test
    fun a_selection_is_one_quad_per_line_from_the_first_character_to_the_last() {
        val page = text("hello")
        val quads = AnnotateTextSelection.quadsBetween(page, 1, 3)
        assertThat(quads).hasSize(1)
        assertThat(quads.single().upperLeft).isEqualTo(point(10f, 0f))
        assertThat(quads.single().lowerRight).isEqualTo(point(40f, 12f))
    }

    @Test
    fun a_selection_made_backwards_is_the_same_selection() {
        val page = text("hello")
        assertThat(AnnotateTextSelection.quadsBetween(page, 3, 1)).isEqualTo(AnnotateTextSelection.quadsBetween(page, 1, 3))
    }

    @Test
    fun a_selection_that_crosses_a_line_break_is_one_quad_per_line() {
        val page = text("ab") + text("cd")
        // "ab", newline, "cd", newline: the selection from b to c crosses the break.
        val quads = AnnotateTextSelection.quadsBetween(page, 1, 4)
        assertThat(quads).hasSize(2)
    }

    @Test
    fun spaces_at_the_ends_of_a_line_are_left_out_of_its_quad() {
        val page = text(" hi ")
        val quads = AnnotateTextSelection.quadsBetween(page, 0, 3)
        assertThat(quads).hasSize(1)
        assertThat(quads.single().upperLeft).isEqualTo(point(10f, 0f))
        assertThat(quads.single().lowerRight).isEqualTo(point(30f, 12f))
    }

    @Test
    fun a_selection_of_only_spaces_adds_nothing() {
        assertThat(AnnotateTextSelection.quadsBetween(text("   "), 0, 2)).isEmpty()
    }

    @Test
    fun a_selection_on_a_page_with_no_text_adds_nothing() {
        assertThat(AnnotateTextSelection.quadsBetween(PdfTextQuads.EMPTY, 0, 3)).isEmpty()
    }

    // ---- InkStroke and pressure ----

    @Test
    fun a_point_too_close_to_the_last_is_not_kept() {
        val stroke = InkStroke()
        assertThat(stroke.add(point(0f, 0f), 1f)).isTrue()
        assertThat(stroke.add(point(0.1f, 0.1f), 1f)).isFalse()
        assertThat(stroke.add(point(5f, 0f), 1f)).isTrue()
        assertThat(stroke.size).isEqualTo(2)
    }

    @Test
    fun the_points_taken_before_a_move_do_not_change_when_the_stroke_grows() {
        val stroke = InkStroke()
        stroke.add(point(0f, 0f), 1f)
        val before = stroke.points()
        stroke.add(point(5f, 0f), 1f)
        assertThat(before).containsExactly(point(0f, 0f))
        assertThat(stroke.points()).isNotEqualTo(before)
        assertThat(stroke.points()).containsExactly(point(0f, 0f), point(5f, 0f)).inOrder()
    }

    @Test
    fun the_mean_pressure_is_the_average_of_the_points() {
        val stroke = InkStroke()
        stroke.add(point(0f, 0f), 0.2f)
        stroke.add(point(10f, 0f), 0.6f)
        assertThat(stroke.meanPressure()).isWithin(1e-5f).of(0.4f)
    }

    @Test
    fun a_stroke_with_no_pressure_recorded_is_at_full_pressure() {
        assertThat(InkStroke().meanPressure()).isEqualTo(1f)
    }

    @Test
    fun pressure_outside_zero_to_one_is_clamped_when_recorded() {
        val stroke = InkStroke()
        stroke.add(point(0f, 0f), 3f)
        assertThat(stroke.meanPressure()).isEqualTo(1f)
    }

    @Test
    fun a_finger_or_mouse_always_draws_at_the_chosen_width() {
        assertThat(penWidth(4f, pressure = 0f, stylus = false)).isEqualTo(4f)
        assertThat(penWidth(4f, pressure = 1f, stylus = false)).isEqualTo(4f)
    }

    @Test
    fun a_stylus_draws_lighter_at_a_light_touch_and_heavier_at_a_firm_one() {
        val light = penWidth(4f, pressure = 0.1f, stylus = true)
        val firm = penWidth(4f, pressure = 0.9f, stylus = true)
        assertThat(light).isLessThan(firm)
        assertThat(light).isAtLeast(2f)
        assertThat(firm).isAtMost(6f)
    }

    // ---- RecentStyles ----

    @Test
    fun the_palette_starts_with_six_colours_and_three_widths() {
        val styles = RecentStyles()
        assertThat(styles.colors).hasSize(RecentStyles.MAX_COLORS)
        assertThat(styles.widths).hasSize(RecentStyles.MAX_WIDTHS)
    }

    @Test
    fun a_colour_used_moves_to_the_front_without_repeating() {
        val styles = RecentStyles()
        val picked = styles.colors[3]
        val next = styles.withColor(picked)
        assertThat(next.colors.first()).isEqualTo(picked)
        assertThat(next.colors.count { it == picked }).isEqualTo(1)
        assertThat(next.colors).hasSize(RecentStyles.MAX_COLORS)
    }

    @Test
    fun only_the_last_six_colours_are_remembered() {
        var styles = RecentStyles(colors = emptyList())
        (0 until 9).forEach { index -> styles = styles.withColor(PdfColor(index / 10f, 0f, 0f)) }
        assertThat(styles.colors).hasSize(RecentStyles.MAX_COLORS)
        assertThat(styles.colors.first().red).isWithin(1e-5f).of(0.8f)
    }

    @Test
    fun a_width_used_is_remembered_first_and_the_list_is_capped() {
        var styles = RecentStyles()
        styles = styles.withWidth(9f)
        assertThat(styles.widths.first()).isEqualTo(9f)
        assertThat(styles.widths).hasSize(RecentStyles.MAX_WIDTHS)
        styles = styles.withWidth(RecentStyles.DEFAULT_WIDTHS[2])
        assertThat(styles.widths.first()).isEqualTo(RecentStyles.DEFAULT_WIDTHS[2])
        assertThat(styles.widths.count { it == RecentStyles.DEFAULT_WIDTHS[2] }).isEqualTo(1)
    }

    // ---- Settings conversion ----

    @Test
    fun a_hex_colour_reads_back_as_the_same_colour() {
        val color = colorFromHex("2168D3")!!
        assertThat(hexOf(color)).isEqualTo("2168D3")
    }

    @Test
    fun a_colour_that_is_not_six_hex_digits_is_not_a_colour() {
        assertThat(colorFromHex("12345")).isNull()
        assertThat(colorFromHex("GG0000")).isNull()
        assertThat(colorFromHex("+00FF00")).isNull()
        assertThat(colorFromHex("-00FF00")).isNull()
    }

    @Test
    fun settings_with_bad_colours_and_widths_fall_back_to_the_palette_and_keep_the_good_ones() {
        val styles = AnnotationStyleSettings(colors = listOf("BAD", "FF0000"), widths = listOf(-1f, 4f, 4f)).toRecentStyles()
        assertThat(styles.colors).hasSize(1)
        assertThat(hexOf(styles.colors.single())).isEqualTo("FF0000")
        assertThat(styles.widths).containsExactly(4f)
    }

    @Test
    fun empty_settings_read_as_the_starting_palette() {
        val styles = AnnotationStyleSettings(colors = emptyList(), widths = emptyList()).toRecentStyles()
        assertThat(styles.colors).isEqualTo(RecentStyles.DEFAULT_COLORS)
        assertThat(styles.widths).isEqualTo(RecentStyles.DEFAULT_WIDTHS)
    }

    @Test
    fun recent_styles_saved_as_settings_read_back_the_same() {
        val styles = RecentStyles().withColor(PdfColor(1f, 0f, 0f)).withWidth(9f)
        val back = styles.toSettings().toRecentStyles()
        assertThat(back.colors.first()).isEqualTo(PdfColor(1f, 0f, 0f))
        assertThat(back.widths.first()).isEqualTo(9f)
    }

    @Test
    fun the_default_settings_hold_the_same_palette_as_the_viewer_starts_with() {
        assertThat(AnnotationStyleSettings.DEFAULT_COLORS).hasSize(RecentStyles.MAX_COLORS)
        assertThat(AnnotationStyleSettings.DEFAULT_WIDTHS).isEqualTo(RecentStyles.DEFAULT_WIDTHS)
    }

    // ---- Tools ----

    @Test
    fun each_tool_writes_the_annotation_kind_it_names() {
        assertThat(AnnotateTool.HIGHLIGHT.kind).isEqualTo(AnnotationKind.HIGHLIGHT)
        assertThat(AnnotateTool.STRIKE_OUT.kind).isEqualTo(AnnotationKind.STRIKE_OUT)
        assertThat(AnnotateTool.HIGHLIGHTER.kind).isEqualTo(AnnotationKind.INK)
        assertThat(AnnotateTool.ARROW.kind).isEqualTo(AnnotationKind.LINE)
        assertThat(AnnotateTool.TEXT.kind).isEqualTo(AnnotationKind.FREE_TEXT)
        assertThat(AnnotateTool.NOTE.kind).isEqualTo(AnnotationKind.NOTE)
    }

    @Test
    fun the_eraser_and_the_selection_write_nothing() {
        assertThat(AnnotateTool.ERASER.kind).isNull()
        assertThat(AnnotateTool.SELECT.kind).isNull()
    }

    @Test
    fun only_the_arrow_tool_ends_its_line_with_an_arrow() {
        assertThat(AnnotateTool.ARROW.lineEnding).isEqualTo(PdfLineEnding.OPEN_ARROW)
        assertThat(AnnotateTool.LINE.lineEnding).isEqualTo(PdfLineEnding.NONE)
    }

    @Test
    fun the_freehand_highlighter_is_translucent_and_the_pen_is_not() {
        assertThat(AnnotateTool.HIGHLIGHTER.opacity).isLessThan(1f)
        assertThat(AnnotateTool.INK.opacity).isEqualTo(1f)
    }

    @Test
    fun the_text_markup_tools_take_text_and_the_shapes_are_resizable_where_they_should_be() {
        assertThat(AnnotateTool.UNDERLINE.isTextMarkup).isTrue()
        assertThat(AnnotateTool.INK.isTextMarkup).isFalse()
        assertThat(AnnotateTool.RECTANGLE.isResizable).isTrue()
        assertThat(AnnotateTool.LINE.isResizable).isFalse()
    }

    @Test
    fun a_text_annotation_kind_knows_its_pdf_number() {
        assertThat(AnnotationKind.fromPdfType(AnnotationKind.INK.pdfType)).isEqualTo(AnnotationKind.INK)
        assertThat(AnnotationKind.fromPdfType(1)).isEqualTo(AnnotationKind.LINK)
    }
}
