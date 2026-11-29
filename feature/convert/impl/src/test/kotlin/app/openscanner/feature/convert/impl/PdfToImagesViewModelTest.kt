// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.PdfToImages
import app.openscanner.core.domain.convert.PictureFormat
import app.openscanner.core.domain.convert.PictureSink
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRasterizer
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
import java.io.OutputStream

/**
 * The PDF to pictures tool's behaviour (FR-CNV-002): the chosen PDF, its page count, the options, the page range the person
 * types, and the two ways of saving. The renderer is a fake that returns real JPEG pages, so the encoders run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalCoroutinesApi::class)
class PdfToImagesViewModelTest {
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

    /** A document of [pages] pages. Every page renders to a real JPEG, so the encoders have something to encode. */
    private class FakeRasterizer(private val pages: Int) : DocumentRasterizer {
        private val jpeg: ByteArray = run {
            val bitmap = createBitmap(64, 48, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.GRAY)
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }

        override suspend fun pageCount(file: File): Int = pages

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? =
            RasterizedPage(jpeg, 64, 48)
    }

    /** The raw-pixel renderer for PNG output: a flat grey page of the size the JPEG fake draws. */
    private class FakePictures(private val pages: Int) : RgbPageRasterizer {
        override suspend fun pageCount(file: File): Int = pages

        override suspend fun renderRgb(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage =
            RgbPage(64, 48, ByteArray(64 * 48 * RgbPage.CHANNELS) { 0x80.toByte() })
    }

    /** Keeps each picture in memory by its name, so a test can read what was saved. */
    private class MemorySink : PictureSink {
        val files = LinkedHashMap<String, ByteArrayOutputStream>()

        override fun create(name: String, mimeType: String): OutputStream? =
            ByteArrayOutputStream().also { files[name] = it }
    }

    private fun pdf(name: String): StagedFile {
        val file = File(temp.root, "copy-$name").apply { writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46)) }
        return StagedFile(file, name)
    }

    private fun viewModel(pages: Int, copies: List<StagedFile> = listOf(pdf("Report.pdf"))): PdfToImagesViewModel =
        PdfToImagesViewModel(
            FakePicks(copies),
            PdfToImages(FakeRasterizer(pages), FakePictures(pages), dispatchers),
            dispatchers,
        )

    private fun choose(vm: PdfToImagesViewModel) {
        vm.onAction(PdfToImagesAction.Picked("content://test/report".toUri()))
    }

    @Test
    fun `choosing a PDF reads its page count and waits for the options`() {
        val vm = viewModel(pages = 3)

        choose(vm)

        val state = vm.uiState.value
        assertThat(state.pageCount).isEqualTo(3)
        assertThat(state.source?.displayName).isEqualTo("Report.pdf")
        assertThat(state.phase).isEqualTo(ConvertPhase.Choosing)
    }

    @Test
    fun `a PDF that will not open, which reports no pages, is an UNREADABLE_FILE failure`() {
        val vm = viewModel(pages = 0)

        choose(vm)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE))
        // The file is not kept as the chosen one, so no save is offered for it.
        assertThat(vm.uiState.value.source).isNull()
    }

    @Test
    fun `a file that cannot be copied is an UNREADABLE_FILE failure`() {
        val vm = viewModel(pages = 3, copies = emptyList())

        choose(vm)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE))
    }

    @Test
    fun `a page range inside the document is accepted`() {
        val vm = viewModel(pages = 5)
        choose(vm)

        vm.onAction(PdfToImagesAction.SetPages("2-3"))

        assertThat(vm.uiState.value.pagesValid).isTrue()
        assertThat(vm.uiState.value.options.pages).isEqualTo(PageRange.Span(2, 3))
    }

    @Test
    fun `a page the document does not have is refused, and saving is not offered`() {
        val sink = MemorySink()
        val vm = viewModel(pages = 3)
        choose(vm)
        vm.onAction(PdfToImagesAction.SetPages("9"))

        vm.onAction(PdfToImagesAction.SaveFolder(sink))

        assertThat(vm.uiState.value.pagesValid).isFalse()
        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(sink.files).isEmpty()
    }

    @Test
    fun `saving one picture per page writes every page, named by page, and reports the count`() {
        val sink = MemorySink()
        val vm = viewModel(pages = 3)
        choose(vm)

        vm.onAction(PdfToImagesAction.SaveFolder(sink))

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Done)
        assertThat(vm.uiState.value.saved).isEqualTo(3)
        assertThat(sink.files.keys).containsExactly("Report_001.jpg", "Report_002.jpg", "Report_003.jpg").inOrder()
    }

    @Test
    fun `the chosen format decides the picture names`() {
        val sink = MemorySink()
        val vm = viewModel(pages = 1)
        choose(vm)
        vm.onAction(PdfToImagesAction.SetFormat(PictureFormat.PNG))

        vm.onAction(PdfToImagesAction.SaveFolder(sink))

        assertThat(sink.files.keys).containsExactly("Report_001.png")
    }

    @Test
    fun `saving a ZIP writes one archive and reports the page count`() {
        val output = ByteArrayOutputStream()
        val vm = viewModel(pages = 2)
        choose(vm)

        vm.onAction(PdfToImagesAction.SaveZip(output))

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Done)
        assertThat(vm.uiState.value.saved).isEqualTo(2)
        // A ZIP starts with the local-file signature "PK".
        assertThat(output.toByteArray().take(2)).containsExactly('P'.code.toByte(), 'K'.code.toByte()).inOrder()
    }

    @Test
    fun `progress is kept while the pages are saved`() {
        val vm = viewModel(pages = 2)
        choose(vm)

        vm.onAction(PdfToImagesAction.SaveFolder(MemorySink()))

        // The unconfined dispatcher finishes the save before the read, so the last progress report is the whole document.
        assertThat(vm.uiState.value.progressDone).isEqualTo(2)
        assertThat(vm.uiState.value.progressTotal).isEqualTo(2)
    }

    @Test
    fun `saving with no PDF chosen does nothing`() {
        val sink = MemorySink()
        val vm = viewModel(pages = 2)

        vm.onAction(PdfToImagesAction.SaveFolder(sink))

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(sink.files).isEmpty()
    }

    @Test
    fun `reset returns to choosing after a save`() {
        val vm = viewModel(pages = 1)
        choose(vm)
        vm.onAction(PdfToImagesAction.SaveFolder(MemorySink()))

        vm.onAction(PdfToImagesAction.Reset)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(vm.uiState.value.saved).isEqualTo(0)
    }
}
