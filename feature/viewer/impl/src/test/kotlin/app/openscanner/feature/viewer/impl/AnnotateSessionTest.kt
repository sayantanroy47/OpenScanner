// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAnnotationDocument
import app.openscanner.engine.pdf.annot.PdfAnnotationException
import app.openscanner.engine.pdf.annot.PdfAttachment
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.annot.ReviewStatus
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDateTime

/**
 * The annotate session against an in-memory document that keeps the same contract as the native one: ids are assigned on add,
 * an update or removal of an annotation that is not there is refused, and a save clears the unsaved flag.
 */
@OptIn(ExperimentalCoroutinesApi::class)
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

        /** Every page read with [annotations], in the order the reads were made: a read is what a change must not repeat needlessly. */
        val readPages = mutableListOf<Int>()

        /** The add call (counted from zero) that is refused once, and the calls made so far. */
        var refuseAddAt: Int? = null

        /** The add call (counted from zero) that fails in a way that is not a MuPDF refusal, such as a document that has closed. */
        var failAddUnexpectedlyAt: Int? = null
        private var addCalls = 0

        fun all(): List<PdfAnnotation> = pages.values.flatten()

        fun on(page: Int): List<PdfAnnotation> = pages[page].orEmpty()

        override suspend fun annotations(page: Int): List<PdfAnnotation> {
            readPages += page
            return on(page).toList()
        }

        override suspend fun add(annotation: PdfAnnotation): PdfAnnotation {
            val call = addCalls++
            if (refuseAdds || call == refuseAddAt) throw PdfAnnotationException("refused")
            if (call == failAddUnexpectedlyAt) throw IllegalStateException("the document is closed")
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

        /** Whether [flatten] has been asked, and whether it is refused the way MuPDF refuses a bake: by throwing. */
        var refuseFlatten = false
        var flattened = false

        /** Bakes every page: the fake forgets the annotations. False when there is nothing to bake, as the native side answers. */
        override suspend fun flatten(): Boolean {
            if (pages.values.all { it.isEmpty() }) return false
            flattened = true
            if (refuseFlatten) throw PdfAnnotationException("refused")
            pages.clear()
            dirty = true
            return true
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
        /** Each keep of the unsaved annotations, with the annotations it was given. */
        val kept: MutableList<List<PdfAnnotation>>,
        /** Each time the kept copy was forgotten. */
        val forgotten: MutableList<Unit>,
    )

    private fun TestScope.harness(
        document: FakeAnnotations = FakeAnnotations(),
        styles: RecentStyles = RecentStyles(),
        now: LocalDateTime = LocalDateTime.of(2026, 10, 17, 14, 5),
        keepVersion: Boolean = true,
    ): Harness {
        val written = mutableListOf<Int>()
        val styleChanges = mutableListOf<RecentStyles>()
        val kept = mutableListOf<List<PdfAnnotation>>()
        val forgotten = mutableListOf<Unit>()
        val session = AnnotateSession(
            document = document,
            scope = backgroundScope,
            pageCount = 2,
            styles = styles,
            onStylesChanged = { styleChanges += it },
            onPageWritten = { written += it },
            snapshot = { keepVersion },
            now = { now },
            keepUnsaved = { kept += it },
            forgetUnsaved = { forgotten += Unit },
        )
        return Harness(document, session, written, styleChanges, kept, forgotten)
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
        runCurrent()
        assertThat(h.session.state.value.active).isTrue()
    }

    @Test
    fun an_ink_stroke_is_written_as_one_ink_annotation_and_the_page_is_redrawn() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        runCurrent()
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
        runCurrent()
        val ink = h.document.on(0).single()
        assertThat(ink.strokes.single()).hasSize(2)
    }

    @Test
    fun undo_removes_the_stroke_and_redo_brings_it_back_under_a_new_id() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        runCurrent()
        val firstId = h.document.on(0).single().id

        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.canRedo).isTrue()

        h.session.onAction(AnnotateAction.Redo)
        runCurrent()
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
        runCurrent()
        h.session.onAction(AnnotateAction.Undo)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(150f, 150f))
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0)).hasSize(55)
        var undone = 0
        while (h.session.state.value.canUndo) {
            h.session.onAction(AnnotateAction.Undo)
            runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.canUndo).isFalse()
    }

    @Test
    fun a_rectangle_is_written_with_the_drag_as_its_box_whichever_way_it_was_drawn() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(90f, 80f), PdfPoint(20f, 30f))
        runCurrent()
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
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0).single().lineEnding).isEqualTo(PdfLineEnding.NONE)
    }

    @Test
    fun a_tap_with_the_note_tool_asks_for_its_text_and_confirming_writes_it() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.NOTE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(40f, 50f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(40f, 50f)))
        runCurrent()
        val pending = h.session.state.value.pending
        assertThat(pending).isNotNull()
        assertThat(pending!!.kind).isEqualTo(AnnotationKind.NOTE)
        assertThat(pending.rect.left).isEqualTo(40f)

        h.session.onAction(AnnotateAction.TextChanged("Check the date"))
        h.session.onAction(AnnotateAction.ConfirmText)
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun a_text_box_dragged_out_takes_its_box_and_a_tap_takes_the_default_size() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.TEXT)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(210f, 80f))
        runCurrent()
        assertThat(h.session.state.value.pending!!.rect).isEqualTo(PdfRect(10f, 10f, 210f, 80f))
        h.session.onAction(AnnotateAction.DismissText)

        h.session.onAction(AnnotateAction.Press(0, PdfPoint(30f, 30f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(30f, 30f)))
        runCurrent()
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
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun a_selected_annotation_moves_by_the_drag_and_the_move_can_be_undone() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        runCurrent()
        val original = h.document.on(0).single()

        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(150f, 140f), 1f, stylus = true))
        runCurrent()
        assertThat(h.session.state.value.selection?.id).isEqualTo(original.id)
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(170f, 150f), 1f))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(170f, 150f)))
        runCurrent()
        assertThat(h.document.on(0).single().rect).isEqualTo(PdfRect(120f, 110f, 220f, 190f))

        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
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
        runCurrent()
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
        runCurrent()
        // The handle is at the bottom-right corner (200, 180).
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(200f, 180f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(260f, 220f), 1f))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(260f, 220f)))
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()

        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0).single().kind).isEqualTo(AnnotationKind.RECTANGLE)
    }

    @Test
    fun the_undo_of_a_stroke_still_works_after_an_erase_was_undone_and_the_stroke_came_back_under_a_new_id() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        h.session.tool(AnnotateTool.ERASER)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(100f, 140f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(100f, 140f)))
        runCurrent()
        // The undo of the erase writes the rectangle back under a new number; the undo after it must remove that number.
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.message).isNotEqualTo(AnnotateMessage.WRITE_REFUSED)
        assertThat(h.session.state.value.canUndo).isFalse()
    }

    @Test
    fun one_eraser_drag_over_two_annotations_is_one_undo_step() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(100f, 100f), PdfPoint(200f, 180f))
        h.session.stroke(0, PdfPoint(100f, 200f), PdfPoint(200f, 280f))
        h.session.tool(AnnotateTool.ERASER)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(150f, 120f), 1f, stylus = true))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(150f, 150f), 1f))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(150f, 240f), 1f))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(150f, 240f)))
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()

        // One undo brings back both rectangles, the eraser's step; the next undo removes the second rectangle, which was drawn before it.
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0)).hasSize(2)
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0)).hasSize(1)
    }

    @Test
    fun the_open_comments_list_stays_in_page_order_as_each_page_changes() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.ShowList(true))
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(1, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()
        assertThat(h.session.state.value.listed.map { it.page }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun an_import_that_cannot_write_one_annotation_says_so_and_keeps_the_rest() = runTest {
        val h = harness()
        h.session.on()
        val rectangle = PdfAnnotation(id = 0, page = 0, kind = AnnotationKind.RECTANGLE, rect = PdfRect(10f, 10f, 50f, 50f))
        // A picture stamp whose picture is not in the file has neither its picture nor a standard name: it cannot be written.
        val picture = PdfAnnotation(id = 0, page = 0, kind = AnnotationKind.STAMP, rect = PdfRect(10f, 10f, 50f, 50f))
        h.session.onAction(AnnotateAction.Import(listOf(rectangle, picture)))
        runCurrent()
        assertThat(h.document.on(0)).hasSize(1)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.IMPORTED_PARTLY)
    }

    @Test
    fun restoring_the_kept_copy_makes_the_document_hold_exactly_it_and_one_undo_takes_it_back() = runTest {
        // The file holds A and B. The copy has A moved and a new C; B was deleted and not saved, so the restore deletes it again.
        val a = PdfAnnotation(id = 10, page = 0, kind = AnnotationKind.RECTANGLE, rect = PdfRect(10f, 10f, 50f, 50f))
        val b = PdfAnnotation(id = 11, page = 0, kind = AnnotationKind.RECTANGLE, rect = PdfRect(60f, 60f, 90f, 90f))
        val document = FakeAnnotations(pages = mutableMapOf(0 to mutableListOf(a, b)))
        document.nextId = 30
        val h = harness(document)
        h.session.on()
        val moved = a.copy(rect = PdfRect(20f, 20f, 60f, 60f))
        val fresh = PdfAnnotation(id = 20, page = 0, kind = AnnotationKind.RECTANGLE, rect = PdfRect(70f, 70f, 80f, 80f))

        h.session.onAction(AnnotateAction.RestoreKept(listOf(moved, fresh)))
        runCurrent()
        assertThat(h.document.on(0).map { it.rect.left }).containsExactly(20f, 70f).inOrder()

        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0).map { it.rect.left }).containsExactly(10f, 60f).inOrder()
    }

    @Test
    fun restoring_a_picture_stamp_whose_picture_was_lost_says_so() = runTest {
        val document = FakeAnnotations()
        val h = harness(document)
        h.session.on()
        val lost = PdfAnnotation(id = 20, page = 0, kind = AnnotationKind.STAMP, rect = PdfRect(10f, 10f, 50f, 50f))

        h.session.onAction(AnnotateAction.RestoreKept(listOf(lost)))
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.IMPORTED_PARTLY)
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
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.selection).isNull()
    }

    @Test
    fun a_refused_write_changes_nothing_and_says_so() = runTest {
        val h = harness(FakeAnnotations(refuseAdds = true))
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()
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
        runCurrent()
        assertThat(h.document.saves).isEqualTo(1)
        assertThat(h.session.state.value.unsaved).isFalse()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.SAVED)
    }

    @Test
    fun saving_with_nothing_changed_says_there_is_nothing_to_save() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.Save)
        runCurrent()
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
        runCurrent()
        assertThat(h.session.state.value.unsaved).isTrue()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.SAVE_FAILED)
    }

    @Test
    fun leaving_annotate_mode_stays_on_when_the_save_fails_so_the_changes_are_not_left_behind() = runTest {
        val document = FakeAnnotations()
        document.failSave = true
        val h = harness(document)
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.onAction(AnnotateAction.Activate(false))
        runCurrent()
        assertThat(h.session.state.value.active).isTrue()
        assertThat(h.session.state.value.unsaved).isTrue()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.SAVE_FAILED)
    }

    @Test
    fun finish_does_not_write_the_file_when_its_version_cannot_be_kept() = runTest {
        val h = harness(keepVersion = false)
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()
        h.session.finish()
        assertThat(h.document.saves).isEqualTo(0)
    }

    @Test
    fun a_link_address_that_is_refused_keeps_the_box_open_with_the_text_typed() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.LINK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(90f, 40f))
        runCurrent()
        h.session.onAction(AnnotateAction.TextChanged("javascript:alert(1)"))
        h.session.onAction(AnnotateAction.ConfirmText)
        runCurrent()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.LINK_ADDRESS_INVALID)
        assertThat(h.session.state.value.pending?.text).isEqualTo("javascript:alert(1)")
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun leaving_annotate_mode_saves_quietly_and_closes_the_panels() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.onAction(AnnotateAction.ShowList(true))
        runCurrent()
        h.session.onAction(AnnotateAction.Activate(false))
        runCurrent()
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
        runCurrent()
        h.session.finish()
        assertThat(h.document.saves).isEqualTo(1)
    }

    @Test
    fun an_unsaved_change_is_kept_once_the_person_pauses_for_a_moment() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()
        assertThat(h.kept).isEmpty()

        advanceTimeBy(1_499)
        runCurrent()
        assertThat(h.kept).isEmpty()

        advanceTimeBy(1)
        runCurrent()
        assertThat(h.kept).hasSize(1)
        assertThat(h.kept.single()).hasSize(1)
        assertThat(h.kept.single().single().kind).isEqualTo(AnnotationKind.RECTANGLE)
    }

    @Test
    fun the_copy_is_kept_once_per_pause_and_not_again_while_nothing_changes() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()
        advanceTimeBy(1_500)
        runCurrent()
        assertThat(h.kept).hasSize(1)

        // The keep changes nothing, so it must not start itself again: a minute of no changes writes no more copies.
        advanceTimeBy(60_000)
        runCurrent()
        assertThat(h.kept).hasSize(1)
    }

    @Test
    fun changes_that_follow_each_other_keep_one_copy_after_the_last_of_them() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()
        advanceTimeBy(1_000)
        h.session.stroke(0, PdfPoint(60f, 60f), PdfPoint(90f, 90f))
        runCurrent()

        advanceTimeBy(1_000)
        runCurrent()
        assertThat(h.kept).isEmpty()

        advanceTimeBy(500)
        runCurrent()
        assertThat(h.kept).hasSize(1)
        assertThat(h.kept.single()).hasSize(2)
    }

    @Test
    fun a_session_that_changed_nothing_keeps_nothing() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        runCurrent()

        advanceTimeBy(10_000)
        runCurrent()

        assertThat(h.kept).isEmpty()
        assertThat(h.forgotten).isEmpty()
    }

    @Test
    fun a_save_writes_the_changes_and_forgets_the_kept_copy_so_it_is_not_kept_again() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        advanceTimeBy(1_500)
        runCurrent()
        assertThat(h.kept).hasSize(1)

        h.session.onAction(AnnotateAction.Save)
        runCurrent()
        assertThat(h.forgotten).hasSize(1)

        advanceTimeBy(10_000)
        runCurrent()
        assertThat(h.kept).hasSize(1)
    }

    @Test
    fun a_failed_save_keeps_the_changes_and_forgets_nothing() = runTest {
        val document = FakeAnnotations()
        document.failSave = true
        val h = harness(document)
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.onAction(AnnotateAction.Save)
        runCurrent()
        assertThat(h.forgotten).isEmpty()

        advanceTimeBy(1_500)
        runCurrent()
        assertThat(h.kept).hasSize(1)
    }

    @Test
    fun a_save_with_nothing_unsaved_forgets_nothing() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.Save)
        runCurrent()

        assertThat(h.forgotten).isEmpty()
    }

    @Test
    fun closing_after_a_write_forgets_the_kept_copy() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()

        h.session.finish()

        assertThat(h.document.saves).isEqualTo(1)
        assertThat(h.forgotten).hasSize(1)
    }

    @Test
    fun a_close_that_fails_to_save_keeps_the_changes_and_forgets_nothing() = runTest {
        val document = FakeAnnotations()
        document.failSave = true
        val h = harness(document)
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()

        assertThat(h.session.finish()).isFalse()
        assertThat(h.forgotten).isEmpty()
    }

    @Test
    fun the_list_holds_every_annotation_of_every_page() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.stroke(1, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        h.session.onAction(AnnotateAction.ShowList(true))
        runCurrent()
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
        runCurrent()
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
        // The note's text box opens once the release is handled; the text typed into it comes after that.
        runCurrent()
        h.session.onAction(AnnotateAction.TextChanged("first"))
        h.session.onAction(AnnotateAction.ConfirmText)
        h.session.tool(AnnotateTool.SELECT)
        runCurrent()
        val note = h.document.on(0).single()
        h.session.onAction(AnnotateAction.Select(0, note.id))
        runCurrent()
        h.session.onAction(AnnotateAction.EditSelection)
        runCurrent()
        h.session.onAction(AnnotateAction.TextChanged("second"))
        h.session.onAction(AnnotateAction.ConfirmText)
        runCurrent()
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
        runCurrent()
        assertThat(h.session.state.value.draft).isNull()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun the_width_and_colour_are_remembered_for_the_next_launch() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetWidth(7f))
        runCurrent()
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
        runCurrent()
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
        runCurrent()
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
        runCurrent()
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
        runCurrent()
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
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0).single().fill).isEqualTo(blue)
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0).single().fill).isNull()
    }

    @Test
    fun the_opacity_chosen_is_written_with_new_annotations() = runTest {
        val h = harness()
        h.session.on()
        // Choosing a tool starts it at its own opacity, so the opacity the person picks comes after the tool.
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.onAction(AnnotateAction.SetOpacity(0.5f))
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(50f, 50f))
        runCurrent()
        assertThat(h.document.on(0).single().opacity).isWithin(1e-6f).of(0.5f)
    }

    @Test
    fun an_opacity_below_the_least_a_person_can_choose_is_raised_to_it() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetOpacity(0f))
        runCurrent()
        assertThat(h.session.state.value.opacity).isWithin(1e-6f).of(0.1f)
    }

    @Test
    fun choosing_a_tool_starts_at_its_own_opacity() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetOpacity(0.5f))
        h.session.tool(AnnotateTool.HIGHLIGHT)
        runCurrent()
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
        runCurrent()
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
        runCurrent()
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
        runCurrent()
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
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun a_placed_picture_comes_back_with_its_bytes_when_the_placement_is_redone() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.PictureChosen(PdfImage(byteArrayOf(9), 1f)))
        h.session.tool(AnnotateTool.IMAGE)
        h.session.tap(0, 40f, 50f)
        runCurrent()
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        h.session.onAction(AnnotateAction.Redo)
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0)).hasSize(1)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.STAMP_NOT_REMOVABLE)
    }

    @Test
    fun a_picture_that_could_not_be_read_says_so() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.PictureChosen(null))
        runCurrent()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.PICTURE_UNREADABLE)
    }

    @Test
    fun a_released_stroke_stays_on_screen_until_the_next_gesture_starts() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        runCurrent()
        assertThat(h.session.state.value.settling).isInstanceOf(AnnotateDraft.Ink::class.java)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(70f, 70f), 1f, stylus = true))
        runCurrent()
        assertThat(h.session.state.value.settling).isNull()
    }

    @Test
    fun undo_takes_the_settled_stroke_off_screen_at_once() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        runCurrent()
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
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
        runCurrent()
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
        runCurrent()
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
        runCurrent()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun undo_gives_back_the_rough_ink_and_redo_writes_the_shape_again() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        h.session.drawn(0, boxPoints(10f, 10f, 110f, 60f))
        runCurrent()
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
        h.session.onAction(AnnotateAction.Redo)
        runCurrent()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.RECTANGLE)
    }

    @Test
    fun a_horizontal_stroke_across_a_line_of_text_is_a_strike_out_of_the_characters_under_it() = runTest {
        val document = FakeAnnotations(text = mutableMapOf(0 to helloWorld()))
        val h = harness(document)
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        // A straight stroke through the middle of "hello", from its first letter to its fifth.
        h.session.drawn(0, (0..30).map { PdfPoint(2f + it * 1.5f, 6f) })
        runCurrent()
        val strike = document.on(0).single()
        assertThat(strike.kind).isEqualTo(AnnotationKind.STRIKE_OUT)
        assertThat(strike.quads).hasSize(1)
        assertThat(strike.rect.right).isWithin(1e-6f).of(50f)
    }

    @Test
    fun a_shape_the_document_refuses_leaves_the_rough_ink_on_the_page() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        // The first add is the rough ink; the second is the clean shape, which is refused, so the ink is written back.
        h.document.refuseAddAt = 1
        h.session.drawn(0, boxPoints(10f, 10f, 110f, 60f))
        runCurrent()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.WRITE_REFUSED)
    }

    /** The characters of [text] on page 0, ten points wide and twelve high, on one line. */
    private fun textOf(text: String): PdfTextQuads {
        val codes = text.codePoints().toArray()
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

    /** Places a note at [point] on [page] with the note tool and confirms [text] as its contents, waiting for each step. */
    private fun TestScope.note(h: Harness, page: Int, point: PdfPoint, text: String) {
        h.session.tool(AnnotateTool.NOTE)
        h.session.onAction(AnnotateAction.Press(page, point, 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(page, point))
        runCurrent()
        h.session.onAction(AnnotateAction.TextChanged(text))
        h.session.onAction(AnnotateAction.ConfirmText)
        runCurrent()
    }

    @Test
    fun a_shape_that_fails_to_write_in_any_way_gives_the_rough_ink_back_not_a_lost_stroke() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.SMART_INK)
        // The first add is the rough ink; the second is the clean shape, which fails in a way that is not a refusal (A7b-002).
        h.document.failAddUnexpectedlyAt = 1
        h.session.drawn(0, boxPoints(10f, 10f, 110f, 60f))
        runCurrent()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.WRITE_REFUSED)
    }

    @Test
    fun a_note_placed_with_the_tool_is_written_with_its_text() = runTest {
        val h = harness()
        h.session.on()
        note(h, 0, PdfPoint(40f, 40f), "Check the date")
        val written = h.document.on(0).single()
        assertThat(written.kind).isEqualTo(AnnotationKind.NOTE)
        assertThat(written.contents).isEqualTo("Check the date")
        assertThat(written.inReplyTo).isEqualTo(0)
    }

    @Test
    fun a_reply_is_a_note_that_names_the_comment_it_answers() = runTest {
        val h = harness()
        h.session.on()
        note(h, 0, PdfPoint(40f, 40f), "Check the date")
        val root = h.document.on(0).single()
        h.session.onAction(AnnotateAction.Select(0, root.id))
        runCurrent()
        h.session.onAction(AnnotateAction.ReplyToSelection)
        runCurrent()
        h.session.onAction(AnnotateAction.TextChanged("Done"))
        h.session.onAction(AnnotateAction.ConfirmText)
        runCurrent()
        val reply = h.document.on(0).single { it.id != root.id }
        assertThat(reply.inReplyTo).isEqualTo(root.id)
        assertThat(reply.contents).isEqualTo("Done")
    }

    @Test
    fun a_comment_takes_the_reviewers_name_and_colour_and_the_name_is_kept_with_the_styles() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetReviewer("  Ada Lovelace  "))
        runCurrent()
        note(h, 0, PdfPoint(40f, 40f), "Check")
        val written = h.document.on(0).single()
        assertThat(written.author).isEqualTo("Ada Lovelace")
        assertThat(written.color).isEqualTo(CommentThreads.colorOf("Ada Lovelace"))
        assertThat(h.styles.last().reviewer).isEqualTo("Ada Lovelace")
    }

    @Test
    fun a_comment_without_a_reviewer_keeps_the_colour_the_person_chose() = runTest {
        val h = harness()
        h.session.on()
        note(h, 0, PdfPoint(40f, 40f), "Check")
        val written = h.document.on(0).single()
        assertThat(written.author).isEmpty()
        assertThat(written.color).isEqualTo(RecentStyles.DEFAULT_COLORS.first())
    }

    @Test
    fun a_review_status_is_set_on_one_comment_and_undo_gives_the_old_status_back() = runTest {
        val h = harness()
        h.session.on()
        note(h, 0, PdfPoint(40f, 40f), "Check")
        val root = h.document.on(0).single()
        h.session.onAction(AnnotateAction.SetStatus(0, root.id, ReviewStatus.ACCEPTED))
        runCurrent()
        assertThat(h.document.on(0).single().status).isEqualTo(ReviewStatus.ACCEPTED)
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0).single().status).isEqualTo(ReviewStatus.NONE)
    }

    @Test
    fun auto_link_links_each_web_address_on_the_page_as_one_undoable_step() = runTest {
        val h = harness(FakeAnnotations(text = mutableMapOf(0 to textOf("see https://example.com or https://example.org now"))))
        h.session.on()
        h.session.onAction(AnnotateAction.AutoLink(0))
        runCurrent()
        val links = h.document.on(0)
        assertThat(links.map { it.linkUri }).containsExactly("https://example.com", "https://example.org").inOrder()
        assertThat(links.map { it.kind }.toSet()).containsExactly(AnnotationKind.LINK)
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.canUndo).isFalse()
    }

    @Test
    fun auto_link_on_a_page_without_web_addresses_says_so() = runTest {
        val h = harness(FakeAnnotations(text = mutableMapOf(0 to textOf("nothing to link here"))))
        h.session.on()
        h.session.onAction(AnnotateAction.AutoLink(0))
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.NO_LINKS_FOUND)
    }

    @Test
    fun auto_link_does_not_link_an_address_the_page_already_links() = runTest {
        val h = harness(FakeAnnotations(text = mutableMapOf(0 to textOf("https://example.com"))))
        h.session.on()
        h.session.onAction(AnnotateAction.AutoLink(0))
        runCurrent()
        h.session.onAction(AnnotateAction.AutoLink(0))
        runCurrent()
        assertThat(h.document.on(0)).hasSize(1)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.NO_LINKS_FOUND)
    }

    @Test
    fun remove_all_takes_every_annotation_off_in_one_undoable_step() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        h.session.stroke(1, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        runCurrent()
        assertThat(h.document.all()).hasSize(2)
        h.session.onAction(AnnotateAction.RemoveAll)
        runCurrent()
        assertThat(h.document.all()).isEmpty()
        // The page-by-page progress is gone once the change is done (R.14d2).
        assertThat(h.session.state.value.work).isNull()
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.all()).hasSize(2)
        assertThat(h.session.state.value.canRedo).isTrue()
    }

    @Test
    fun remove_all_keeps_a_picture_stamp_the_undo_could_not_put_back() = runTest {
        val document = FakeAnnotations()
        document.add(PdfAnnotation(id = 0, page = 0, kind = AnnotationKind.STAMP, rect = PdfRect(0f, 0f, 10f, 10f)))
        val h = harness(document)
        h.session.on()
        h.session.onAction(AnnotateAction.RemoveAll)
        runCurrent()
        assertThat(document.all()).hasSize(1)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.SOME_KEPT)
    }

    @Test
    fun remove_all_on_an_empty_document_says_there_is_nothing_to_remove() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.RemoveAll)
        runCurrent()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.NOTHING_TO_REMOVE)
        assertThat(h.session.state.value.canUndo).isFalse()
    }

    @Test
    fun a_standard_stamp_is_placed_by_its_name_at_the_tap() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.STAMP)
        h.session.onAction(AnnotateAction.ChooseStamp(StampChoice.Standard("Approved")))
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(30f, 40f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(30f, 40f)))
        runCurrent()
        val stamp = h.document.on(0).single()
        assertThat(stamp.kind).isEqualTo(AnnotationKind.STAMP)
        assertThat(stamp.stampName).isEqualTo("Approved")
        assertThat(stamp.rect.left).isWithin(0.01f).of(30f)
        assertThat(stamp.rect.right - stamp.rect.left).isWithin(0.01f).of(150f)
    }

    @Test
    fun a_stamp_name_that_is_not_standard_places_nothing() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.STAMP)
        h.session.onAction(AnnotateAction.ChooseStamp(StampChoice.Standard("NotAStamp")))
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(30f, 40f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(30f, 40f)))
        runCurrent()
        assertThat(h.document.all()).isEmpty()
    }

    @Test
    fun a_custom_stamp_fills_in_its_tokens_from_the_moment_reviewer_and_page_it_is_placed() = runTest {
        val h = harness(
            styles = RecentStyles().withReviewer("Ada"),
            now = LocalDateTime.of(2026, 10, 17, 14, 5),
        )
        h.session.on()
        h.session.tool(AnnotateTool.STAMP)
        h.session.onAction(AnnotateAction.ChooseStamp(StampChoice.Text("Received {date} {time} by {author}, page {page}")))
        h.session.onAction(AnnotateAction.Press(1, PdfPoint(20f, 20f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(1, PdfPoint(20f, 20f)))
        runCurrent()
        val stamp = h.document.on(1).single()
        assertThat(stamp.kind).isEqualTo(AnnotationKind.FREE_TEXT)
        assertThat(stamp.contents).isEqualTo("Received 2026-10-17 14:05 by Ada, page 2")
    }

    @Test
    fun a_custom_stamp_with_only_spaces_places_nothing() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.STAMP)
        h.session.onAction(AnnotateAction.ChooseStamp(StampChoice.Text("   ")))
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(20f, 20f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(20f, 20f)))
        runCurrent()
        assertThat(h.document.all()).isEmpty()
    }

    @Test
    fun a_voice_comment_is_pinned_where_the_tap_was_and_keeps_its_recording() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.VOICE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(50f, 60f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(50f, 60f)))
        runCurrent()
        assertThat(h.session.state.value.voice).isEqualTo(VoicePlacement(0, PdfPoint(50f, 60f)))
        h.session.onAction(AnnotateAction.VoiceRecorded(byteArrayOf(1, 2, 3)))
        runCurrent()
        val pinned = h.document.on(0).single()
        assertThat(pinned.kind).isEqualTo(AnnotationKind.FILE_ATTACHMENT)
        assertThat(pinned.attachment!!.bytes.contentEquals(byteArrayOf(1, 2, 3))).isTrue()
        assertThat(h.session.state.value.voice).isNull()
    }

    @Test
    fun an_empty_voice_recording_pins_nothing_and_says_so() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.VOICE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(50f, 60f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(50f, 60f)))
        runCurrent()
        h.session.onAction(AnnotateAction.VoiceRecorded(ByteArray(0)))
        runCurrent()
        assertThat(h.document.all()).isEmpty()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.VOICE_EMPTY)
    }

    @Test
    fun cancelling_a_voice_recording_drops_the_placement() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.VOICE)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(50f, 60f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(50f, 60f)))
        runCurrent()
        h.session.onAction(AnnotateAction.CancelVoice)
        runCurrent()
        assertThat(h.session.state.value.voice).isNull()
        assertThat(h.document.all()).isEmpty()
    }

    @Test
    fun the_line_ends_chosen_are_written_on_a_new_line() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetLineEnds(PdfLineEnding.CIRCLE, PdfLineEnding.OPEN_ARROW))
        h.session.tool(AnnotateTool.LINE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(90f, 60f))
        runCurrent()
        val line = h.document.on(0).single()
        assertThat(line.kind).isEqualTo(AnnotationKind.LINE)
        assertThat(line.lineStart).isEqualTo(PdfLineEnding.CIRCLE)
        assertThat(line.lineEnding).isEqualTo(PdfLineEnding.OPEN_ARROW)
    }

    @Test
    fun choosing_the_arrow_tool_puts_an_arrow_at_the_finish_and_leaves_the_start_as_chosen() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetLineEnds(PdfLineEnding.SQUARE, PdfLineEnding.NONE))
        h.session.tool(AnnotateTool.ARROW)
        runCurrent()
        assertThat(h.session.state.value.lineEnd).isEqualTo(PdfLineEnding.OPEN_ARROW)
        assertThat(h.session.state.value.lineStart).isEqualTo(PdfLineEnding.SQUARE)
    }

    @Test
    fun a_dashed_border_is_written_on_a_new_shape_and_can_be_changed_on_a_selected_one() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.onAction(AnnotateAction.SetDashed(true))
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        runCurrent()
        val drawn = h.document.on(0).single()
        assertThat(drawn.dashed).isTrue()
        h.session.onAction(AnnotateAction.Select(0, drawn.id))
        runCurrent()
        h.session.onAction(AnnotateAction.SetDashed(false))
        runCurrent()
        assertThat(h.document.on(0).single().dashed).isFalse()
    }

    @Test
    fun export_hands_over_every_annotation_of_every_page() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        h.session.stroke(1, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        runCurrent()
        var exported: List<PdfAnnotation> = emptyList()
        h.session.onAction(AnnotateAction.Export { exported = it })
        runCurrent()
        assertThat(exported.map { it.page }).containsExactly(0, 1).inOrder()
    }

    @Test
    fun import_writes_the_annotations_on_pages_the_document_has_as_one_undoable_step() = runTest {
        val h = harness()
        h.session.on()
        val imported = listOf(
            PdfAnnotation(id = 0, page = 0, kind = AnnotationKind.RECTANGLE, rect = PdfRect(1f, 1f, 20f, 20f), inReplyTo = 7),
            PdfAnnotation(id = 0, page = 9, kind = AnnotationKind.RECTANGLE, rect = PdfRect(1f, 1f, 20f, 20f)),
            PdfAnnotation(id = 0, page = 1, kind = AnnotationKind.NOTE, rect = PdfRect(5f, 5f, 15f, 15f), contents = "hi"),
        )
        h.session.onAction(AnnotateAction.Import(imported))
        runCurrent()
        assertThat(h.document.all().map { it.page }).containsExactly(0, 1).inOrder()
        assertThat(h.document.on(0).single().inReplyTo).isEqualTo(0)
        // The annotation on page 9 was skipped, so the import is said to be partial rather than complete (AnnotateSession.importAll).
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.IMPORTED_PARTLY)
        assertThat(h.session.state.value.work).isNull()
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.document.all()).isEmpty()
    }

    @Test
    fun an_import_with_nothing_usable_says_so() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(
            AnnotateAction.Import(listOf(PdfAnnotation(id = 0, page = 5, kind = AnnotationKind.NOTE, rect = PdfRect(0f, 0f, 1f, 1f)))),
        )
        runCurrent()
        assertThat(h.document.all()).isEmpty()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.IMPORT_EMPTY)
        assertThat(h.session.state.value.work).isNull()
    }

    @Test
    fun flatten_bakes_the_annotations_and_clears_the_history() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(60f, 40f))
        runCurrent()
        h.session.onAction(AnnotateAction.FlattenAll)
        runCurrent()
        assertThat(h.document.flattened).isTrue()
        assertThat(h.document.all()).isEmpty()
        assertThat(h.session.state.value.canUndo).isFalse()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.FLATTENED)
        assertThat(h.written).containsAtLeast(0, 1)
    }

    @Test
    fun a_refused_flatten_says_so_and_reads_the_pages_again() = runTest {
        val document = FakeAnnotations()
        document.refuseFlatten = true
        val h = harness(document)
        h.session.on()
        document.add(PdfAnnotation(id = 0, page = 0, kind = AnnotationKind.NOTE, rect = PdfRect(0f, 0f, 1f, 1f)))
        h.session.onAction(AnnotateAction.FlattenAll)
        runCurrent()
        assertThat(document.all()).hasSize(1)
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.FLATTEN_REFUSED)
        assertThat(h.written).contains(0)
    }

    @Test
    fun flatten_with_nothing_to_flatten_changes_nothing() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.FlattenAll)
        runCurrent()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.NOTHING_TO_FLATTEN)
        assertThat(h.session.state.value.unsaved).isFalse()
    }

    @Test
    fun a_markup_tool_on_a_page_with_no_text_says_why_it_marks_nothing() = runTest {
        val h = harness(FakeAnnotations(text = mutableMapOf(0 to PdfTextQuads.EMPTY)))
        h.session.on()
        h.session.tool(AnnotateTool.HIGHLIGHT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(2f, 6f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(2f, 6f)))
        runCurrent()
        assertThat(h.document.on(0)).isEmpty()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.NO_TEXT_TO_MARK)
    }

    @Test
    fun leaving_the_arrow_tool_does_not_leave_its_arrow_on_the_line_tool() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.ARROW)
        h.session.tool(AnnotateTool.LINE)
        runCurrent()
        assertThat(h.session.state.value.lineEnd).isEqualTo(PdfLineEnding.NONE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(90f, 60f))
        runCurrent()
        assertThat(h.document.on(0).single().lineEnding).isEqualTo(PdfLineEnding.NONE)
    }

    @Test
    fun a_custom_stamp_in_a_script_the_page_cannot_draw_is_refused_with_its_reason() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.STAMP)
        h.session.onAction(AnnotateAction.ChooseStamp(StampChoice.Text("नमस्ते")))
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(20f, 20f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(20f, 20f)))
        runCurrent()
        assertThat(h.document.all()).isEmpty()
        assertThat(h.session.state.value.message).isEqualTo(AnnotateMessage.COMMENT_SCRIPT_NOT_DRAWABLE)
    }

    @Test
    fun a_tap_with_a_box_tool_that_writes_nothing_leaves_no_ghost_on_the_page() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.RECTANGLE)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(11f, 11f))
        runCurrent()
        assertThat(h.document.all()).isEmpty()
        assertThat(h.session.state.value.settling).isNull()
    }

    @Test
    fun the_comment_filter_and_sort_are_kept_in_the_state() = runTest {
        val h = harness()
        h.session.on()
        h.session.onAction(AnnotateAction.SetCommentFilter(setOf(ReviewStatus.ACCEPTED), "Ada"))
        h.session.onAction(AnnotateAction.SetCommentSort(ThreadSort.AUTHOR))
        runCurrent()
        assertThat(h.session.state.value.commentStatuses).containsExactly(ReviewStatus.ACCEPTED)
        assertThat(h.session.state.value.commentAuthor).isEqualTo("Ada")
        assertThat(h.session.state.value.commentSort).isEqualTo(ThreadSort.AUTHOR)
    }

    @Test
    fun the_plain_pen_never_turns_a_box_into_a_shape() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.drawn(0, boxPoints(10f, 10f, 110f, 60f))
        runCurrent()
        assertThat(h.document.on(0).map { it.kind }).containsExactly(AnnotationKind.INK)
    }

    @Test
    fun a_finger_draws_by_default_and_the_first_stylus_touch_turns_that_off_once() = runTest {
        val h = harness()
        h.session.on()
        runCurrent()
        assertThat(h.session.state.value.fingerDraws).isTrue()
        h.session.onAction(AnnotateAction.StylusSeen)
        runCurrent()
        assertThat(h.session.state.value.fingerDraws).isFalse()
        // The person turns it back on; a later stylus touch leaves their choice alone (D3-017).
        h.session.onAction(AnnotateAction.ToggleFingerDraws)
        h.session.onAction(AnnotateAction.StylusSeen)
        runCurrent()
        assertThat(h.session.state.value.fingerDraws).isTrue()
    }

    @Test
    fun a_stroke_a_second_finger_joins_is_dropped_and_writes_nothing() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(10f, 10f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(40f, 40f), 1f))
        h.session.onAction(AnnotateAction.CancelGesture)
        runCurrent()
        assertThat(h.session.state.value.draft).isNull()
        assertThat(h.document.on(0)).isEmpty()
    }

    @Test
    fun only_a_finger_stroke_joined_by_another_finger_becomes_a_scroll() {
        assertThat(becomesScroll(androidx.compose.ui.input.pointer.PointerType.Touch, 2)).isTrue()
        assertThat(becomesScroll(androidx.compose.ui.input.pointer.PointerType.Touch, 1)).isFalse()
        assertThat(becomesScroll(androidx.compose.ui.input.pointer.PointerType.Stylus, 2)).isFalse()
        assertThat(isPen(androidx.compose.ui.input.pointer.PointerType.Stylus)).isTrue()
        assertThat(isPen(androidx.compose.ui.input.pointer.PointerType.Mouse)).isFalse()
    }

    /** A link as the document holds it: [id] on [page], over the box from (10, 10) to (90, 40) unless another box is given. */
    private fun link(page: Int, id: Int, rect: PdfRect = PdfRect(10f, 10f, 90f, 40f)): PdfAnnotation =
        PdfAnnotation(id = id, page = page, kind = AnnotationKind.LINK, rect = rect, linkUri = "https://example.org")

    @Test
    fun a_link_added_in_annotate_mode_is_listed_with_its_box_until_it_is_deleted() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.LINK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(90f, 40f))
        // The box is drawn on the queue, so it must be there before the address is typed into it.
        runCurrent()
        h.session.onAction(AnnotateAction.TextChanged("https://example.org"))
        h.session.onAction(AnnotateAction.ConfirmText)
        runCurrent()
        val added = h.document.on(0).single()
        assertThat(h.session.state.value.links).containsExactly(LinkArea(0, added.id, PdfRect(10f, 10f, 90f, 40f)))
        h.session.onAction(AnnotateAction.Select(0, added.id))
        h.session.onAction(AnnotateAction.DeleteSelection)
        runCurrent()
        assertThat(h.session.state.value.links).isEmpty()
    }

    @Test
    fun undoing_the_added_link_takes_its_outline_away_and_redo_brings_it_back() = runTest {
        val h = harness()
        h.session.on()
        h.session.tool(AnnotateTool.LINK)
        h.session.stroke(0, PdfPoint(10f, 10f), PdfPoint(90f, 40f))
        // The box is drawn on the queue, so it must be there before the address is typed into it.
        runCurrent()
        h.session.onAction(AnnotateAction.TextChanged("https://example.org"))
        h.session.onAction(AnnotateAction.ConfirmText)
        runCurrent()
        h.session.onAction(AnnotateAction.Undo)
        runCurrent()
        assertThat(h.session.state.value.links).isEmpty()
        h.session.onAction(AnnotateAction.Redo)
        runCurrent()
        val redone = h.document.on(0).single()
        assertThat(h.session.state.value.links).containsExactly(LinkArea(0, redone.id, PdfRect(10f, 10f, 90f, 40f)))
    }

    @Test
    fun a_link_moved_with_the_select_tool_is_outlined_where_it_now_is() = runTest {
        val document = FakeAnnotations(pages = mutableMapOf(0 to mutableListOf(link(0, id = 40))))
        val h = harness(document)
        h.session.on()
        runCurrent()
        h.session.tool(AnnotateTool.SELECT)
        h.session.onAction(AnnotateAction.Press(0, PdfPoint(50f, 25f), 1f, stylus = false))
        h.session.onAction(AnnotateAction.Drag(0, PdfPoint(60f, 25f), 1f))
        h.session.onAction(AnnotateAction.Release(0, PdfPoint(60f, 25f)))
        runCurrent()
        val moved = document.on(0).single()
        assertThat(moved.rect.left).isEqualTo(20f)
        assertThat(h.session.state.value.links).containsExactly(LinkArea(0, moved.id, moved.rect))
    }

    @Test
    fun a_link_already_in_the_file_is_listed_when_annotate_mode_starts_and_cleared_when_it_ends() = runTest {
        val h = harness(FakeAnnotations(pages = mutableMapOf(0 to mutableListOf(link(0, id = 40)))))
        runCurrent()
        assertThat(h.session.state.value.links).isEmpty()
        h.session.on()
        runCurrent()
        assertThat(h.session.state.value.links).containsExactly(LinkArea(0, 40, PdfRect(10f, 10f, 90f, 40f)))
        h.session.onAction(AnnotateAction.Activate(false))
        runCurrent()
        assertThat(h.session.state.value.links).isEmpty()
    }

    @Test
    fun a_long_document_reads_only_the_pages_in_view_and_one_page_either_side() = runTest {
        val document = FakeAnnotations(
            pages = mutableMapOf(
                12 to mutableListOf(link(12, id = 40)),
                20 to mutableListOf(link(20, id = 41)),
            ),
        )
        val session = AnnotateSession(
            document = document,
            scope = backgroundScope,
            pageCount = 30,
            styles = RecentStyles(),
            onStylesChanged = {},
            onPageWritten = {},
            snapshot = { true },
        )
        session.on()
        session.onAction(AnnotateAction.PagesInView(11, 11))
        runCurrent()
        assertThat(session.state.value.links.map { it.id }).containsExactly(40)
        assertThat(document.readPages).doesNotContain(20)
    }

    @Test
    fun a_pen_stroke_reads_no_page_again_for_the_links() = runTest {
        val document = FakeAnnotations(pages = mutableMapOf(0 to mutableListOf(link(0, id = 40))))
        val h = harness(document)
        h.session.on()
        h.session.tool(AnnotateTool.INK)
        runCurrent()
        document.readPages.clear()
        h.session.stroke(0, PdfPoint(10f, 60f), PdfPoint(60f, 80f))
        runCurrent()
        assertThat(h.document.on(0)).hasSize(2)
        assertThat(document.readPages).isEmpty()
        assertThat(h.session.state.value.links.map { it.id }).containsExactly(40)
    }
}
