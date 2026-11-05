// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.PipelineStep
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.domain.imaging.StepOutput
import app.openscanner.core.model.Document
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Recipe
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * An export is of what the user approved, and it is reused only while that is still true (FR-EDT-007, M1 1.6-13).
 *
 * The pipeline is replaced by a step that stamps its input, so a render is recognisably *not* the original; everything
 * else - the repository, the renderer, the export cache, the file store - is the real one.
 */
class RenderedPageSourceTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val stamp = object : PipelineStep {
        override val id = "warp"

        override suspend fun process(input: StepInput): OsResult<StepOutput> =
            OsResult.success(StepOutput(input.jpeg + byteArrayOf(rotationMarker(input.recipe)), 10, 20))

        private fun rotationMarker(recipe: Recipe): Byte = (recipe.rotation / 90 + 1).toByte()
    }

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val renderer by lazy { PageRenderer(temp.store, RenderPipeline(listOf(stamp)), dispatchers) }
    private val source by lazy { RenderedPageSource(renderer, { repository.pages(it.id) }, dispatchers) }

    private var exported = 0
    private val exporter = object : Exporter {
        override val format = ExportFormat.PDF

        override suspend fun export(
            document: Document,
            pages: List<ExportPage>,
            spec: ExportSpec,
            destination: String,
        ): ExportArtifact {
            exported++
            java.io.File(destination).apply { parentFile?.mkdirs() }.writeBytes(pages.first().jpeg)
            return ExportArtifact(destination, format, format.mimeType, pages.first().jpeg.size.toLong(), "x.pdf")
        }
    }

    private suspend fun document(): Pair<Document, PageId> {
        val doc = repository.create(title = "Doc", isDraft = false)
        val pageId = Ids.page()
        val original = temp.store.originalFile(doc.id, pageId).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(5, 5, 5))
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = pageId, width = 10, height = 20)
        return repository.document(doc.id)!! to pageId
    }

    private fun exportDocument() = ExportDocument(ExporterRegistry(listOf(exporter)), temp.store, source, dispatchers)

    @Test
    fun the_export_holds_the_render_not_the_original() = runTest {
        val (doc, _) = document()
        val pages = source.pages(doc, ExportSpec(format = ExportFormat.PDF), rendered = true)
        assertThat(pages).hasSize(1)
        assertThat(pages.single().jpeg.toList()).isEqualTo(listOf<Byte>(5, 5, 5, 1))
    }

    @Test
    fun an_edit_changes_what_is_exported() = runTest {
        val (doc, pageId) = document()
        val before = exportDocument().export(doc, ExportSpec(format = ExportFormat.PDF)).getOrNull()!!
        repository.updateRecipe(pageId, repository.page(pageId)!!.recipe.copy(rotation = 90))
        val after = exportDocument().export(doc, ExportSpec(format = ExportFormat.PDF)).getOrNull()!!

        val beforeBytes = java.io.File(before.path).readBytes().toList()
        assertThat(java.io.File(after.path).readBytes().toList()).isNotEqualTo(beforeBytes)
        assertThat(exported).isEqualTo(2)
    }

    @Test
    fun an_unchanged_document_is_served_from_the_cache() = runTest {
        val (doc, _) = document()
        val exportDocument = exportDocument()
        exportDocument.export(doc, ExportSpec(format = ExportFormat.PDF))
        exportDocument.export(doc, ExportSpec(format = ExportFormat.PDF))
        assertThat(exported).isEqualTo(1)
    }

    @Test
    fun the_content_key_names_the_recipe_and_nothing_else_moves_it() = runTest {
        val (doc, pageId) = document()
        val spec = ExportSpec(format = ExportFormat.PDF)
        val first = source.contentKey(doc, spec)
        assertThat(source.contentKey(doc, spec)).isEqualTo(first)
        repository.updateRecipe(pageId, repository.page(pageId)!!.recipe.copy(rotation = 180))
        assertThat(source.contentKey(doc, spec)).isNotEqualTo(first)
    }

    @Test
    fun a_renamed_document_is_exported_again_under_its_new_title() = runTest {
        val (doc, _) = document()
        exportDocument().export(doc, ExportSpec(format = ExportFormat.PDF))
        repository.rename(doc.id, "Renamed")

        exportDocument().export(repository.document(doc.id)!!, ExportSpec(format = ExportFormat.PDF))

        assertThat(exported).isEqualTo(2)
    }

    @Test
    fun a_change_to_the_text_of_a_page_is_a_change_to_its_content_key() = runTest {
        val (doc, _) = document()
        var text = ""
        val withText = RenderedPageSource(renderer, { repository.pages(it.id) }, dispatchers, textStateOf = { text })
        val spec = ExportSpec(format = ExportFormat.PDF)
        val before = withText.contentKey(doc, spec)

        text = "ocr-engine-1|the words"

        assertThat(withText.contentKey(doc, spec)).isNotEqualTo(before)
    }

    @Test
    fun a_text_read_gets_the_pages_without_rendering_them() = runTest {
        val (doc, _) = document()

        val pages = source.pages(doc, ExportSpec(format = ExportFormat.TXT), rendered = false)

        assertThat(pages).hasSize(1)
        assertThat(pages.single().jpeg.toList()).isEqualTo(listOf<Byte>(5, 5, 5))
    }

    @Test
    fun a_page_that_cannot_be_rendered_fails_the_export_and_is_named_not_left_out() = runTest {
        val (doc, pageId) = document()
        java.io.File(repository.page(pageId)!!.originalPath).delete()

        val failure = runCatching { source.pages(doc, ExportSpec(format = ExportFormat.PDF), rendered = true) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(ExportException::class.java)
        assertThat((failure as ExportException).reasonKey).isEqualTo(ExportException.REASON_PAGES_NOT_DRAWN)
        assertThat(failure.pageNumbers).containsExactly(1)
    }

    @Test
    fun the_export_reports_the_page_it_could_not_draw_and_exports_without_it_when_asked() = runTest {
        val (doc, pageId) = document()
        java.io.File(repository.page(pageId)!!.originalPath).delete()
        val second = Ids.page()
        val original = temp.store.originalFile(doc.id, second).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(6, 6, 6))
        }
        repository.addPage(doc.id, original.absolutePath, "h2", "capture", pageId = second, width = 10, height = 20)
        val twoPages = repository.document(doc.id)!!

        val failed = exportDocument().export(twoPages, ExportSpec(ExportFormat.PDF))
        assertThat(failed.isSuccess).isFalse()
        assertThat(failed.errorOrNull()!!.messageKey).isEqualTo(ExportException.REASON_PAGES_NOT_DRAWN)
        assertThat(failed.errorOrNull()!!.pagesNotDrawn).containsExactly(1)

        val without = exportDocument().export(twoPages, ExportSpec(ExportFormat.PDF, skipPages = setOf(0)))
        assertThat(without.isSuccess).isTrue()
        // The one page left is the second page's render.
        assertThat(java.io.File(without.getOrThrow().path).readBytes().take(3)).containsExactly(6.toByte(), 6.toByte(), 6.toByte())
    }

    // ---- the spec is applied to the render (M1 1.11-06)

    private val ops = app.openscanner.core.testing.FakeImageOps()
    private val sized by lazy { RenderedPageSource(renderer, { repository.pages(it.id) }, dispatchers, ops) }

    @Test
    fun a_render_that_is_small_enough_and_at_full_quality_is_left_alone() = runTest {
        val (doc, _) = document()

        val pages = sized.pages(doc, ExportSpec(ExportFormat.PDF, maxLongEdgePx = 2480), rendered = true)

        assertThat(ops.reencodes).isEmpty()
        assertThat(pages.single().jpeg.toList()).isEqualTo(listOf<Byte>(5, 5, 5, 1))
    }

    @Test
    fun a_lower_quality_is_drawn_at_that_quality_and_not_encoded_a_second_time() = runTest {
        val (doc, pageId) = document()

        val pages = sized.pages(doc, ExportSpec(ExportFormat.PDF, quality = 60, maxLongEdgePx = 2480), rendered = true)

        assertThat(ops.reencodes).isEmpty()
        assertThat(pages.single().jpeg.toList()).isEqualTo(listOf<Byte>(5, 5, 5, 1))
        // The page was drawn at 60: its own render beside the one the review screen shows.
        val page = repository.page(pageId)!!
        assertThat(temp.store.renderFile(doc.id, pageId, renderer.renderKey(page, page.recipe, 60)).isFile).isTrue()
    }

    @Test
    fun the_default_quality_is_drawn_at_its_own_quality_not_the_shipped_render() = runTest {
        val (doc, pageId) = document()

        sized.pages(doc, ExportSpec(ExportFormat.PDF), rendered = true)

        // The default export must not keep the 92 render: it is drawn at the default quality, a variant of its own, and nothing is re-encoded.
        assertThat(ops.reencodes).isEmpty()
        val page = repository.page(pageId)!!
        assertThat(temp.store.renderFile(doc.id, pageId, renderer.renderKey(page, page.recipe, ExportSpec.DEFAULT_QUALITY)).isFile).isTrue()
    }

    @Test
    fun a_render_too_big_for_the_spec_is_scaled_down_once_from_the_shipped_render() = runTest {
        val (doc, _) = document()

        val pages = sized.pages(doc, ExportSpec(ExportFormat.PDF, quality = 60, maxLongEdgePx = 15), rendered = true)

        assertThat(ops.reencodes).containsExactly(15 to 60)
        assertThat(pages.single().jpeg.last()).isEqualTo(8.toByte())
    }

    @Test
    fun a_smaller_long_edge_re_encodes_and_the_page_keeps_the_sheet_it_was_rendered_for() = runTest {
        val (doc, _) = document()

        val page = sized.pages(doc, ExportSpec(ExportFormat.PDF, maxLongEdgePx = 15), rendered = true).single()

        assertThat(ops.reencodes).containsExactly(15 to ExportSpec.DEFAULT_QUALITY)
        // The render was 10 x 20; the fake engine says it produced 8 x 8. The sheet is still the render's.
        assertThat(page.sheetWidthPx).isEqualTo(10)
        assertThat(page.sheetHeightPx).isEqualTo(20)
    }

    @Test
    fun one_bit_turns_a_pdf_page_into_a_bilevel_bitmap() = runTest {
        val (doc, _) = document()

        val spec = ExportSpec(ExportFormat.PDF, oneBit = true, maxLongEdgePx = 1240)
        val page = sized.pages(doc, spec, rendered = true).single()

        assertThat(ops.bilevels).containsExactly(1240)
        assertThat(page.bilevel).isNotNull()
        assertThat(page.jpeg).isEmpty()
    }

    @Test
    fun one_bit_means_nothing_to_a_format_that_has_no_bilevel_form() = runTest {
        val (doc, _) = document()

        val page = sized.pages(doc, ExportSpec(ExportFormat.JPG, oneBit = true), rendered = true).single()

        assertThat(ops.bilevels).isEmpty()
        assertThat(page.bilevel).isNull()
    }
}
