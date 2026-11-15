// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.SheetPlacement
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeImageOps
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Two ID-card sides land on an A4 sheet at 85.6 x 54 mm, and the sheet is a page of the document (M1 1.7-03). */
class SheetComposerTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val ops = FakeImageOps()
    private val renderer by lazy { PageRenderer(temp.store, RenderPipeline(emptyList()), dispatchers) }
    private val composer by lazy { SheetComposer(renderer, ops, repository, temp.store, dispatchers) }

    private suspend fun documentWithPages(count: Int): Pair<app.openscanner.core.model.DocumentId, List<PageId>> {
        val doc = repository.create(title = "Cards", isDraft = false)
        val ids = (0 until count).map { index ->
            val pageId = Ids.page()
            val original = temp.store.originalFile(doc.id, pageId).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(index.toByte(), 1))
            }
            repository.addPage(
                doc.id,
                original.absolutePath,
                "h$index",
                "capture",
                pageId = pageId,
                width = 100,
                height = 63,
            )
            pageId
        }
        return doc.id to ids
    }

    private fun placements(ids: List<PageId>) = ids.mapIndexed { index, id ->
        SheetPlacement(id, leftMm = 62.2f, topMm = 40f + index * 74f, widthMm = 85.6f, heightMm = 54f)
    }

    @Test
    fun the_sheet_is_an_a4_page_at_200_dpi_and_each_side_is_85_6_by_54_millimetres() = runTest {
        val (doc, ids) = documentWithPages(2)

        composer.compose(doc, PaperPreset.A4, placements(ids))

        val (width, height, pieces) = ops.sheets.single()
        assertThat(width).isEqualTo(1654) // 210 mm at 200 dpi
        assertThat(height).isEqualTo(2339) // 297 mm
        assertThat(pieces).hasSize(2)
        pieces.forEach {
            assertThat(it.width).isAtLeast(674) // 85.6 mm
            assertThat(it.width).isAtMost(676)
            assertThat(it.height).isAtLeast(425) // 54 mm
            assertThat(it.height).isAtMost(427)
        }
        assertThat(pieces[1].top).isGreaterThan(pieces[0].top + pieces[0].height)
    }

    @Test
    fun the_sheet_is_filed_as_a_new_page_that_names_the_paper_and_is_not_turned() = runTest {
        val (doc, ids) = documentWithPages(2)

        val sheet = composer.compose(doc, PaperPreset.A4, placements(ids))!!

        assertThat(repository.pages(doc).map { it.id }).contains(sheet.id)
        assertThat(repository.pages(doc)).hasSize(3)
        assertThat(sheet.recipe.pageSize.preset).isEqualTo(PaperPreset.A4)
        assertThat(sheet.recipe.orientationChecked).isTrue()
        assertThat(File(sheet.originalPath).length()).isGreaterThan(0L)
    }

    @Test
    fun composing_removes_nothing() = runTest {
        val (doc, ids) = documentWithPages(2)

        composer.compose(doc, PaperPreset.A4, placements(ids))

        assertThat(repository.pages(doc).map { it.id }).containsAtLeastElementsIn(ids)
    }

    @Test
    fun a_page_that_cannot_be_rendered_is_left_off_and_a_sheet_of_nothing_is_not_made() = runTest {
        val (doc, ids) = documentWithPages(2)
        ids.forEach { File(repository.page(it)!!.originalPath).delete() }

        assertThat(composer.compose(doc, PaperPreset.A4, placements(ids))).isNull()
        assertThat(repository.pages(doc)).hasSize(2)
    }

    @Test
    fun a_sheet_with_one_side_that_cannot_be_rendered_is_not_made_and_both_pages_stay() = runTest {
        val (doc, ids) = documentWithPages(2)
        File(repository.page(ids[1])!!.originalPath).delete()

        assertThat(composer.compose(doc, PaperPreset.A4, placements(ids))).isNull()
        assertThat(repository.pages(doc)).hasSize(2)
    }

    @Test
    fun a_paper_with_no_size_is_refused() = runTest {
        val (doc, ids) = documentWithPages(1)

        assertThat(composer.compose(doc, PaperPreset.AUTO, placements(ids))).isNull()
    }

    @Test
    fun a_card_measured_a_little_off_id_1_fills_its_box() {
        val box = SheetPlacement(PageId("p"), leftMm = 10f, topMm = 20f, widthMm = 85.6f, heightMm = 53.98f)
        // 1.62 against ID-1's 1.586: 2 % off, snapped.
        assertThat(SheetComposer.fitted(box, 1620, 1000).toList()).containsExactly(10f, 20f, 85.6f, 53.98f).inOrder()
    }

    @Test
    fun a_page_that_is_not_card_shaped_is_fitted_inside_its_box_at_its_own_shape() {
        val box = SheetPlacement(PageId("p"), leftMm = 10f, topMm = 20f, widthMm = 85.6f, heightMm = 53.98f)
        // An A4 page in portrait: as tall as the box, centred across it, never stretched to 85.6 mm wide.
        val (left, top, width, height) = SheetComposer.fitted(box, 2480, 3508).toList()
        assertThat(height).isWithin(1e-3f).of(53.98f)
        assertThat(width).isWithin(1e-2f).of(53.98f * 2480f / 3508f)
        assertThat(top).isWithin(1e-3f).of(20f)
        assertThat(left + width / 2).isWithin(1e-3f).of(10f + 85.6f / 2)
    }
}

