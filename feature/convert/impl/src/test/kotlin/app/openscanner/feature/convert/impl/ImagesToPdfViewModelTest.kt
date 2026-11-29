// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import android.net.Uri
import androidx.core.net.toUri
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.ConversionFailure
import app.openscanner.core.domain.convert.ConversionWorkspace
import app.openscanner.core.domain.convert.ImagePageSize
import app.openscanner.core.domain.convert.ImagesToPdf
import app.openscanner.core.domain.convert.PageMargin
import app.openscanner.core.domain.convert.PageOrientation
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImportedImage
import app.openscanner.engine.pdf.PdfAttachment
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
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
import java.io.File
import java.util.UUID

/**
 * The Images to PDF tool's behaviour (FR-CNV-001): what is picked, the order, the options, what is made, what is queued for
 * the library, and what is deleted. The importer and the writer are fakes; the conversion itself is the real one.
 *
 * Runs under Robolectric for the `Uri` type. The pages use the original size, so no bitmap is decoded here; the fitted
 * page is tested in the core domain module.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@OptIn(ExperimentalCoroutinesApi::class)
class ImagesToPdfViewModelTest {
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

    /** Hands back the staged copies it was given, whatever the URIs are. */
    private class FakePicks(private val copies: List<StagedFile>) : PickedFiles {
        override suspend fun copy(uris: List<Uri>): List<StagedFile> = copies
    }

    /** Reads a picture as readable when its file name is in [readable]; any other file cannot be read. */
    private class FakeImporter(private val readable: Set<String>) : ImageImporter {
        override suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage? =
            if (file.name in readable) ImportedImage(byteArrayOf(1, 2, 3), 800, 1000) else null
    }

    /** Writes an empty file where the PDF goes, so a later read finds it, and reports success. */
    private class FakePdfWriter : PdfExporter {
        override val engineVersion: String = "fake"

        override suspend fun write(
            destination: String,
            title: String,
            pages: Sequence<PdfPageImage>,
            textFor: ((index: Int) -> List<PdfWord>)?,
            attachments: List<PdfAttachment>,
        ): PdfWriteResult {
            pages.toList()
            File(destination).apply { parentFile?.mkdirs() }.writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46))
            return PdfWriteResult.Written(destination, 4L)
        }
    }

    /** Remembers each import it was asked to queue, and answers with [result]. */
    private class FakeQueue(var result: UUID? = UUID.randomUUID()) : ImportQueue {
        val requests = mutableListOf<ImportRequest>()

        override fun enqueue(request: ImportRequest): UUID? {
            requests += request
            return result
        }
    }

    private fun staged(name: String): StagedFile {
        // The copy keeps the picked name: FakeImporter tells a readable picture from an unreadable one by the file's name.
        val folder = File(temp.root, UUID.randomUUID().toString()).apply { mkdirs() }
        val file = File(folder, name).apply { writeBytes(byteArrayOf(9)) }
        return StagedFile(file, name)
    }

    private fun viewModel(
        copies: List<StagedFile> = emptyList(),
        readable: Set<String> = emptySet(),
        queue: FakeQueue = FakeQueue(),
    ): ImagesToPdfViewModel {
        val converter = ImagesToPdf(FakeImporter(readable), FakePdfWriter(), dispatchers)
        val workspace = ConversionWorkspace(File(temp.root, "conversions"))
        return ImagesToPdfViewModel(FakePicks(copies), converter, workspace, queue, dispatchers).apply {
            now = { 0L }
        }
    }

    private fun pick(vm: ImagesToPdfViewModel) {
        vm.onAction(ImagesToPdfAction.Picked(listOf("content://test/1".toUri())))
    }

    @Test
    fun `picked pictures are added to the plan in the order they arrive`() {
        val vm = viewModel(copies = listOf(staged("a.jpg"), staged("b.jpg")))

        pick(vm)

        assertThat(vm.uiState.value.plan.images.map { it.name }).containsExactly("a.jpg", "b.jpg").inOrder()
    }

    @Test
    fun `moving a picture reorders the plan`() {
        val vm = viewModel(copies = listOf(staged("a.jpg"), staged("b.jpg")))
        pick(vm)

        vm.onAction(ImagesToPdfAction.Move(index = 1, step = -1))

        assertThat(vm.uiState.value.plan.images.map { it.name }).containsExactly("b.jpg", "a.jpg").inOrder()
    }

    @Test
    fun `removing a picture takes it out and keeps its copy while it can be put back`() {
        val first = staged("a.jpg")
        val vm = viewModel(copies = listOf(first))
        pick(vm)

        vm.onAction(ImagesToPdfAction.Remove(0))

        assertThat(vm.uiState.value.plan.images).isEmpty()
        assertThat(vm.uiState.value.removed?.index).isEqualTo(0)
        assertThat(first.file.exists()).isTrue()
    }

    @Test
    fun `undoing a removal puts the picture back where it was`() {
        val first = staged("a.jpg")
        val vm = viewModel(copies = listOf(first))
        pick(vm)
        vm.onAction(ImagesToPdfAction.Remove(0))

        vm.onAction(ImagesToPdfAction.UndoRemove)

        assertThat(vm.uiState.value.plan.images.map { it.file }).containsExactly(first.file)
        assertThat(vm.uiState.value.removed).isNull()
    }

    @Test
    fun `the page options are kept as they are chosen`() {
        val vm = viewModel()

        vm.onAction(ImagesToPdfAction.SetPageSize(ImagePageSize.LETTER))
        vm.onAction(ImagesToPdfAction.SetOrientation(PageOrientation.LANDSCAPE))
        vm.onAction(ImagesToPdfAction.SetMargin(PageMargin.LARGE))
        vm.onAction(ImagesToPdfAction.SetQuality(70))

        val options = vm.uiState.value.plan.options
        assertThat(options.pageSize).isEqualTo(ImagePageSize.LETTER)
        assertThat(options.orientation).isEqualTo(PageOrientation.LANDSCAPE)
        assertThat(options.margin).isEqualTo(PageMargin.LARGE)
        assertThat(options.quality).isEqualTo(70)
    }

    @Test
    fun `making a PDF with no pictures does nothing`() {
        val queue = FakeQueue()
        val vm = viewModel(queue = queue)

        vm.onAction(ImagesToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(queue.requests).isEmpty()
    }

    @Test
    fun `making a PDF queues it for the library named after a single picture, and cleans up the copies`() {
        val copy = staged("Receipt.jpg")
        val queue = FakeQueue()
        val vm = viewModel(copies = listOf(copy), readable = setOf("Receipt.jpg"), queue = queue)
        pick(vm)
        vm.onAction(ImagesToPdfAction.SetPageSize(ImagePageSize.ORIGINAL))

        vm.onAction(ImagesToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Done)
        assertThat(queue.requests).hasSize(1)
        val request = queue.requests.single()
        assertThat(request.title).isEqualTo("Receipt")
        assertThat(request.files.single().displayName).isEqualTo("Receipt.pdf")
        assertThat(request.files.single().file.exists()).isTrue()
        assertThat(copy.file.exists()).isFalse()
    }

    @Test
    fun `several pictures are queued under an Imported title`() {
        val queue = FakeQueue()
        val vm = viewModel(
            copies = listOf(staged("a.jpg"), staged("b.jpg")),
            readable = setOf("a.jpg", "b.jpg"),
            queue = queue,
        )
        pick(vm)
        vm.onAction(ImagesToPdfAction.SetPageSize(ImagePageSize.ORIGINAL))

        vm.onAction(ImagesToPdfAction.Create)

        assertThat(queue.requests.single().title).startsWith("Imported ")
    }

    @Test
    fun `a picture that cannot be read is left out and counted`() {
        val queue = FakeQueue()
        val vm = viewModel(
            copies = listOf(staged("good.jpg"), staged("bad.bin")),
            readable = setOf("good.jpg"),
            queue = queue,
        )
        pick(vm)
        vm.onAction(ImagesToPdfAction.SetPageSize(ImagePageSize.ORIGINAL))

        vm.onAction(ImagesToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Done)
        assertThat(vm.uiState.value.skipped).isEqualTo(1)
    }

    @Test
    fun `pictures that all fail to read make no PDF and say so`() {
        val queue = FakeQueue()
        val vm = viewModel(copies = listOf(staged("bad.bin")), readable = emptySet(), queue = queue)
        pick(vm)
        vm.onAction(ImagesToPdfAction.SetPageSize(ImagePageSize.ORIGINAL))

        vm.onAction(ImagesToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.NO_READABLE_IMAGES))
        assertThat(queue.requests).isEmpty()
    }

    @Test
    fun `a PDF that is made but cannot be queued says so, and is not reported as done`() {
        val queue = FakeQueue(result = null)
        val vm = viewModel(copies = listOf(staged("a.jpg")), readable = setOf("a.jpg"), queue = queue)
        pick(vm)
        vm.onAction(ImagesToPdfAction.SetPageSize(ImagePageSize.ORIGINAL))

        vm.onAction(ImagesToPdfAction.Create)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Failed(ConversionFailure.QUEUE_FAILED))
    }

    @Test
    fun `reset returns to choosing after a finished PDF`() {
        val vm = viewModel(copies = listOf(staged("a.jpg")), readable = setOf("a.jpg"))
        pick(vm)
        vm.onAction(ImagesToPdfAction.SetPageSize(ImagePageSize.ORIGINAL))
        vm.onAction(ImagesToPdfAction.Create)

        vm.onAction(ImagesToPdfAction.Reset)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(vm.uiState.value.skipped).isEqualTo(0)
        // The finished PDF took its pictures: their copies are gone, so they are not listed for a second PDF.
        assertThat(vm.uiState.value.plan.images).isEmpty()
    }

    @Test
    fun `reset after a failure keeps the pictures so the PDF can be made again`() {
        val vm = viewModel(copies = listOf(staged("a.jpg")), readable = setOf("a.jpg"), queue = FakeQueue(result = null))
        pick(vm)
        vm.onAction(ImagesToPdfAction.SetPageSize(ImagePageSize.ORIGINAL))
        vm.onAction(ImagesToPdfAction.Create)

        vm.onAction(ImagesToPdfAction.Reset)

        assertThat(vm.uiState.value.plan.images.map { it.name }).containsExactly("a.jpg")
    }

    @Test
    fun `stop does nothing when no PDF is being made`() {
        val vm = viewModel(copies = listOf(staged("a.jpg")), readable = setOf("a.jpg"))
        pick(vm)

        vm.onAction(ImagesToPdfAction.Stop)

        assertThat(vm.uiState.value.phase).isEqualTo(ConvertPhase.Choosing)
        assertThat(vm.uiState.value.plan.images).hasSize(1)
    }
}
