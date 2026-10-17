// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The annotate session against an in-memory document that keeps the same contract as the native one: ids are assigned on add,
 * an update or removal of an annotation that is not there is refused, and a save clears the unsaved flag.
 */
class AnnotateSessionTest {
    /** An in-memory document. [refuseAdds] makes every add throw, the way MuPDF refuses a write it cannot make. */
    private class FakeAnnotations(
        private val pages: MutableMap<Int, MutableList<PdfAnnotation>> = mutableMapOf(),
        var refuseAdds: Boolean = false,
        val text: MutableMap<Int, PdfTextQuads> = mutableMapOf(),
    ) : PdfAnnotationDocument {
        var nextId = 10
        var dirty = false
        var saves = 0
        var failSave = false

        /** The add call (counted from zero) that is refused once, and the calls made so far. */
        var refuseAddAt: Int? = null
        private var addCalls = 0

        fun all(): List<PdfAnnotation> = pages.values.flatten()

        fun on(page: Int): List<PdfAnnotation> = pages[page].orEmpty()

        override suspend fun annotations(page: Int): List<PdfAnnotation> = on(page).toList()

        override suspend fun add(annotation: PdfAnnotation): PdfAnnotation {
            val call = addCalls++
            if (refuseAdds || call == refuseAddAt) throw PdfAnnotationException("refused")
            val written = annotation.withId(nextId++)
            pages.getOrPut(annotation.page) { mutableListOf() }.add(written)
            dirty = true
            return written
        }

        override suspend fun update(annotation: PdfAnnotation): Boolean {
            val list = pages[annotation.page] ?: return false
            val at = list.indexOfFirst { it.id == annotation.id }
            if (at < 0) return false
            list[at] = annotation
            dirty = true
            return true
        }

        override suspend fun remove(page: Int, id: Int): Boolean {
            val removed = pages[page]?.removeAll { it.id == id } ?: false
            if (removed) dirty = true
            return removed
        }

        override suspend fun textQuads(page: Int): PdfTextQuads = text[page] ?: PdfTextQuads.EMPTY

        override suspend fun hasUnsavedChanges(): Boolean = dirty

        override suspend fun save(): Boolean {
            if (failSave) throw PdfAnnotationException("read only")
            if (!dirty) return false
            saves++
            dirty = false
            return true
        }
    }

    /** The characters "hello world" on page 0, each ten points wide, twelve points high, on one line. */
    private fun helloWorld(): PdfTextQuads {
        val text = "hello world"
        val codes = text.codePoints().toArray() + PdfTextQuads.NEWLINE
        val quads = FloatArray(codes.size * 8)
        codes.indices.forEach { index ->
            val left = index * 10f
            val at = 8 * index
            quads[at] = left
            quads[at + 1] = 0f
            quads[at + 2] = left + 10f
            quads[at + 3] = 0f
            quads[at + 4] = left
            quads[at + 5] = 12f
            quads[at + 6] = left + 10f
            quads[at + 7] = 12f
        }
        return PdfTextQuads(codes, quads)
    }

    private class Harness(
        val document: FakeAnnotations,
        val session: AnnotateSession,
        val written: MutableList<Int>,
        val styles: MutableList<RecentStyles>,
    )

    private fun TestScope.harness(
        document: FakeAnnotations = FakeAnnotations(),
    ): Harness {
        val written = mutableListOf<Int>()
        val styles = mutableListOf<RecentStyles>()
        val session = AnnotateSession(
            document = document,
            scope = backgroundScope,
            pageCount = 2,
            styles = RecentStyles(),
            onStylesChanged = { styles += it },
            onPageWritten = { written += it },
        )
        return Harness(document, session, written, styles)
    }

    private fun AnnotateSession.stroke(page: Int, from: PdfPoint, to: PdfPoint, pressure: Float = 1f) {
        onAction(AnnotateAction.Press(page, from, pressure, stylus = false))
        onAction(AnnotateAction.Drag(page, to, pressure))
        onAction(AnnotateAction.Release(page, to))
    }

    private fun AnnotateSession.tool(tool: AnnotateTool) {
        onAction(AnnotateAction.SelectTool(tool))
    }

    private fun AnnotateSession.on() {
        onAction(AnnotateAction.Activate(true))
    }

    @Test
    fun activating_turns_annotate_mode_on() = runTest {
        val h = harness()
        h.session.on()
        advanceUntilIdle()
        assertThat(h.session.state.value.active).isTrue()
    }

    @Test
    fun an_ink_stroke_is_written_as_one_ink_annotation_and_the_page_is_redrawn() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        advanceUntilIdle()
        val ink = h.document.on(0).single()
        assertThat(ink.kind).isEqualTo(AnnotationKind.INK)
        assertThat(ink.strokes).hasSize(1)
        assertThat(h.written).containsExactly(0)
        assertThat(h.session.state.value.unsaved).isTrue()
        assertThat(h.session.state.value.canUndo).isTrue()
        assertThat(h.session.state.value.draft).isNull()
    }

    @Test
    fun a_tap_with_the_pen_makes_a_dot_that_still_has_two_points() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(30f, 30f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(30f, 30f)))
        advanceUntilIdle()
        val ink = h.document.on(0).single()
        assertThat(ink.strokes.single()).hasSize(2)
    }

    @Test
    fun undo_removes_the_stroke_and_redo_brings_it_back_under_a_new_id() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        advanceUntilIdle()
        val firstId = h.document.on(0).single().id

        h.session.onAction(AnnotateAction.Undo)
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.canRedo).isTrue()

        h.session.onAction(AnnotateAction.Redo)
        advanceUntilIdle()
        val again = h.document.on(0).single()
        assertThat(again.kind).isEqualTo(AnnotationKind.INK)
        assertThat(again.id).isNotEqualTo(firstId)
        assertThat(h.session.state.value.canRedo).isFalse()
    }

    @Test
    fun a_new_change_after_an_undo_drops_what_could_have_been_redone() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        advanceUntilIdle()
        h.session.onAction(AnnotateAction.Undo)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(150f, 150f))
        advanceUntilIdle()
        assertThat(h.session.state.value.canRedo).isFalse()
    }

    @Test
    fun the_history_keeps_fifty_steps_and_no_more() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        repeat(55) { index ->
            val x = (index % 10) * 20f
            h.session.stroke(0, PdfPoint(x, 10f), PdfPoint(x + 10f, 30f))
        }
        advanceUntilIdle()
        assertThat(h.document.on(0)).hasSize(55)
        var undone = 0
        while (h.session.state.value.canUndo) {
            h.session.onAction(AnnotateAction.Undo)
            advanceUntilIdle()
            undone++
        }
        assertThat(undone).isEqualTo(ANNOTATE_UNDO_STEPS)
        assertThat(h.document.on(0)).hasSize(5)
    }

    @Test
    fun a_shape_dragged_less_than_the_minimum_is_not_written() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(11f, 11f))
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.canUndo).isFalse()
    }

    @Test
    fun a_rectangle_is_written_with_the_drag_as_its_box_whichever_way_it_was_drawn() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(90f, 80f), PdfPoint(20f, 30f))
        advanceUntilIdle()
        val box = h.document.on(0).single()
        assertThat(box.kind).isEqualTo(AnnotationKind.RECTANGLE)
        assertThat(box.rect).isEqualTo(PdfRect(20f, 30f, 90f, 80f))
        assertThat(box.borderWidth).isEqualTo(h.session.state.value.width)
    }

    @Test
    fun an_arrow_is_a_line_with_an_open_arrow_at_its_end() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.ARROW)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(90f, 60f))
        advanceUntilIdle()
        val arrow = h.document.on(0).single()
        assertThat(arrow.kind).isEqualTo(AnnotationKind.LINE)
        assertThat(arrow.lineEnding).isEqualTo(PdfLineEnding.OPEN_ARROW)
        assertThat(arrow.vertices).hasSize(2)
    }

    @Test
    fun a_plain_line_has_no_ending() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.LINE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(90f, 60f))
        advanceUntilIdle()
        assertThat(h.document.on(0).single().lineEnding).isEqualTo(PdfLineEnding.NONE)
    }

    @Test
    fun a_tap_with_the_note_tool_asks_for_its_text_and_confirming_writes_it() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.NOTE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(40f, 50f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(40f, 50f)))
        advanceUntilIdle()
        val pending = h.session.state.value.pending
        assertThat(pending).isNotNull()
        assertThat(pending!!.kind).isEqualTo(AnnotationKind.NOTE)
        assertThat(pending.rect.left).isEqualTo(40f)

        h.session.onAction(AnnotateAction.TextChanged("Check the date"))
        h.session.onAction(AnnotateAction.ConfirmText)
        advanceUntilIdle()
        val note = h.document.on(0).single()
        assertThat(note.kind).isEqualTo(AnnotationKind.NOTE)
        assertThat(note.contents).isEqualTo("Check the date")
        assertThat(h.session.state.value.pending).isNull()
    }

    @Test
    fun confirming_an_empty_note_writes_nothing() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.NOTE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(40f, 50f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(40f, 50f)))
        h.session.onAction(AnnotateAction.TextChanged("   "))
        h.session.onAction(AnnotateAction.ConfirmText)
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun a_text_box_dragged_out_takes_its_box_and_a_tap_takes_the_default_size() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.TEXT)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(210f, 80f))
        advanceUntilIdle()
        assertThat(h.session.state.value.pending!!.rect).isEqualTo(PdfRect(10f, 10f, 210f, 80f))
        h.session.onAction(AnnotateAction.DismissText)

        h.session.onAction(AnnotateAction.Press(0, PdfPoint(30f, 30f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(30f, 30f)))
        advanceUntilIdle()
        val rect = h.session.state.value.pending!!.rect
        assertThat(rect.width).isEqualTo(AnnotateGeometry.DEFAULT_TEXT_WIDTH)
        assertThat(rect.height).isEqualTo(AnnotateGeometry.DEFAULT_TEXT_HEIGHT)
    }

    @Test
    fun a_highlight_covers_the_characters_between_the_press_and_the_drag() = runTest {
        val document = FakeAnnotations(text = mutableMapOf(0 to helloWorld()))
        val h = harness(document)
        h.session.on()
        h.session.tool(AnnotateTool.HIGHLIGHT)
        // Press on the first letter, drag to the fifth: "hello".
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(2f, 6f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(42f, 6f), 1f))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(42f, 6f)))
        advanceUntilIdle()
        val highlight = document.on(0).single()
        assertThat(highlight.kind).isEqualTo(AnnotationKind.HIGHLIGHT)
        assertThat(highlight.quads).hasSize(1)
        assertThat(highlight.opacity).isWithin(1e-6f).of(AnnotateTool.HIGHLIGHT_OPACITY)
        assertThat(highlight.rect.right).isWithin(1e-6f).of(50f)
    }

    @Test
    fun a_press_that_is_not_on_text_starts_no_markup() = runTest {
        val h = harness(FakeAnnotations(text = mutableMapOf(0 to PdfTextQuads.EMPTY)))
        h.session.on()
        h.session.tool(AnnotateTool.UNDERLINE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(2f, 6f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(2f, 6f)))
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun a_selected_annotation_moves_by_the_drag_and_the_move_can_be_undone() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        advanceUntilIdle()
        val original = h.document.on(0).single()

        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(150f, 140f), 1f, stylus = true))
        advanceUntilIdle()
        assertThat(h.session.state.value.selection?.id).isEqualTo(original.id)
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(170f, 150f), 1f))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(170f, 150f)))
        advanceUntilIdle()
        assertThat(h.document.on(0).single().rect).isEqualTo(PdfRect(120f, 110f, 220f, 190f))

        h.session.onAction(AnnotateAction.Undo)
        advanceUntilIdle()
        assertThat(h.document.on(0).single().rect).isEqualTo(original.rect)
    }

    @Test
    fun a_press_on_empty_page_clears_the_selection() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(150f, 140f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(150f, 140f)))
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(5f, 5f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(5f, 5f)))
        advanceUntilIdle()
        assertThat(h.session.state.value.selection).isNull()
    }

    @Test
    fun the_resize_handle_of_a_selected_box_changes_its_corner() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(150f, 140f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(150f, 140f)))
        advanceUntilIdle()
        // The handle is at the bottom-right corner (200, 180).
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(200f, 180f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(260f, 220f), 1f))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(260f, 220f)))
        advanceUntilIdle()
        assertThat(h.document.on(0).single().rect).isEqualTo(PdfRect(100f, 100f, 260f, 220f))
    }

    @Test
    fun the_eraser_removes_what_it_passes_over_and_undo_brings_it_back() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        h.session.tool(AnnotateTool.ERASER)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(100f, 140f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(100f, 140f)))
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()

        h.session.onAction(AnnotateAction.Undo)
        advanceUntilIdle()
        assertThat(h.document.on(0).single().kind).isEqualTo(AnnotationKind.RECTANGLE)
    }

    @Test
    fun delete_removes_the_selected_annotation() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(150f, 140f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(150f, 140f)))
        h.session.onAction(AnnotateAction.DeleteSelection)
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.selection).isNull()
    }

    @Test
    fun a_refused_write_changes_nothing_and_says_so() = runTest {
        val h = harness(FakeAnnotations(refuseAdds = true))
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.WRITE_REFUSED)
        assertThat(h.session.state.value.canUndo).isFalse()
    }

    @Test
    fun saving_writes_the_changes_and_clears_the_unsaved_flag() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.onAction(AnnotateAction.Save)
        advanceUntilIdle()
        assertThat(h.document.saves).isEqualTo(1)
        assertThat(h.session.state.value.unsaved).isFalse()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.SAVED)
    }

    @Test
    fun saving_with_nothing_changed_says_there_is_nothing_to_save() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.Save)
        advanceUntilIdle()
        assertThat(h.document.saves).isEqualTo(0)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.NOTHING_TO_SAVE)
    }

    @Test
    fun a_failed_save_keeps_the_changes_unsaved_and_says_so() = runTest {
        val document = FakeAnnotations()
        document.failSave = true
        val h = harness(document)
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.onAction(AnnotateAction.Save)
        advanceUntilIdle()
        assertThat(h.session.state.value.unsaved).isTrue()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.SAVE_FAILED)
    }

    @Test
    fun leaving_annotate_mode_saves_quietly_and_closes_the_panels() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.onAction(AnnotateAction.ShowList(true))
        advanceUntilIdle()
        h.session.onAction(AnnotateAction.Activate(false))
        advanceUntilIdle()
        assertThat(h.document.saves).isEqualTo(1)
        assertThat(h.session.state.value.active).isFalse()
        assertThat(h.session.state.value.listOpen).isFalse()
        assertThat(h.session.state.value.message).isNull()
    }

    @Test
    fun finish_writes_what_is_unsaved_when_the_viewer_closes() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        advanceUntilIdle()
        h.session.finish()
        assertThat(h.document.saves).isEqualTo(1)
    }

    @Test
    fun the_list_holds_every_annotation_of_every_page() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.stroke(1, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.onAction(AnnotateAction.ShowList(true))
        advanceUntilIdle()
        assertThat(h.session.state.value.listed.map { it.page }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun a_selected_annotation_takes_the_colour_that_is_picked_and_the_palette_remembers_it() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(150f, 140f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(150f, 140f)))
        val red = PdfColor(1f, 0f, 0f)
        h.session.onAction(AnnotateAction.SetColor(red))
        advanceUntilIdle()
        assertThat(h.document.on(0).single().color).isEqualTo(red)
        assertThat(h.session.state.value.recent.colors.first()).isEqualTo(red)
        assertThat(h.styles.last().colors.first()).isEqualTo(red)
    }

    @Test
    fun editing_a_note_rewrites_its_contents() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.NOTE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(40f, 50f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(40f, 50f)))
        h.session.onAction(AnnotateAction.TextChanged("first"))
        h.session.onAction(AnnotateAction.ConfirmText)
        h.session.tool(AnnotateTool.SELECT)
        advanceUntilIdle()
        val note = h.document.on(0).single()
        h.session.onAction(AnnotateAction.Select(0, note.id))
        advanceUntilIdle()
        h.session.onAction(AnnotateAction.EditSelection)
        h.session.onAction(AnnotateAction.TextChanged("second"))
        h.session.onAction(AnnotateAction.ConfirmText)
        advanceUntilIdle()
        assertThat(h.document.on(0).single().contents).isEqualTo("second")
        assertThat(h.document.on(0).single().id).isEqualTo(note.id)
    }

    @Test
    fun choosing_a_tool_drops_a_gesture_in_progress() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(10f, 10f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(30f, 30f), 1f))
        h.session.tool(AnnotateTool.NOTE)
        advanceUntilIdle()
        assertThat(h.session.state.value.draft).isNull()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun the_width_and_colour_are_remembered_for_the_next_launch() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetWidth(7f))
        advanceUntilIdle()
        assertThat(h.styles.last().widths.first()).isEqualTo(7f)
    }

    @Test
    fun a_pressed_finger_draws_nothing_while_the_view_is_not_drawing_with_it() = runTest {
        // The screen does not send presses for a finger that scrolls; a press sent anyway on a closed mode changes nothing.
        val h = harness()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(10f, 10f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(60f, 60f), 1f))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(60f, 60f)))
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
    }

    private fun AnnotateSession.tap(page: Int, x: Float, y: Float) {
        onAction(AnnotateAction.Release(page, PdfPoint(x, y)))
    }

    @Test
    fun taps_with_the_polyline_tool_add_vertices_and_finish_writes_the_line() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.POLYLINE)
        h.session.tap(0, 10f, 10f)
        h.session.tap(0, 50f, 10f)
        h.session.tap(0, 50f, 40f)
        h.session.onAction(AnnotateAction.FinishShape)
        advanceUntilIdle()
        val line = h.document.on(0).single()
        assertThat(line.kind).isEqualTo(AnnotationKind.POLYLINE)
        assertThat(line.vertices).containsExactly(PdfPoint(10f, 10f), PdfPoint(50f, 10f), PdfPoint(50f, 40f)).inOrder()
        assertThat(line.fill).isNull()
    }

    @Test
    fun a_polygon_closes_when_its_first_vertex_is_tapped_again() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.POLYGON)
        h.session.tap(0, 10f, 10f)
        h.session.tap(0, 60f, 10f)
        h.session.tap(0, 60f, 60f)
        h.session.tap(0, 10f, 10f)
        advanceUntilIdle()
        val polygon = h.document.on(0).single()
        assertThat(polygon.kind).isEqualTo(AnnotationKind.POLYGON)
        assertThat(polygon.vertices).hasSize(3)
        assertThat(h.session.state.value.draft).isNull()
    }

    @Test
    fun a_polygon_finished_with_two_vertices_is_not_written() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.POLYGON)
        h.session.tap(0, 10f, 10f)
        h.session.tap(0, 60f, 10f)
        h.session.onAction(AnnotateAction.FinishShape)
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.draft).isNull()
    }

    @Test
    fun a_polygon_takes_the_fill_that_is_chosen_and_a_line_never_does() = runTest {
        val h = harness()
        h.session.on()
        val red = PdfColor(1f, 0f, 0f)
        h.session.onAction(AnnotateAction.SetFill(red))
        h.session.tool(AnnotateTool.POLYGON)
        h.session.tap(0, 10f, 10f)
        h.session.tap(0, 60f, 10f)
        h.session.tap(0, 60f, 60f)
        h.session.tap(0, 10f, 10f)
        h.session.tool(AnnotateTool.LINE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(160f, 140f))
        advanceUntilIdle()
        val polygon = h.document.on(0).first { it.kind == AnnotationKind.POLYGON }
        assertThat(polygon.fill).isEqualTo(red)
        assertThat(h.document.on(0).first { it.kind == AnnotationKind.LINE }.fill).isNull()
    }

    @Test
    fun a_fill_chosen_for_a_selected_box_is_recorded_as_a_change_to_it() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(150f, 140f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(150f, 140f)))
        val blue = PdfColor(0f, 0f, 1f)
        h.session.onAction(AnnotateAction.SetFill(blue))
        advanceUntilIdle()
        assertThat(h.document.on(0).single().fill).isEqualTo(blue)
        h.session.onAction(AnnotateAction.Undo)
        advanceUntilIdle()
        assertThat(h.document.on(0).single().fill).isNull()
    }

    @Test
    fun the_opacity_chosen_is_written_with_new_annotations() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetOpacity(0.5f))
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        advanceUntilIdle()
        assertThat(h.document.on(0).single().opacity).isWithin(1e-6f).of(0.5f)
    }

    @Test
    fun an_opacity_below_the_least_a_person_can_choose_is_raised_to_it() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetOpacity(0f))
        advanceUntilIdle()
        assertThat(h.session.state.value.opacity).isWithin(1e-6f).of(0.1f)
    }

    @Test
    fun choosing_a_tool_starts_at_its_own_opacity() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetOpacity(0.5f))
        h.session.tool(AnnotateTool.HIGHLIGHT)
        advanceUntilIdle()
        assertThat(h.session.state.value.opacity).isWithin(1e-6f).of(AnnotateTool.HIGHLIGHT_OPACITY)
    }

    @Test
    fun saving_a_favourite_keeps_the_style_in_use_and_hands_it_to_the_owner() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        val red = PdfColor(1f, 0f, 0f)
        h.session.onAction(AnnotateAction.SetColor(red))
        h.session.onAction(AnnotateAction.SetWidth(6f))
        h.session.onAction(AnnotateAction.SetOpacity(0.5f))
        h.session.onAction(AnnotateAction.SaveFavourite)
        advanceUntilIdle()
        val saved = h.session.state.value.recent.favourites
        assertThat(saved).containsExactly(PenPreset(AnnotateTool.INK, red, 6f, 0.5f, null))
        assertThat(h.styles.last().favourites).isEqualTo(saved)
    }

    @Test
    fun a_favourite_restores_its_tool_colour_width_opacity_and_fill_together() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        val blue = PdfColor(0f, 0f, 1f)
        h.session.onAction(AnnotateAction.SetColor(blue))
        h.session.onAction(AnnotateAction.SetWidth(3f))
        h.session.onAction(AnnotateAction.SetOpacity(0.75f))
        h.session.onAction(AnnotateAction.SetFill(blue))
        h.session.onAction(AnnotateAction.SaveFavourite)
        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.UseFavourite(0))
        advanceUntilIdle()
        val ui = h.session.state.value
        assertThat(ui.tool).isEqualTo(AnnotateTool.RECTANGLE)
        assertThat(ui.color).isEqualTo(blue)
        assertThat(ui.width).isWithin(1e-6f).of(3f)
        assertThat(ui.opacity).isWithin(1e-6f).of(0.75f)
        assertThat(ui.fill).isEqualTo(blue)
    }

    @Test
    fun a_removed_favourite_is_gone_and_the_change_is_kept() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.onAction(AnnotateAction.SaveFavourite)
        h.session.onAction(AnnotateAction.RemoveFavourite(0))
        advanceUntilIdle()
        assertThat(h.session.state.value.recent.favourites).isEmpty()
        assertThat(h.styles.last().favourites).isEmpty()
    }

    @Test
    fun a_picture_is_placed_as_a_stamp_with_its_top_left_at_the_tap_and_its_own_shape() = runTest {
        val h = harness()
        h.session.on()
        val picture = PdfImage(byteArrayOf(1, 2, 3), 2f)
        h.session.onAction(AnnotateAction.PictureChosen(picture))
        h.session.tool(AnnotateTool.IMAGE)
        h.session.tap(0, 40f, 50f)
        advanceUntilIdle()
        val stamp = h.document.on(0).single()
        assertThat(stamp.kind).isEqualTo(AnnotationKind.STAMP)
        assertThat(stamp.rect).isEqualTo(PdfRect(40f, 50f, 40f + AnnotateTool.PICTURE_WIDTH, 50f + AnnotateTool.PICTURE_WIDTH / 2f))
        assertThat(stamp.image).isSameInstanceAs(picture)
    }

    @Test
    fun the_image_tool_with_no_picture_chosen_writes_nothing() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.IMAGE)
        h.session.tap(0, 40f, 50f)
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun a_placed_picture_comes_back_with_its_bytes_when_the_placement_is_redone() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.PictureChosen(PdfImage(byteArrayOf(9), 1f)))
        h.session.tool(AnnotateTool.IMAGE)
        h.session.tap(0, 40f, 50f)
        advanceUntilIdle()
        h.session.onAction(AnnotateAction.Undo)
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
        h.session.onAction(AnnotateAction.Redo)
        advanceUntilIdle()
        assertThat(h.document.on(0).single().image).isNotNull()
    }

    @Test
    fun a_picture_from_an_earlier_session_is_not_removed_here_because_its_undo_could_not_restore_it() = runTest {
        val stamp = PdfAnnotation(id = 7, page = 0, kind = AnnotationKind.STAMP, rect = PdfRect(10f, 10f, 170f, 90f))
        val h = harness(FakeAnnotations(pages = mutableMapOf(0 to mutableListOf(stamp))))
        h.session.on()
        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(50f, 50f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(50f, 50f)))
        h.session.onAction(AnnotateAction.DeleteSelection)
        advanceUntilIdle()
        assertThat(h.document.on(0)).hasSize(1)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.STAMP_NOT_REMOVABLE)
    }

    @Test
    fun a_picture_that_could_not_be_read_says_so() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.PictureChosen(null))
        advanceUntilIdle()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.PICTURE_UNREADABLE)
    }

    @Test
    fun a_released_stroke_stays_on_screen_until_the_next_gesture_starts() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        advanceUntilIdle()
        assertThat(h.session.state.value.settling).isInstanceOf(AnnotateDraft.Ink::class.java)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(70f, 70f), 1f, stylus = true))
        advanceUntilIdle()
        assertThat(h.session.state.value.settling).isNull()
    }

    @Test
    fun undo_takes_the_settled_stroke_off_screen_at_once() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        advanceUntilIdle()
        h.session.onAction(AnnotateAction.Undo)
        advanceUntilIdle()
        assertThat(h.session.state.value.settling).isNull()
    }

    /** Points walked around the sides of a box, starting and ending at its upper-left corner, two points apart. */
    private fun boxPoints(left: Float, top: Float, right: Float, bottom: Float): List<PdfPoint> {
        val corners = listOf(
            PdfPoint(left, top), PdfPoint(right, top), PdfPoint(right, bottom), PdfPoint(left, bottom), PdfPoint(left, top),
        )
        val out = ArrayList<PdfPoint>()
        for (side in 0 until 4) {
            val a = corners[side]
            val b = corners[side + 1]
            val length = kotlin.math.sqrt((b.x - a.x) * (b.x - a.x) + (b.y - a.y) * (b.y - a.y))
            val steps = (length / 2f).toInt().coerceAtLeast(1)
            for (step in 0 until steps) {
                val t = step.toFloat() / steps
                out += PdfPoint(a.x + t * (b.x - a.x), a.y + t * (b.y - a.y))
            }
        }
        out += corners.last()
        return out
    }

    /** Draws [points] with the session's pen: a press on the first, a drag through each after it, and a release on the last. */
    private fun AnnotateSession.drawn(page: Int, points: List<PdfPoint>) {
        onAction(AnnotateAction.Press(page, points.first(), 1f, stylus = false))
        points.drop(1).forEach { onAction(AnnotateAction.Drag(page, it, 1f)) }
        onAction(AnnotateAction.Release(page, points.last()))
    }

    @Test
    fun the_smart_pen_turns_a_rough_box_into_one_rectangle() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        h.session.drawn(0, boxPoints(10f, 10f, 110f, 60f))
        advanceUntilIdle()
        val written = h.document.on(0)
        assertThat(written.map { it.kind }).containsExactly(AnnotationKind.RECTANGLE)
        assertThat(written.single().rect.left).isWithin(0.5f).of(10f)
        assertThat(written.single().rect.right).isWithin(0.5f).of(110f)
        assertThat(h.session.state.value.settling).isNull()
        assertThat(h.session.state.value.canUndo).isTrue()
    }

    @Test
    fun the_smart_pen_turns_a_rough_straight_stroke_into_a_line_with_two_vertices() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        h.session.drawn(0, (0..30).map { PdfPoint(it * 3f, if (it % 2 == 0) 1f else -1f) })
        advanceUntilIdle()
        val line = h.document.on(0).single()
        assertThat(line.kind).isEqualTo(AnnotationKind.LINE)
        assertThat(line.vertices).hasSize(2)
    }

    @Test
    fun a_scribble_stays_ink_and_undo_takes_it_off_the_page() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        h.session.drawn(0, (0 until 40).map { PdfPoint(it * 3f, if (it % 2 == 0) 0f else 40f) })
        advanceUntilIdle()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
        h.session.onAction(AnnotateAction.Undo)
        advanceUntilIdle()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun undo_gives_back_the_rough_ink_and_redo_writes_the_shape_again() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        h.session.drawn(0, boxPoints(10f, 10f, 110f, 60f))
        advanceUntilIdle()
        h.session.onAction(AnnotateAction.Undo)
        advanceUntilIdle()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
        h.session.onAction(AnnotateAction.Redo)
        advanceUntilIdle()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.RECTANGLE)
    }

    @Test
    fun a_shape_the_document_refuses_leaves_the_rough_ink_on_the_page() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        // The first add is the rough ink; the second is the clean shape, which is refused, so the ink is written back.
        h.document.refuseAddAt = 1
        h.session.drawn(0, boxPoints(10f, 10f, 110f, 60f))
        advanceUntilIdle()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.WRITE_REFUSED)
    }

    @Test
    fun the_plain_pen_never_turns_a_box_into_a_shape() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.drawn(0, boxPoints(10f, 10f, 110f, 60f))
        advanceUntilIdle()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
    }
}
