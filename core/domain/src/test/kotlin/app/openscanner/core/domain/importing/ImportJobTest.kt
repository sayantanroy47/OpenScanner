// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import app.openscanner.core.common.DeviceTier
import app.openscanner.core.data.capture.CapturePersistence
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.CheckedDetection
import app.openscanner.core.domain.imaging.StillPageDetector
import app.openscanner.core.domain.pipeline.ProcessingRequester
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionHints
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImportedImage
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PageRenderer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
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

        /** The files a page loop opened, one entry per opening. */
        val openings = mutableListOf<File>()

        override suspend fun pageCount(file: File): Int = file.readBytes().getOrNull(PDF.size)?.toInt() ?: 0

        /** A file named `locked…` is a PDF a password protects: it has no pages to read until a password is given (DT2-022). */
        override suspend fun openFailure(file: File): PdfOpenFailure? =
            if (file.name.contains("locked")) PdfOpenFailure.PASSWORD_REQUIRED else null

        override suspend fun <T> withPages(file: File, block: suspend (PageRenderer) -> T): T {
            openings += file
            return super.withPages(file, block)
        }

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
    fun a_file_that_could_not_be_copied_in_is_reported_by_name_with_the_rest() = runTest {
        val outcome = job().run(ImportRequest(listOf(jpeg("a.jpg", "one")), unreadable = listOf("gone.jpg")))

        assertThat(outcome.pagesImported).isEqualTo(1)
        assertThat(outcome.failed).containsExactly("gone.jpg")
    }

    @Test
    fun a_pdf_that_needs_a_password_is_left_out_and_named_as_protected_not_as_damaged() = runTest {
        val outcome = job().run(
            ImportRequest(listOf(staged("dt2_locked.pdf", PDF, byteArrayOf(0)), jpeg("a.jpg", "one"))),
        )

        assertThat(outcome.pagesImported).isEqualTo(1)
        assertThat(outcome.failed).containsExactly("dt2_locked.pdf")
        // The screen says why: a protected file is named apart from one that is unreadable.
        assertThat(outcome.protectedFiles).containsExactly("dt2_locked.pdf")
    }

    @Test
    fun a_pdf_with_no_pages_and_no_password_is_left_out_without_the_protected_reason() = runTest {
        val outcome = job().run(ImportRequest(listOf(staged("broken.pdf", PDF, byteArrayOf(0)))))

        assertThat(outcome.failed).containsExactly("broken.pdf")
        assertThat(outcome.protectedFiles).isEmpty()
    }

    @Test
    fun a_document_made_from_one_file_records_that_files_hash_and_one_made_from_several_does_not() = runTest {
        // A9-D01: the hash staging took is kept on the document, so importing the same file again warns.
        val single = job().run(ImportRequest(listOf(pdf("lease.pdf", 2).copy(sha256 = "aa11"))))
        val several = job().run(
            ImportRequest(listOf(jpeg("a.jpg", "one").copy(sha256 = "bb22"), jpeg("b.jpg", "two").copy(sha256 = "cc33"))),
        )
        val one = job().run(ImportRequest(listOf(jpeg("c.jpg", "three").copy(sha256 = "dd44"))))

        assertThat(store.documents.byId(single.documents.single().value)!!.contentSha256).isEqualTo("aa11")
        assertThat(store.documents.byId(several.documents.single().value)!!.contentSha256).isNull()
        assertThat(store.documents.byId(one.documents.single().value)!!.contentSha256).isEqualTo("dd44")
    }

    @Test
    fun the_app_that_shared_the_files_is_kept_on_the_document_it_made() = runTest {
        val outcome = job().run(ImportRequest(listOf(jpeg("a.jpg")), sourceApp = "Gallery"))

        assertThat(repository.document(outcome.documents.single())!!.sourceApp).isEqualTo("Gallery")
    }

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
        // "Imported" and the time is a stand-in, so automatic naming may replace it (critique 2026-10-26).
        assertThat(repository.document(outcome.documents.single())!!.titleLocked).isFalse()
    }

    @Test
    fun one_picture_keeps_its_file_name_and_automatic_naming_leaves_it_alone() = runTest {
        val outcome = job().run(ImportRequest(listOf(jpeg("Tenancy letter.jpg"))))

        val document = repository.document(outcome.documents.single())!!
        assertThat(document.title).isEqualTo("Tenancy letter")
        assertThat(document.titleLocked).isTrue()
    }

    @Test
    fun each_pdf_is_a_pdf_document_of_its_own_named_after_the_file() = runTest {
        val outcome = job().run(ImportRequest(listOf(pdf("Contract.pdf", 3), pdf("Receipt.pdf", 1))))

        assertThat(titlesOf(outcome.documents)).containsExactly("Contract", "Receipt").inOrder()
        assertThat(outcome.pagesImported).isEqualTo(4)
        outcome.documents.forEach { id ->
            assertThat(repository.document(id)!!.kind).isEqualTo(DocumentKind.PDF)
            // A PDF document is its file, not a set of page scans.
            assertThat(repository.pages(id)).isEmpty()
        }
        assertThat(repository.document(outcome.documents[0])!!.pageCount).isEqualTo(3)
        assertThat(repository.document(outcome.documents[1])!!.pageCount).isEqualTo(1)
    }

    @Test
    fun a_pdf_is_kept_exactly_as_it_was_given_with_a_cover_of_its_first_page() = runTest {
        val source = pdf("Contract.pdf", 3)
        val bytes = source.file.readBytes()

        val outcome = job().run(ImportRequest(listOf(source)))

        val id = outcome.documents.single()
        assertThat(repository.pdfFile(id)!!.readBytes()).isEqualTo(bytes)
        assertThat(repository.document(id)!!.coverThumbPath).isNotNull()
        // The fake rasterizer draws "<staged name>#<page>"; the cover is page 0.
        assertThat(File(repository.document(id)!!.coverThumbPath!!).readText()).endsWith("#0")
    }

    @Test
    fun a_pdf_database_row_a_stopped_run_left_with_no_file_is_made_again_under_its_id() = runTest {
        // R14a-005: a run stopped during the copy leaves the row, its ledger names the id, and there is no file. The import must make
        // the file under that id, not report the row as a kept document that cannot be opened.
        val planned = DocumentId("planned-pdf")
        repository.create(title = "Contract", kind = DocumentKind.PDF, sourceMode = SourceMode.IMPORT, id = planned)
        val request = ImportRequest(listOf(pdf("Contract.pdf", 3)))
        ImportLedger.fileFor(request)!!.writeText("OSIMPORT 1\nO 0 ${planned.value}\n")

        val outcome = job().run(request)

        assertThat(outcome.documents).containsExactly(planned)
        assertThat(outcome.failed).isEmpty()
        assertThat(repository.pdfFile(planned)).isNotNull()
    }

    @Test
    fun a_pdf_document_is_not_queued_for_the_pipeline_because_it_has_no_pages_to_read() = runTest {
        job().run(ImportRequest(listOf(pdf("Contract.pdf", 3))))

        assertThat(requested).isEmpty()
    }

    @Test
    fun pictures_and_documents_in_one_request_make_a_gallery_document_and_one_pdf_document_per_pdf() = runTest {
        val outcome = job().run(ImportRequest(listOf(pdf("Scan.pdf", 2), jpeg("a.jpg"), jpeg("b.jpg"))))

        assertThat(outcome.documents).hasSize(2)
        // The pictures are imported first: they are the pages the person chose together.
        assertThat(repository.pages(outcome.documents[0])).hasSize(2)
        assertThat(repository.document(outcome.documents[1])!!.title).isEqualTo("Scan")
        assertThat(repository.document(outcome.documents[1])!!.kind).isEqualTo(DocumentKind.PDF)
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
    fun the_pages_made_from_pictures_are_named_for_the_crop_check_and_pdf_pages_are_not() = runTest {
        val target = repository.create(title = "Existing", isDraft = false)

        val outcome = job().run(ImportRequest(listOf(jpeg("a.jpg"), pdf("More.pdf", 2), jpeg("b.jpg")), target = target.id))

        val pages = repository.pages(target.id)
        assertThat(pages).hasSize(4)
        // Pictures first, in the order given; the two drawn PDF pages are pages edge to edge and are not asked about.
        assertThat(outcome.checkPages).containsExactly(pages[0].id, pages[1].id).inOrder()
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
        // A PDF inserted into a scan is drawn page by page, so a page that will not draw is a page missing from the scan.
        val scan = repository.create(title = "Scan", isDraft = false)
        val outcome = job().run(ImportRequest(listOf(pdf("flaky.pdf", 3)), target = scan.id))

        assertThat(outcome.pagesImported).isEqualTo(2)
        assertThat(outcome.failed).containsExactly("flaky.pdf (2)")
        assertThat(repository.pages(scan.id)).hasSize(2)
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
    fun progress_counts_pages_of_scans_and_one_unit_per_pdf_document() = runTest {
        val seen = mutableListOf<Pair<Int, Int>>()

        job().run(ImportRequest(listOf(pdf("a.pdf", 3), jpeg("b.jpg")))) { done, total -> seen += done to total }

        // One picture and one PDF document: a PDF is kept as a file, so it is one step, not one per page.
        assertThat(seen.first()).isEqualTo(0 to 2)
        assertThat(seen.last()).isEqualTo(2 to 2)
        assertThat(seen.map { it.first }).isInOrder()
    }

    @Test
    fun a_kept_pdf_has_its_text_read_page_by_page_as_part_of_the_import() = runTest {
        // A9-D02: the PDF's own text is read into the index while the import runs, and the progress counts its pages.
        val read = mutableListOf<Int>()
        val pdfDocument = object : app.openscanner.engine.pdf.viewer.PdfDocument {
            override val pageCount: Int = 3

            override suspend fun pageSize(index: Int) = app.openscanner.engine.pdf.viewer.PdfSize(595f, 842f)

            override suspend fun pageLabel(index: Int) = "${index + 1}"

            override suspend fun outline() = emptyList<app.openscanner.engine.pdf.viewer.PdfOutlineItem>()

            override suspend fun links(index: Int) = emptyList<app.openscanner.engine.pdf.viewer.PdfLink>()

            override suspend fun renderTile(request: app.openscanner.engine.pdf.viewer.TileRequest) = null

            override suspend fun pageText(index: Int): app.openscanner.engine.pdf.viewer.PdfPageText {
                read += index
                return app.openscanner.engine.pdf.viewer.PdfPageText.EMPTY
            }

            override suspend fun close() = Unit
        }
        val engine = object : app.openscanner.engine.pdf.viewer.PdfEngine {
            override suspend fun open(source: app.openscanner.engine.pdf.viewer.PdfSource, password: String?) = pdfDocument
        }
        val text = PdfTextIndex(repository, engine, dispatchers)
        val job =
            ImportJob(
                repository,
                persistence,
                images,
                documents,
                requester,
                dispatchers,
                { DeviceTier.T1_STANDARD },
                { 0L },
                pdfText = text,
            )
        val seen = mutableListOf<Pair<Int, Int>>()

        val outcome = job.run(ImportRequest(listOf(pdf("lease.pdf", 3)))) { done, total -> seen += done to total }

        assertThat(read).containsExactly(0, 1, 2).inOrder()
        assertThat(seen.first()).isEqualTo(0 to 4)
        assertThat(seen.last()).isEqualTo(4 to 4)
        assertThat(seen.map { it.first }).isInOrder()
        assertThat(repository.pdfTextMark(outcome.documents.single())).isNotNull()
    }

    @Test
    fun a_kept_pdf_named_like_a_camera_s_file_may_be_renamed_and_one_a_person_named_may_not() = runTest {
        val machine = job().run(ImportRequest(listOf(pdf("scan_0012.pdf", 1)))).documents.single()
        val person = job().run(ImportRequest(listOf(pdf("Lease agreement.pdf", 1)))).documents.single()

        assertThat(repository.document(machine)!!.titleLocked).isFalse()
        assertThat(repository.document(person)!!.titleLocked).isTrue()
    }

    @Test
    fun progress_counts_the_pages_of_a_pdf_inserted_into_a_scan() = runTest {
        val scan = repository.create(title = "Scan", isDraft = false)
        val seen = mutableListOf<Pair<Int, Int>>()

        job().run(ImportRequest(listOf(pdf("a.pdf", 3)), target = scan.id)) { done, total -> seen += done to total }

        assertThat(seen.first()).isEqualTo(0 to 3)
        assertThat(seen.last()).isEqualTo(3 to 3)
    }

    @Test
    fun every_scan_that_gained_pages_is_handed_to_the_pipeline_once() = runTest {
        val outcome = job().run(ImportRequest(listOf(jpeg("a.jpg"), jpeg("b.jpg"), pdf("c.pdf", 2))))

        // The gallery of pictures is a scan and is queued; the PDF document is not.
        assertThat(requested).containsExactly(outcome.documents[0])
        assertThat(requested.toSet()).hasSize(requested.size)
    }

    @Test
    fun an_import_stopped_part_way_still_hands_the_pages_it_made_to_the_pipeline() = runTest {
        // R02-005: the work sheet's Stop (or the system) cancels the run after the first picture is in. That page is in the library
        // and must be drawn and read like any other, not left with no render until something else touches its document.
        var calls = 0
        val stopping = object : ImageImporter {
            override suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage? {
                if (++calls == 2) throw kotlinx.coroutines.CancellationException("stopped")
                return ImportedImage(file.readBytes().drop(JPEG.size).toByteArray(), 80, 60)
            }
        }
        val job = ImportJob(repository, persistence, stopping, documents, requester, dispatchers, { DeviceTier.T1_STANDARD }, { 0L })

        val thrown = runCatching { job.run(ImportRequest(listOf(jpeg("a.jpg", "one"), jpeg("b.jpg", "two")))) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(kotlinx.coroutines.CancellationException::class.java)
        assertThat(requested).hasSize(1)
        assertThat(repository.pages(requested.single())).hasSize(1)
    }

    /** The ledgers left in the staging folder: none once an import is over. */
    private fun ledgers(): List<File> = staging.root.listFiles().orEmpty().filter { it.name.endsWith(".ledger") }

    @Test
    fun an_import_stopped_by_the_system_goes_on_where_it_stopped_when_it_runs_again() = runTest {
        // R02-011: the first run handles a.jpg and b.jpg (which fails) and is stopped at c.jpg; WorkManager runs it again.
        var stopAt: String? = "two-c"
        val stopping = object : ImageImporter {
            override suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage? {
                val body = file.readBytes().drop(JPEG.size).toByteArray()
                if (String(body) == stopAt) {
                    stopAt = null
                    throw kotlinx.coroutines.CancellationException("stopped")
                }
                return if (body.contentEquals("bad".toByteArray())) null else ImportedImage(body, 80, 60)
            }
        }
        val job = ImportJob(repository, persistence, stopping, documents, requester, dispatchers, { DeviceTier.T1_STANDARD }, { 0L })
        val a = jpeg("a.jpg", "one-a")
        val b = jpeg("b.jpg", "bad")
        val c = jpeg("c.jpg", "two-c")
        val request = ImportRequest(listOf(a, b, c))

        val stopped = runCatching { job.run(request) }.exceptionOrNull()

        assertThat(stopped).isInstanceOf(kotlinx.coroutines.CancellationException::class.java)
        // Each handled file went as soon as it was handled; the one still to do, and the ledger, stay for the next run.
        assertThat(a.file.exists()).isFalse()
        assertThat(b.file.exists()).isFalse()
        assertThat(c.file.exists()).isTrue()
        assertThat(ledgers()).hasSize(1)
        val first = requested.single()

        val outcome = job.run(request)

        // The same document, with each picture once, and only the file that really failed named.
        assertThat(outcome.documents).containsExactly(first)
        assertThat(store.documents.countLive()).isEqualTo(1)
        assertThat(repository.pages(first).map { File(it.originalPath).readText() }).containsExactly("one-a", "two-c").inOrder()
        assertThat(outcome.pagesImported).isEqualTo(2)
        assertThat(outcome.failed).containsExactly("b.jpg")
        assertThat(outcome.checkPages).hasSize(2)
        assertThat(c.file.exists()).isFalse()
        assertThat(ledgers()).isEmpty()
    }

    @Test
    fun a_run_killed_after_a_page_was_saved_but_before_it_was_recorded_does_not_add_it_twice() = runTest {
        // R02-011: the process dies right after the second picture's page row is written (here, in its crop step): nothing after
        // that runs, no finally included. The run WorkManager starts after the restart must find that page, not add a copy.
        var looks = 0
        val dying = object : StillPageDetector {
            override suspend fun detect(path: String, hints: DetectionHints): Detection? = null

            override suspend fun fillsFrame(path: String): Boolean {
                if (++looks == 2) throw kotlinx.coroutines.CancellationException("process died")
                return false
            }
        }
        val request = ImportRequest(listOf(jpeg("a.jpg", "one"), jpeg("b.jpg", "two"), jpeg("c.jpg", "three")))

        runCatching { job(detector = dying).run(request) }
        val outcome = job(detector = dying).run(request)

        val id = outcome.documents.single()
        assertThat(repository.pages(id).map { File(it.originalPath).readText() }).containsExactly("one", "two", "three").inOrder()
        assertThat(outcome.pagesImported).isEqualTo(3)
        assertThat(outcome.failed).isEmpty()
        assertThat(store.documents.countLive()).isEqualTo(1)
        assertThat(ledgers()).isEmpty()
    }

    @Test
    fun a_pdf_drawn_into_a_scan_and_stopped_part_way_goes_on_from_the_next_page_in_the_same_scan() = runTest {
        val file = pdf("Contract.pdf", 3)
        val request = ImportRequest(listOf(file), pdfs = PdfImportMode.SCAN)
        // Stopped once the second page is in and recorded: the progress report for it is where the stop lands.
        val stopped = runCatching {
            job().run(request) { done, _ -> if (done == 2) throw kotlinx.coroutines.CancellationException("stopped") }
        }.exceptionOrNull()
        assertThat(stopped).isInstanceOf(kotlinx.coroutines.CancellationException::class.java)

        val outcome = job().run(request)

        val id = outcome.documents.single()
        assertThat(repository.pages(id).map { File(it.originalPath).readText() }).containsExactly(
            "staged-Contract.pdf#0", "staged-Contract.pdf#1", "staged-Contract.pdf#2",
        ).inOrder()
        assertThat(outcome.pagesImported).isEqualTo(3)
        assertThat(file.file.exists()).isFalse()
    }

    @Test
    fun an_import_where_every_file_fails_makes_nothing_names_every_file_and_leaves_nothing_behind() = runTest {
        val files = listOf(jpeg("a.jpg", "bad"), jpeg("b.jpg", "bad"), staged("c.bin", byteArrayOf(1, 2, 3)))

        val outcome = job().run(ImportRequest(files))

        assertThat(outcome.isTotalFailure).isTrue()
        assertThat(outcome.documents).isEmpty()
        assertThat(outcome.failed).containsExactly("c.bin", "a.jpg", "b.jpg")
        assertThat(files.none { it.file.exists() }).isTrue()
        assertThat(ledgers()).isEmpty()
        assertThat(requested).isEmpty()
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
    fun a_staging_batch_folder_goes_with_its_files_but_a_callers_own_folder_stays() = runTest {
        val batch = File(staging.root, "batch").apply { mkdirs() }
        File(batch, ImportStager.BATCH_MARKER).createNewFile()
        val inBatch = StagedFile(File(batch, "000-a.jpg").apply { writeBytes(JPEG + "picture".toByteArray()) }, "a.jpg")
        val own = File(staging.root, "own").apply { mkdirs() }
        val inOwn = StagedFile(File(own, "b.jpg").apply { writeBytes(JPEG + "picture".toByteArray()) }, "b.jpg")

        job().run(ImportRequest(listOf(inBatch, inOwn)))

        assertThat(batch.exists()).isFalse()
        assertThat(own.exists()).isTrue()
        assertThat(inOwn.file.exists()).isFalse()
    }

    @Test
    fun a_small_device_draws_smaller_pages_and_keeps_smaller_pictures() = runTest {
        val scan = repository.create(title = "Scan", isDraft = false)
        job(DeviceTier.T0_LITE).run(ImportRequest(listOf(pdf("a.pdf", 1), jpeg("b.jpg")), target = scan.id))

        val small = ImportLimits.of(DeviceTier.T0_LITE)
        assertThat(documents.renders.single()).isEqualTo(Triple(0, 300, small.pageLongEdgePx))
        assertThat(images.limits.single()).isEqualTo(small.pictureLongEdgePx)
        assertThat(small.pageLongEdgePx).isLessThan(ImportLimits.of(DeviceTier.T2_FLAGSHIP).pageLongEdgePx)
    }

    @Test
    fun a_pdf_drawn_into_a_scan_is_opened_once_for_all_its_pages() = runTest {
        job().run(ImportRequest(listOf(pdf("Contract.pdf", 3)), pdfs = PdfImportMode.SCAN))

        // One reader for the file: a rasterizer that reopened it for every page would parse a three-page PDF three times.
        assertThat(documents.openings).hasSize(1)
        assertThat(documents.renders.map { it.first }).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun a_pdf_document_draws_only_a_small_cover_whatever_the_device() = runTest {
        job(DeviceTier.T0_LITE).run(ImportRequest(listOf(pdf("a.pdf", 1))))

        // The cover is for the library card: one page at 150 dpi, 720 pixels on its long edge, on every tier.
        assertThat(documents.renders.single()).isEqualTo(Triple(0, 150, 720))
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
        // A kept PDF is a PDF document with no page rows of its own: the viewer reads the file, so there is no page to crop.
        assertThat(repository.pages(outcome.documents[1])).isEmpty()
    }

    @Test
    fun an_outline_that_is_probably_not_the_page_is_kept_and_marked_for_a_look() = runTest {
        val found = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f))
        val detector = object : StillPageDetector {
            override suspend fun detect(path: String, hints: DetectionHints): Detection? = error("the import asks for the check")

            override suspend fun detectChecked(path: String) =
                CheckedDetection(Detection(found, 0.9f, DetectionSource.ML), doubtful = true)
        }

        val outcome = job(detector = detector).run(ImportRequest(listOf(jpeg("a.jpg"))))

        val page = repository.pages(outcome.documents.single()).single()
        assertThat(page.recipe.quad).isEqualTo(found)
        assertThat(page.cropDoubtful).isTrue()
    }

    @Test
    fun a_picture_whose_page_runs_to_its_border_is_kept_whole_and_not_marked() = runTest {
        // S10: the still chain answers the whole picture, sure of it, when the page runs to the border on every side.
        val detector = object : StillPageDetector {
            override suspend fun detect(path: String, hints: DetectionHints): Detection? = error("the import asks for the check")

            override suspend fun detectChecked(path: String) =
                CheckedDetection(Detection(Quad.FULL, 0.9f, DetectionSource.ML), doubtful = false)
        }

        val outcome = job(detector = detector).run(ImportRequest(listOf(jpeg("a.jpg"))))

        val page = repository.pages(outcome.documents.single()).single()
        assertThat(page.recipe.quad).isNull()
        assertThat(page.cropDoubtful).isFalse()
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

    @Test
    fun a_pdf_turned_into_a_scan_has_each_page_drawn_into_a_new_scan_document() = runTest {
        val outcome = job().run(ImportRequest(listOf(pdf("Contract.pdf", 3)), pdfs = PdfImportMode.SCAN))

        assertThat(outcome.pagesImported).isEqualTo(3)
        val id = outcome.documents.single()
        assertThat(repository.document(id)!!.kind).isEqualTo(DocumentKind.SCAN)
        assertThat(repository.document(id)!!.title).isEqualTo("Contract")
        assertThat(repository.pages(id).map { File(it.originalPath).readText() }).containsExactly(
            "staged-Contract.pdf#0", "staged-Contract.pdf#1", "staged-Contract.pdf#2",
        ).inOrder()
        // A scan has pages to read, so the pipeline is asked for it, as it is for a picture.
        assertThat(requested).containsExactly(id)
    }

    @Test
    fun a_pdf_turned_into_a_scan_is_drawn_at_the_scan_resolution_and_counts_its_pages_for_progress() = runTest {
        val seen = mutableListOf<Pair<Int, Int>>()

        job(DeviceTier.T1_STANDARD).run(ImportRequest(listOf(pdf("a.pdf", 2)), pdfs = PdfImportMode.SCAN)) { done, total ->
            seen += done to total
        }

        assertThat(documents.renders.map { it.second }).containsExactly(300, 300).inOrder()
        assertThat(seen.first()).isEqualTo(0 to 2)
        assertThat(seen.last()).isEqualTo(2 to 2)
    }

    @Test
    fun a_pdf_inserted_into_a_scan_is_drawn_into_it_whatever_the_mode() = runTest {
        val scan = repository.create(title = "Scan", isDraft = false)

        val outcome = job().run(ImportRequest(listOf(pdf("a.pdf", 2)), target = scan.id, pdfs = PdfImportMode.DOCUMENT))

        assertThat(outcome.documents).containsExactly(scan.id)
        assertThat(repository.pages(scan.id)).hasSize(2)
    }

    @Test
    fun two_pdfs_turned_into_scans_make_one_scan_each() = runTest {
        val outcome = job().run(ImportRequest(listOf(pdf("a.pdf", 1), pdf("b.pdf", 2)), pdfs = PdfImportMode.SCAN))

        assertThat(outcome.documents).hasSize(2)
        outcome.documents.forEach { assertThat(repository.document(it)!!.kind).isEqualTo(DocumentKind.SCAN) }
        assertThat(outcome.pagesImported).isEqualTo(3)
    }

    private companion object {
        const val FAILING_PAGE = 1
        val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val PDF = "%PDF-".toByteArray()
    }
}
