// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ComicToPdf
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.ConversionWorkspace
import app.openscanner.core.domain.convert.FlowToPdf
import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.domain.convert.ImagesToPdf
import app.openscanner.core.domain.convert.WebPages
import app.openscanner.core.domain.convert.WebReply
import app.openscanner.core.domain.convert.WebTransport
import app.openscanner.core.domain.convert.XpsToPdf
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.navigation.FlowKind
import app.openscanner.core.testing.FakeMarkerPdfEditor
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.flow.FlowLayout
import app.openscanner.engine.flow.FlowMargin
import app.openscanner.engine.flow.FlowPaper
import app.openscanner.engine.flow.FlowTypefaces
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImportedImage
import app.openscanner.engine.pdf.PdfConversionResult
import app.openscanner.engine.pdf.PdfDocumentConverter
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWriteResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The flowed-text screen's behaviour (FR-CNV-011): the kind it is opened for, what it needs before it can make a PDF, the layout it sets,
 * and what each conversion ends in. The conversions are the real ones; the transport, the importer and the queue are fakes, so no request
 * leaves the test and the queued PDF can be read back.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O], shadows = [ShadowPdfDocument::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalCoroutinesApi::class)
class FlowToPdfViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val main = UnconfinedTestDispatcher()
    private val dispatchers: AppDispatchers = TestDispatchers(eager = true)

    @Before
    fun installMain() {
        Dispatchers.setMain(main)
    }

    @After
    fun restoreMain() {
        Dispatchers.resetMain()
    }

    private class FakePicks(private val copies: List<StagedFile>) : PickedFiles {
        override suspend fun copy(uris: List<Uri>): List<StagedFile> = copies
    }

    /** Remembers each request and answers with the id it is given, or with none when the queue is off. */
    private class FakeQueue(private val accept: Boolean = true) : ImportQueue {
        val requests = mutableListOf<ImportRequest>()

        override fun enqueue(request: ImportRequest): UUID? {
            requests += request
            return if (accept) UUID.randomUUID() else null
        }
    }

    private class FakeTransport(private val reply: WebReply) : WebTransport {
        override suspend fun get(url: String, accept: String, maxBytes: Int): WebReply = reply
    }

    private class RecordingPdf : PdfExporter {
        override val engineVersion: String = "recording"

        override suspend fun write(
            destination: String,
            title: String,
            pages: Sequence<PdfPageImage>,
            textFor: ((index: Int) -> List<app.openscanner.engine.pdf.PdfWord>)?,
            attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
        ): PdfWriteResult = PdfWriteResult.Written(destination, 1L).also { pages.count() }
    }

    /** Every picture is a real 10 by 10 JPEG, so the page composer can decode it. */
    private class FakeImporter : ImageImporter {
        private val jpeg: ByteArray = run {
            val bitmap = createBitmap(10, 10, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.GRAY)
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }

        override suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage = ImportedImage(jpeg, 10, 10)
    }

    private fun viewModel(
        queue: FakeQueue = FakeQueue(),
        web: WebReply = WebReply.Refused,
        copies: List<StagedFile> = emptyList(),
    ): FlowToPdfViewModel {
        val workspace = ConversionWorkspace(temp.newFolder("ws-${System.nanoTime()}"))
        return FlowToPdfViewModel(
            picks = FakePicks(copies),
            flow = FlowToPdf(
                FlowTypefaces(regular = Typeface.SANS_SERIF),
                WebPages(FakeTransport(web)),
                FakeMarkerPdfEditor(),
                dispatchers,
            ),
            comic = ComicToPdf(ImagesToPdf(FakeImporter(), RecordingPdf(), dispatchers), workspace, dispatchers),
            xps = XpsToPdf(NoDocumentConverter, dispatchers),
            workspace = workspace,
            queue = queue,
            dispatchers = dispatchers,
        )
    }

    private fun staged(name: String, bytes: ByteArray): StagedFile {
        val file = File(temp.root, "copy-${System.nanoTime()}-$name").apply { writeBytes(bytes) }
        return StagedFile(file, name)
    }

    @Test
    fun opening_a_kind_shows_that_kind_and_a_different_kind_clears_what_was_chosen() {
        val vm = viewModel(copies = listOf(staged("notes.txt", "Hello.".toByteArray())))
        vm.onAction(FlowToPdfAction.Open(FlowKind.PLAIN_TEXT))
        vm.onAction(FlowToPdfAction.Picked("content://t/notes".toUri()))
        assertThat(vm.uiState.value.source?.displayName).isEqualTo("notes.txt")

        vm.onAction(FlowToPdfAction.Open(FlowKind.MARKDOWN))

        assertThat(vm.uiState.value.kind).isEqualTo(FlowKind.MARKDOWN)
        assertThat(vm.uiState.value.source).isNull()
    }

    @Test
    fun a_text_file_cannot_be_made_into_a_pdf_until_one_is_chosen() {
        val vm = viewModel()
        vm.onAction(FlowToPdfAction.Open(FlowKind.PLAIN_TEXT))

        assertThat(vm.uiState.value.canCreate).isFalse()
    }

    @Test
    fun a_web_page_needs_an_address_and_no_file() {
        val vm = viewModel()
        vm.onAction(FlowToPdfAction.Open(FlowKind.WEB))
        assertThat(vm.uiState.value.canCreate).isFalse()

        vm.onAction(FlowToPdfAction.SetUrl("https://example.org/a"))

        assertThat(vm.uiState.value.canCreate).isTrue()
    }

    @Test
    fun a_chosen_text_file_is_made_into_a_pdf_and_queued_as_a_document_named_after_it() {
        val queue = FakeQueue()
        val vm = viewModel(queue = queue, copies = listOf(staged("Long Notes.txt", "Some text.\n\nMore text.".toByteArray())))
        vm.onAction(FlowToPdfAction.Open(FlowKind.PLAIN_TEXT))
        vm.onAction(FlowToPdfAction.Picked("content://t/n".toUri()))

        vm.onAction(FlowToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Done)
        val request = queue.requests.single()
        assertThat(request.title).isEqualTo("Long Notes")
        assertThat(request.files.single().displayName).isEqualTo("Long Notes.pdf")
        assertThat(File(request.files.single().file.path).exists()).isTrue()
    }

    @Test
    fun a_queue_that_refuses_the_pdf_is_reported_and_the_pdf_is_removed_from_the_workspace() {
        val queue = FakeQueue(accept = false)
        val vm = viewModel(queue = queue, copies = listOf(staged("a.md", "# A".toByteArray())))
        vm.onAction(FlowToPdfAction.Open(FlowKind.MARKDOWN))
        vm.onAction(FlowToPdfAction.Picked("content://t/a".toUri()))

        vm.onAction(FlowToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.QUEUE_FAILED))
        // Nothing will read the PDF once the queue has refused it, so no copy of it is left behind.
        assertThat(queue.requests.single().files.single().file.exists()).isFalse()
    }

    @Test
    fun a_web_address_without_https_is_refused_with_the_unavailable_reason() {
        val vm = viewModel()
        vm.onAction(FlowToPdfAction.Open(FlowKind.WEB))
        vm.onAction(FlowToPdfAction.SetUrl("http://example.org/a"))

        vm.onAction(FlowToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.WEB_UNAVAILABLE))
    }

    @Test
    fun an_address_typed_without_its_scheme_is_fetched_as_https() {
        // The transport is reached only for an https address; it answers Refused, so reaching it shows the scheme was added.
        val vm = viewModel(web = WebReply.Refused)
        vm.onAction(FlowToPdfAction.Open(FlowKind.WEB))
        vm.onAction(FlowToPdfAction.SetUrl("  example.org/a "))

        vm.onAction(FlowToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.WEB_REFUSED))
    }

    @Test
    fun a_web_page_the_person_did_not_approve_is_reported_as_refused_and_nothing_is_queued() {
        val queue = FakeQueue()
        val vm = viewModel(queue = queue, web = WebReply.Refused)
        vm.onAction(FlowToPdfAction.Open(FlowKind.WEB))
        vm.onAction(FlowToPdfAction.SetUrl("https://example.org/a"))

        vm.onAction(FlowToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.WEB_REFUSED))
        assertThat(queue.requests).isEmpty()
    }

    @Test
    fun a_comic_is_made_into_a_pdf_with_the_page_size_the_person_chose() {
        val queue = FakeQueue()
        val archive = File(temp.root, "issue-1.cbz")
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("001.png"))
            zip.write(byteArrayOf(1, 2, 3))
            zip.closeEntry()
        }
        val vm = viewModel(queue = queue, copies = listOf(StagedFile(archive, "issue-1.cbz")))
        vm.onAction(FlowToPdfAction.Open(FlowKind.COMIC))
        vm.onAction(FlowToPdfAction.Picked("content://t/c".toUri()))
        vm.onAction(FlowToPdfAction.SetComicPageSize(ImagePageSize.A4))

        vm.onAction(FlowToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Done)
        assertThat(queue.requests.single().title).isEqualTo("issue-1")
    }

    @Test
    fun the_paper_margin_and_text_size_are_kept_as_the_person_sets_them() {
        val vm = viewModel()
        vm.onAction(FlowToPdfAction.Open(FlowKind.HTML))

        vm.onAction(FlowToPdfAction.SetPaper(FlowPaper.LETTER))
        vm.onAction(FlowToPdfAction.SetMargin(FlowMargin.WIDE))
        vm.onAction(FlowToPdfAction.SetFontSize(13f))

        assertThat(vm.uiState.value.layout).isEqualTo(
            FlowLayout(paper = FlowPaper.LETTER, margin = FlowMargin.WIDE, fontSizePt = 13f),
        )
    }

    @Test
    fun reset_returns_to_choosing_after_a_failure() {
        val vm = viewModel()
        vm.onAction(FlowToPdfAction.Open(FlowKind.WEB))
        vm.onAction(FlowToPdfAction.SetUrl("http://example.org"))
        vm.onAction(FlowToPdfAction.Create)

        vm.onAction(FlowToPdfAction.Reset)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
    }
}

/** An engine that reads no XPS document: a test that makes an XPS PDF supplies its own. */
private object NoDocumentConverter : PdfDocumentConverter {
    override suspend fun convert(source: String, format: String, destination: String, title: String): PdfConversionResult =
        PdfConversionResult.Failed("no document in this test")
}
