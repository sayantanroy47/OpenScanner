// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.document

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.ops.BlurMode
import app.openscanner.core.domain.ops.BlurOp
import app.openscanner.core.domain.ops.BrushPaths
import app.openscanner.core.domain.ops.BrushStroke
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeOp
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * Every page operation can be undone, and undoing restores exactly what was there (FR-UX-005, M1 1.5-12).
 *
 * The repository is the real one over fake tables; the assertion in each test is about the *state afterwards*, never
 * about a call having been made, because "undo was invoked" proves nothing about the page.
 */
class PageOperationsTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val requested = mutableListOf<DocumentId>()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, TestDispatchers(eager = true))
    }
    private val operations by lazy { PageOperations(repository, ProcessingRequester { requested += it }) }

    private val tilted = Quad(Point(0.1f, 0.2f), Point(0.9f, 0.1f), Point(0.8f, 0.9f), Point(0.2f, 0.8f))

    private suspend fun document(pageCount: Int): Pair<DocumentId, List<PageId>> {
        val document = repository.create(title = "Doc", isDraft = false)
        val ids = (0 until pageCount).map { index ->
            val pageId = Ids.page()
            val original = temp.store.originalFile(document.id, pageId).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(index.toByte()))
            }
            repository.addPage(
                documentId = document.id,
                originalPath = original.absolutePath,
                originalHash = "h$index",
                engineVersion = "capture",
                recipe = Recipe(quad = tilted, capturedQuad = tilted),
                pageId = pageId,
                width = 10,
                height = 20,
            )
            pageId
        }
        return document.id to ids
    }

    @Test
    fun rotating_turns_the_page_and_undo_turns_it_back() = runTest {
        val (_, pages) = document(1)
        val token = operations.rotate(pages[0], 90).getOrNull()!!
        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(90)

        token.undo()

        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(0)
    }

    @Test
    fun rotating_the_other_way_wraps_round() = runTest {
        val (_, pages) = document(1)
        operations.rotate(pages[0], -90)
        assertThat(repository.page(pages[0])!!.recipe.rotation).isEqualTo(270)
    }

    @Test
    fun reset_goes_back_to_the_crop_at_capture_and_undo_brings_the_edits_back() = runTest {
        val (_, pages) = document(1)
        val edited = repository.page(pages[0])!!.recipe.copy(rotation = 180, quad = Quad.FULL)
        repository.updateRecipe(pages[0], edited)

        val token = operations.resetEdits(pages[0]).getOrNull()!!
        val afterReset = repository.page(pages[0])!!.recipe
        assertThat(afterReset.rotation).isEqualTo(0)
        assertThat(afterReset.quad).isEqualTo(tilted)

        token.undo()
        assertThat(repository.page(pages[0])!!.recipe).isEqualTo(edited)
    }

    @Test
    fun a_crop_commit_is_undone_to_the_crop_before_it() = runTest {
        val (_, pages) = document(1)
        val recipe = repository.page(pages[0])!!.recipe
        val token = operations.commitRecipe(pages[0], recipe.copy(quad = Quad.FULL), UndoToken.Operation.CROP)
            .getOrNull()!!
        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(Quad.FULL)

        token.undo()

        assertThat(repository.page(pages[0])!!.recipe.quad).isEqualTo(tilted)
    }

    @Test
    fun undoing_a_crop_keeps_the_look_chosen_after_it() = runTest {
        val (_, pages) = document(1)
        val recipe = repository.page(pages[0])!!.recipe
        val token = operations.commitRecipe(pages[0], recipe.copy(quad = Quad.FULL), UndoToken.Operation.CROP)
            .getOrNull()!!
        val look = FilterRef(FilterIds.ORIGINAL)
        repository.updateRecipe(pages[0], repository.page(pages[0])!!.recipe.copy(filter = look))

        token.undo()

        val after = repository.page(pages[0])!!.recipe
        assertThat(after.quad).isEqualTo(tilted)
        assertThat(after.filter).isEqualTo(look)
    }

    @Test
    fun moving_a_page_changes_the_order_and_undo_restores_it() = runTest {
        val (id, pages) = document(3)
        val token = operations.move(id, pages[0], delta = 2).getOrNull()!!
        assertThat(repository.pages(id).map { it.id }).containsExactly(pages[1], pages[2], pages[0]).inOrder()

        token.undo()

        assertThat(repository.pages(id).map { it.id }).containsExactly(pages[0], pages[1], pages[2]).inOrder()
    }

    @Test
    fun moving_the_last_page_further_down_is_a_refusal_not_a_silent_no_op() = runTest {
        val (id, pages) = document(2)
        assertThat(operations.move(id, pages[1], delta = 1).isSuccess).isFalse()
    }

    @Test
    fun duplicating_adds_a_copy_and_undo_removes_exactly_it() = runTest {
        val (id, pages) = document(2)
        val token = operations.duplicate(pages[0]).getOrNull()!!
        assertThat(repository.pages(id)).hasSize(3)

        token.undo()

        assertThat(repository.pages(id).map { it.id }).containsExactly(pages[0], pages[1]).inOrder()
    }

    @Test
    fun deleting_keeps_the_files_and_undo_puts_the_page_back_where_it_was_with_its_edits() = runTest {
        val (id, pages) = document(3)
        val edited = repository.page(pages[1])!!.recipe.copy(rotation = 90)
        repository.updateRecipe(pages[1], edited)
        val original = repository.page(pages[1])!!.originalPath

        val token = operations.delete(pages[1]).getOrNull()!!
        assertThat(repository.pages(id).map { it.id }).containsExactly(pages[0], pages[2]).inOrder()
        assertThat(java.io.File(original).isFile).isTrue()

        token.undo()

        assertThat(repository.pages(id).map { it.id }).containsExactly(pages[0], pages[1], pages[2]).inOrder()
        assertThat(repository.page(pages[1])!!.recipe).isEqualTo(edited)
    }

    @Test
    fun every_change_and_every_undo_asks_for_the_document_to_be_processed_again() = runTest {
        val (id, pages) = document(1)
        val token = operations.rotate(pages[0], 90).getOrNull()!!
        assertThat(requested).containsExactly(id)

        token.undo()

        assertThat(requested).containsExactly(id, id)
    }

    @Test
    fun an_operation_on_a_page_that_is_gone_fails_cleanly() = runTest {
        assertThat(operations.rotate(Ids.page(), 90).isSuccess).isFalse()
        assertThat(operations.delete(Ids.page()).isSuccess).isFalse()
    }

    @Test
    fun apply_to_all_carries_the_look_only_and_each_page_keeps_its_own_clean_up() = runTest {
        val (_, pages) = document(2)
        val strokes = RecipeOp(RecipeOpIds.INPAINT, 1, mapOf("s" to "1"))
        repository.updateRecipe(pages[1], repository.page(pages[1])!!.recipe.copy(ops = listOf(strokes)))

        operations.applyLook(pages, FilterRef(id = FilterIds.GRAYSCALE), Adjustments())

        assertThat(repository.page(pages[0])!!.recipe.ops).isEmpty()
        assertThat(repository.page(pages[0])!!.recipe.filter.id).isEqualTo(FilterIds.GRAYSCALE)
        assertThat(repository.page(pages[1])!!.recipe.ops).containsExactly(strokes)
        assertThat(repository.page(pages[1])!!.recipe.filter.id).isEqualTo(FilterIds.GRAYSCALE)
    }

    @Test
    fun turning_the_page_turns_its_blur_strokes_with_it_and_the_undo_turns_them_back() = runTest {
        val (_, pages) = document(1)
        val stroke = BrushStroke(40, listOf(100 to 200, 300 to 200))
        val blur = BlurOp.SCHEMA.op(
            mapOf(BlurOp.PATHS to BrushPaths.encode(listOf(stroke)), BlurOp.MODE to BlurMode.BLUR.id),
        )
        operations.setOp(pages[0], RecipeOpIds.BLUR, blur)

        val token = operations.rotate(pages[0], 90).getOrNull()!!

        // A quarter turn clockwise maps (x, y) to (1000 - y, x); the page is 10 wide and 20 high, so the radius halves.
        val turned = turnedBlur(pages[0])
        assertThat(turned.points).containsExactly(800 to 100, 800 to 300).inOrder()
        assertThat(turned.radius).isEqualTo(20)

        token.undo()

        val back = turnedBlur(pages[0])
        assertThat(back.points).containsExactly(100 to 200, 300 to 200).inOrder()
        assertThat(back.radius).isEqualTo(40)
    }

    private suspend fun turnedBlur(pageId: PageId): BrushStroke {
        val op = repository.page(pageId)!!.recipe.ops.single { it.op == RecipeOpIds.BLUR }
        return BrushPaths.decode(op.parameters.getValue(BlurOp.PATHS)).single()
    }

    @Test
    fun apply_to_all_does_not_copy_a_page_blur_or_other_clean_up_to_the_others() = runTest {
        val (_, pages) = document(2)
        val blur = BlurOp.SCHEMA.op(mapOf(BlurOp.PATHS to "10:500,500", BlurOp.MODE to BlurMode.PIXELATE.id))
        repository.updateRecipe(pages[1], repository.page(pages[1])!!.recipe.copy(ops = listOf(blur)))
        val dewarp = RecipeOp(RecipeOpIds.DEWARP, 1, mapOf("mode" to "auto"))
        repository.updateRecipe(pages[0], repository.page(pages[0])!!.recipe.copy(ops = listOf(dewarp)))

        operations.applyLook(pages, FilterRef(id = FilterIds.GRAYSCALE), Adjustments())

        assertThat(repository.page(pages[0])!!.recipe.ops).containsExactly(dewarp)
        assertThat(repository.page(pages[1])!!.recipe.ops).containsExactly(blur)
    }

    @Test
    fun a_look_undo_reports_success_when_every_page_is_put_back() = runTest {
        val (_, pages) = document(2)

        val token = operations.applyLook(pages, FilterRef(id = FilterIds.GRAYSCALE), Adjustments()).getOrNull()!!

        assertThat(token.undo().isSuccess).isTrue()
    }

    @Test
    fun paper_size_has_its_own_undo_operation_so_the_screen_does_not_say_crop() = runTest {
        val (_, pages) = document(1)

        val token = operations.updateRecipe(pages[0], UndoToken.Operation.PAPER) {
            it.copy(pageSize = PageSize(preset = PaperPreset.A4))
        }.getOrNull()!!

        assertThat(token.operation).isEqualTo(UndoToken.Operation.PAPER)
    }

    @Test
    fun one_look_for_every_page_is_one_undo_that_restores_each_pages_own_look() = runTest {
        val (id, pages) = document(3)
        val oldLook = FilterRef(id = FilterIds.GRAYSCALE)
        repository.updateRecipe(pages[1], repository.page(pages[1])!!.recipe.copy(filter = oldLook))

        val token = operations.applyLook(
            pages,
            FilterRef(id = FilterIds.WHITEBOARD),
            Adjustments(shadowRemoval = true),
        ).getOrNull()!!
        repository.pages(id).forEach {
            assertThat(it.recipe.filter.id).isEqualTo(FilterIds.WHITEBOARD)
            assertThat(it.recipe.adjust.shadowRemoval).isTrue()
        }

        token.undo()

        assertThat(repository.page(pages[0])!!.recipe.filter.id).isEqualTo(FilterIds.AUTO)
        assertThat(repository.page(pages[1])!!.recipe.filter).isEqualTo(oldLook)
        assertThat(repository.page(pages[2])!!.recipe.filter.id).isEqualTo(FilterIds.AUTO)
    }

    @Test
    fun two_moves_in_a_row_each_apply_and_each_undo_restores_its_own_order() = runTest {
        val (documentId, pages) = document(3)
        // Each move reads the order the previous one left, so a second tap moves the page again rather than repeating the first move.
        val first = operations.move(documentId, pages[0], 1).getOrNull()!!
        assertThat(repository.pages(documentId).map { it.id }).containsExactly(pages[1], pages[0], pages[2]).inOrder()
        val second = operations.move(documentId, pages[0], 1).getOrNull()!!
        assertThat(repository.pages(documentId).map { it.id }).containsExactly(pages[1], pages[2], pages[0]).inOrder()

        second.undo()
        assertThat(repository.pages(documentId).map { it.id }).containsExactly(pages[1], pages[0], pages[2]).inOrder()
        first.undo()
        assertThat(repository.pages(documentId).map { it.id }).containsExactly(pages[0], pages[1], pages[2]).inOrder()
    }
}
