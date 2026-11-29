// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.core.net.toUri
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ArchivalFormat
import app.openscanner.core.domain.convert.ArchivalImages
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.ConversionWorkspace
import app.openscanner.core.domain.convert.PictureSink
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.testing.FakeImageOps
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
 * The archival images tool's behaviour (FR-CNV-013): the chosen PDF, its page count, the format and resolution, the page range the
 * person types, and the two saves. The renderers are fakes that return known pixels; the TIFF and PNG encoders run for real.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalCoroutinesApi::class)
class ArchivalImagesViewModelTest {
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

    /** A document of [pages] pages, each drawn as a small colour picture. */
    private class FakePictures(private val pages: Int) : RgbPageRasterizer {
        override suspend fun pageCount(file: File): Int = pages

        override suspend fun renderRgb(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage =
            RgbPage(WIDTH, HEIGHT, ByteArray(WIDTH * HEIGHT * RgbPage.CHANNELS) { (index * 31 + it).toByte() })
    }

    private class FakeScans : DocumentRasterizer {
        override suspend fun pageCount(file: File): Int = 0

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? = null
    }

    /** Keeps each file in memory by its name, so a test can read what was saved. */
    private class MemorySink : PictureSink {
        val files = LinkedHashMap<String, ByteArrayOutputStream>()

        override fun create(name: String, mimeType: String): OutputStream? =
            ByteArrayOutputStream().also { files[name] = it }
    }

    private fun pdf(name: String): StagedFile {
        val file = File(temp.root, "copy-$name").apply { writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46)) }
        return StagedFile(file, name)
    }

    private fun viewModel(pages: Int, copies: List<StagedFile> = listOf(pdf("Report.pdf"))): ArchivalImagesViewModel =
        ArchivalImagesViewModel(
            FakePicks(copies),
            ArchivalImages(
                pictures = FakePictures(pages),
                scans = FakeScans(),
                binariser = FakeImageOps(),
                workspace = ConversionWorkspace(temp.newFolder("workspace-$pages-${copies.size}")),
                dispatchers = dispatchers,
            ),
            dispatchers,
        )

    private fun choose(vm: ArchivalImagesViewModel) {
        vm.onAction(ArchivalImagesAction.Picked("content://test/report".toUri()))
    }

    @Test
    fun `choosing a PDF reads its page count and waits for the options`() {
        val vm = viewModel(pages = 3)

        choose(vm)

        val state = vm.uiState.value
        assertThat(state.source?.displayName).isEqualTo("Report.pdf")
        assertThat(state.pageCount).isEqualTo(3)
        assertThat(state.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(state.options.pages).isEqualTo(PageRange.All)
    }

    @Test
    fun `a PDF that will not open is refused before any save is offered`() {
        val vm = viewModel(pages = 0)

        choose(vm)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE))
        // The file is not kept as the chosen one, so no save is offered for it.
        assertThat(vm.uiState.value.source).isNull()
    }

    @Test
    fun `a file the picker cannot copy is reported as unreadable`() {
        val vm = viewModel(pages = 1, copies = emptyList())

        choose(vm)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.UNREADABLE_FILE))
    }

    @Test
    fun `the format and resolution are kept as the person sets them`() {
        val vm = viewModel(pages = 2)

        vm.onAction(ArchivalImagesAction.SetFormat(ArchivalFormat.TIFF_G4))
        vm.onAction(ArchivalImagesAction.SetDpi(200))

        assertThat(vm.uiState.value.options.format).isEqualTo(ArchivalFormat.TIFF_G4)
        assertThat(vm.uiState.value.options.dpi).isEqualTo(200)
    }

    @Test
    fun `a valid page range is taken and an invalid one leaves the options alone and stops the save`() {
        val vm = viewModel(pages = 4)
        choose(vm)

        vm.onAction(ArchivalImagesAction.SetPages("2-3"))
        assertThat(vm.uiState.value.options.pages).isEqualTo(PageRange.Span(2, 3))
        assertThat(vm.uiState.value.pagesValid).isTrue()

        vm.onAction(ArchivalImagesAction.SetPages("9"))
        assertThat(vm.uiState.value.pagesValid).isFalse()
        assertThat(vm.uiState.value.options.pages).isEqualTo(PageRange.Span(2, 3))

        val sink = MemorySink()
        vm.onAction(ArchivalImagesAction.SavePngFiles(sink))
        assertThat(sink.files).isEmpty()
        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
    }

    @Test
    fun `saving PNG files writes one file per selected page and reports the count`() {
        val vm = viewModel(pages = 3)
        choose(vm)
        vm.onAction(ArchivalImagesAction.SetPages("1-2"))
        val sink = MemorySink()

        vm.onAction(ArchivalImagesAction.SavePngFiles(sink))

        assertThat(sink.files.keys).containsExactly("Report_0001.png", "Report_0002.png").inOrder()
        val state = vm.uiState.value
        assertThat(state.phase).isEqualTo(ConvertPhase.Done)
        assertThat(state.saved).isEqualTo(2)
    }

    @Test
    fun `the PNG save is ignored while a TIFF format is chosen`() {
        val vm = viewModel(pages = 2)
        choose(vm)
        vm.onAction(ArchivalImagesAction.SetFormat(ArchivalFormat.TIFF_LZW))
        val sink = MemorySink()

        vm.onAction(ArchivalImagesAction.SavePngFiles(sink))

        assertThat(sink.files).isEmpty()
        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
    }

    @Test
    fun `saving a TIFF writes every selected page into one stream`() {
        val vm = viewModel(pages = 3)
        choose(vm)
        vm.onAction(ArchivalImagesAction.SetFormat(ArchivalFormat.TIFF_LZW))
        val output = ByteArrayOutputStream()

        vm.onAction(ArchivalImagesAction.SaveTiff(output))

        val state = vm.uiState.value
        assertThat(state.phase).isEqualTo(ConvertPhase.Done)
        assertThat(state.saved).isEqualTo(3)
        assertThat(output.toByteArray().take(4)).containsExactly('I'.code.toByte(), 'I'.code.toByte(), 42.toByte(), 0.toByte()).inOrder()
    }

    @Test
    fun `the TIFF save is ignored while the PNG format is chosen`() {
        val vm = viewModel(pages = 2)
        choose(vm)
        val output = ByteArrayOutputStream()

        vm.onAction(ArchivalImagesAction.SaveTiff(output))

        assertThat(output.size()).isEqualTo(0)
        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
    }

    @Test
    fun `reset returns to choosing after a finished save`() {
        val vm = viewModel(pages = 1)
        choose(vm)
        vm.onAction(ArchivalImagesAction.SavePngFiles(MemorySink()))

        vm.onAction(ArchivalImagesAction.Reset)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(vm.uiState.value.saved).isEqualTo(0)
    }

    private companion object {
        const val WIDTH = 6
        const val HEIGHT = 4
    }
}
