// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import app.openscanner.core.common.DeviceTier
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.StillPageDetector
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImportedImage
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * What an import makes of the files it is given (M1 1.12-03, 1.12-04, 1.12-06).
 *
 * The decoders are replaced by ones that answer from the file's own first bytes, so what is under test is the job: which files
 * become which documents, in what order, how progress counts, what is reported when one fails, and that the staged copies
 * do not outlive it. The decoders themselves are proven on the device (`ImageImporterDeviceTest`, `MuPdfRasterizerDeviceTest`).
 */
class ImportJobTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    @get:Rule
    val staging = org.junit.rules.TemporaryFolder()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val persistence by lazy { CapturePersistence(repository, temp.store, dispatchers) }

    private val requested = mutableListOf<DocumentId>()
    private val requester = ProcessingRequester { requested += it }

    /** Pictures: the file's bytes after the signature are the picture. A file whose body is "bad" will not decode. */
    private val images = object : ImageImporter {
        val limits = mutableListOf<Int>()

        override suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage? {
            limits += maxLongEdgePx
            val body = file.readBytes().drop(JPEG.size).toByteArray()
            return if (body.contentEquals("bad".toByteArray())) null else ImportedImage(body, 80, 60)
        }
    }

    /** Documents: the byte after `%PDF-` is the page count, and every page is the file's name and number. */
    private val documents = object : DocumentRasterizer {
        val renders = mutableListOf<Triple<Int, Int, Int>>()

        override suspend fun pageCount(file: File): Int = file.readBytes().getOrNull(PDF.size)?.toInt() ?: 0

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? {
            renders += Triple(index, dpi, maxLongEdgePx)
            return if (index == FAILING_PAGE && file.name.contains("flaky")) {
                null
            } else {
                RasterizedPage("${file.name}#$index".toByteArray(), 100, 140)
            }
        }
    }

    private fun job(tier: DeviceTier = DeviceTier.T1_STANDARD, detector: StillPageDetector? = null) =
        ImportJob(repository, persistence, images, documents, requester, dispatchers, { tier }, { 0L }, detector)

    private fun staged(name: String, signature: ByteArray, body: ByteArray = ByteArray(0)): StagedFile {
        val file = File(staging.root, "staged-$name").apply { writeBytes(signature + body) }
        return StagedFile(file, name)
    }

    private fun jpeg(name: String, body: String = "picture") = staged(name, JPEG, body.toByteArray())

    private fun pdf(name: String, pages: Int) = staged(name, PDF, byteArrayOf(pages.toByte()))

    private suspend fun titlesOf(ids: List<DocumentId>) = ids.map { repository.document(it)!!.title }

    @Test
    fun pictures_become_the_pages_of_one_document_in_the_order_they_were_chosen() = runTest {
        val files = listOf(jpeg("a.jpg", "one"), jpeg("b.jpg", "two"), jpeg("c.jpg", "three"))
        val outcome = job().run(ImportRequest(files))

        assertThat(outcome.documents).hasSize(1)
        assertThat(outcome.pagesImported).isEqualTo(3)
        val pages = repository.pages(outcome.documents.single())
        assertThat(pages.map { File(it.originalPath).readText() }).containsExactly("one", "two", "three").inOrder()
        assertThat(repository.document(outcome.documents.single())!!.sourceMode).isEqualTo(SourceMode.IMPORT)
        assertThat(repository.document(outcome.documents.single())!!.title).startsWith("Imported ")
    }

    @Test
    fun each_pdf_is_a_document_of_its_own_named_after_the_file_with_one_page_per_page() = runTest {
        val outcome = job().run(ImportRequest(listOf(pdf("Contract.pdf", 3), pdf("Receipt.pdf", 1))))

        assertThat(titlesOf(outcome.documents)).containsExactly("Contract", "Receipt").inOrder()
        assertThat(repository.pages(outcome.documents[0])).hasSize(3)
        assertThat(repository.pages(outcome.documents[1])).hasSize(1)
        assertThat(File(repository.pages(outcome.documents[0])[1].originalPath).readText()).endsWith("#1")
    }

    @Test
    fun pictures_and_documents_in_one_request_make_a_gallery_document_and_one_per_pdf() = runTest {
        val outcome = job().run(ImportRequest(listOf(pdf("Scan.pdf", 2), jpeg("a.jpg"), jpeg("b.jpg"))))

        assertThat(outcome.documents).hasSize(2)
        // The pictures are imported first: they are the pages the person chose together.
        assertThat(repository.pages(outcome.documents[0])).hasSize(2)
        assertThat(repository.document(outcome.documents[1])!!.title).isEqualTo("Scan")
    }

    @Test
    fun a_target_document_gets_every_page_appended_and_no_new_document_is_made() = runTest {
        val target = repository.create(title = "Existing", isDraft = false)
        persistence.persistPage(target.id, { java.io.ByteArrayInputStream(byteArrayOf(1)) }, 10, 10)

        val outcome = job().run(ImportRequest(listOf(jpeg("a.jpg"), pdf("More.pdf", 2)), target = target.id))

        assertThat(outcome.documents).containsExactly(target.id)
        assertThat(repository.pages(target.id)).hasSize(4)
        assertThat(repository.document(target.id)!!.title).isEqualTo("Existing")
    }

    @Test
    fun a_file_that_cannot_be_read_is_reported_by_name_and_the_rest_still_come_in() = runTest {
        val files = listOf(jpeg("good.jpg"), jpeg("broken.jpg", "bad"), staged("notes.txt", "hello".toByteArray()))
        val outcome = job().run(ImportRequest(files))

        assertThat(outcome.pagesImported).isEqualTo(1)
        assertThat(outcome.failed).containsExactly("notes.txt", "broken.jpg")
        assertThat(outcome.isTotalFailure).isFalse()
    }

    @Test
    fun a_page_that_will_not_draw_is_reported_with_its_number_and_the_other_pages_still_come_in() = runTest {
        val outcome = job().run(ImportRequest(listOf(pdf("flaky.pdf", 3))))

        assertThat(outcome.pagesImported).isEqualTo(2)
        assertThat(outcome.failed).containsExactly("flaky.pdf (2)")
        assertThat(repository.pages(outcome.documents.single())).hasSize(2)
    }

    @Test
    fun a_request_that_imports_nothing_makes_no_document_and_is_a_total_failure() = runTest {
        val outcome = job().run(ImportRequest(listOf(jpeg("broken.jpg", "bad"), pdf("empty.pdf", 0))))

        assertThat(outcome.isTotalFailure).isTrue()
        assertThat(outcome.documents).isEmpty()
        assertThat(store.documentRow("any")).isNull()
        assertThat(requested).isEmpty()
    }

    @Test
    fun progress_counts_pages_not_files() = runTest {
        val seen = mutableListOf<Pair<Int, Int>>()

        job().run(ImportRequest(listOf(pdf("a.pdf", 3), jpeg("b.jpg")))) { done, total -> seen += done to total }

        assertThat(seen.first()).isEqualTo(0 to 4)
        assertThat(seen.last()).isEqualTo(4 to 4)
        assertThat(seen.map { it.first }).isInOrder()
    }

    @Test
    fun every_document_that_gained_pages_is_handed_to_the_pipeline_once() = runTest {
        val outcome = job().run(ImportRequest(listOf(jpeg("a.jpg"), jpeg("b.jpg"), pdf("c.pdf", 2))))

        assertThat(requested).containsExactlyElementsIn(outcome.documents)
        assertThat(requested.toSet()).hasSize(requested.size)
    }

    @Test
    fun the_staged_copies_are_gone_when_it_is_done_whether_or_not_it_worked() = runTest {
        val good = jpeg("a.jpg")
        val bad = jpeg("b.jpg", "bad")

        job().run(ImportRequest(listOf(good, bad)))

        assertThat(good.file.exists()).isFalse()
        assertThat(bad.file.exists()).isFalse()
    }

    @Test
    fun a_small_device_draws_smaller_pages_and_keeps_smaller_pictures() = runTest {
        job(DeviceTier.T0_LITE).run(ImportRequest(listOf(pdf("a.pdf", 1), jpeg("b.jpg"))))

        val small = ImportLimits.of(DeviceTier.T0_LITE)
        assertThat(documents.renders.single()).isEqualTo(Triple(0, 300, small.pageLongEdgePx))
        assertThat(images.limits.single()).isEqualTo(small.pictureLongEdgePx)
        assertThat(small.pageLongEdgePx).isLessThan(ImportLimits.of(DeviceTier.T2_FLAGSHIP).pageLongEdgePx)
    }

    @Test
    fun a_picture_is_cropped_to_the_page_found_in_it_and_a_pdf_page_is_not_looked_at() = runTest {
        val searched = mutableListOf<String>()
        val found = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f))
        val detector = StillPageDetector { path, _ ->
            searched += path
            Detection(found, 0.9f, DetectionSource.CLASSIC)
        }

        val outcome = job(detector = detector).run(ImportRequest(listOf(jpeg("a.jpg"), pdf("b.pdf", 1))))

        val picturePage = repository.pages(outcome.documents[0]).single()
        assertThat(picturePage.recipe.quad).isEqualTo(found)
        assertThat(picturePage.recipe.capturedQuad).isEqualTo(found)
        assertThat(searched).hasSize(1)
        assertThat(repository.pages(outcome.documents[1]).single().recipe.quad).isNull()
    }

    @Test
    fun a_picture_with_no_page_keeps_the_whole_picture_and_a_detector_that_throws_fails_nothing() = runTest {
        val none = StillPageDetector { _, _ -> null }
        val broken = StillPageDetector { _, _ -> error("the detector fell over") }

        val first = job(detector = none).run(ImportRequest(listOf(jpeg("a.jpg"))))
        val second = job(detector = broken).run(ImportRequest(listOf(jpeg("b.jpg"))))

        assertThat(repository.pages(first.documents.single()).single().recipe.quad).isNull()
        assertThat(second.pagesImported).isEqualTo(1)
        assertThat(repository.pages(second.documents.single()).single().recipe.quad).isNull()
    }

    private companion object {
        const val FAILING_PAGE = 1
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val PDF = "%PDF-".toByteArray()
    }
}
