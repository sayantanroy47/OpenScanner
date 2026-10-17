// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.workbench.PageCell
import app.openscanner.core.domain.pdf.workbench.PdfWorkbenchApi
import app.openscanner.core.domain.pdf.workbench.WorkbenchDestination
import app.openscanner.core.domain.pdf.workbench.WorkbenchJob
import app.openscanner.core.domain.pdf.workbench.WorkbenchLayout
import app.openscanner.core.domain.pdf.workbench.WorkbenchOpen
import app.openscanner.core.domain.pdf.workbench.WorkbenchOutcome
import app.openscanner.core.domain.pdf.workbench.WorkbenchSource
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.WORKBENCH_TAB_SCAN
import app.openscanner.core.navigation.WORKBENCH_TAB_STAMPS
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/** A workbench API that answers from the fields below and records what it was asked to write. */
class FakePdfWorkbenchApi : PdfWorkbenchApi {
    val documents = MutableStateFlow<List<Document>>(emptyList())
    var openAnswer: (DocumentId, String?) -> WorkbenchOpen = { id, _ ->
        WorkbenchOpen.Opened(WorkbenchSource(id, "/files/${id.value}.pdf", null, testInfo(3)))
    }
    var writeAnswer: OsResult<WorkbenchOutcome> = OsResult.success(WorkbenchOutcome(testDocument("out", "Out"), 3))
    val written = mutableListOf<Pair<WorkbenchJob, WorkbenchDestination>>()
    val rasterized = mutableListOf<List<Int>>()
    val extracted = mutableListOf<List<Int>>()

    override fun pdfDocuments(): Flow<List<Document>> = documents

    override suspend fun open(documentId: DocumentId, password: String?): WorkbenchOpen = openAnswer(documentId, password)

    override suspend fun write(job: WorkbenchJob, destination: WorkbenchDestination): OsResult<WorkbenchOutcome> {
        written += Pair(job, destination)
        return writeAnswer
    }

    override suspend fun rasterize(source: WorkbenchSource, pages: List<Int>, dpi: Int, deskew: Boolean): OsResult<WorkbenchOutcome> {
        rasterized += pages
        return writeAnswer
    }

    override suspend fun extractImagesZip(source: WorkbenchSource, pages: List<Int>, output: OutputStream): OsResult<Int> {
        extracted += pages
        output.write(ByteArray(0))
        return OsResult.success(pages.size)
    }
}

class PageWorkbenchViewModelTest {
    private lateinit var api: FakePdfWorkbenchApi

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        api = FakePdfWorkbenchApi()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun model(): PageWorkbenchViewModel = PageWorkbenchViewModel(api)

    private fun PageWorkbenchViewModel.add(id: String) = onAction(PageWorkbenchAction.AddFile(DocumentId(id)))

    /** The grid as (document, page) pairs, so a test reads the order directly. */
    private fun PageWorkbenchViewModel.order(): List<Pair<String?, Int>> =
        state.value.pages.map { Pair(it.documentId?.value, it.pageIndex) }

    private fun PageWorkbenchViewModel.keys(): List<Long> = state.value.pages.map { it.key }

    // ---------------------------------------------------------------- the files

    @Test
    fun `adding a file puts its pages in the grid in their order`() {
        val model = model()

        model.add("a")

        assertThat(model.order()).containsExactly(Pair("a", 0), Pair("a", 1), Pair("a", 2)).inOrder()
        assertThat(model.state.value.files.single().pageCount).isEqualTo(3)
    }

    @Test
    fun `a file that is already in the grid is not added twice`() {
        val model = model()

        model.add("a")
        model.add("a")

        assertThat(model.state.value.pages).hasSize(3)
    }

    @Test
    fun `a password-protected file waits for its password, then opens`() {
        api.openAnswer = { id, password ->
            if (password == "secret") WorkbenchOpen.Opened(WorkbenchSource(id, "/f.pdf", password, testInfo(2)))
            else WorkbenchOpen.PasswordRequired
        }
        val model = model()

        model.add("locked")
        assertThat(model.state.value.pendingUnlock).isEqualTo(DocumentId("locked"))
        assertThat(model.state.value.pages).isEmpty()

        model.onAction(PageWorkbenchAction.Unlock(DocumentId("locked"), "secret"))

        assertThat(model.state.value.pendingUnlock).isNull()
        assertThat(model.state.value.pages).hasSize(2)
    }

    @Test
    fun `a wrong password is reported as wrong, and the file stays waiting`() {
        api.openAnswer = { _, _ -> WorkbenchOpen.WrongPassword }
        val model = model()

        model.add("locked")

        assertThat(model.state.value.wrongPassword).isTrue()
        assertThat(model.state.value.pendingUnlock).isEqualTo(DocumentId("locked"))
    }

    @Test
    fun `removing a file takes its pages out of the grid`() {
        val model = model()
        model.add("a")
        model.add("b")

        model.onAction(PageWorkbenchAction.RemoveFile(DocumentId("a")))

        assertThat(model.order()).containsExactly(Pair("b", 0), Pair("b", 1), Pair("b", 2)).inOrder()
        assertThat(model.state.value.files.map { it.documentId.value }).containsExactly("b")
    }

    @Test
    fun `a file that cannot be read is reported with its reason`() {
        api.openAnswer = { _, _ -> WorkbenchOpen.Failed("pdf_unreadable") }
        val model = model()

        model.add("broken")

        assertThat(model.state.value.errorKey).isEqualTo("pdf_unreadable")
        assertThat(model.state.value.pages).isEmpty()
    }

    @Test
    fun `starting with a document adds it and opens the tab its tool names`() {
        val model = model()

        model.onAction(PageWorkbenchAction.Start(DocumentId("a"), WORKBENCH_TAB_SCAN))

        assertThat(model.state.value.pages).hasSize(3)
        assertThat(model.state.value.tab).isEqualTo(WorkbenchTab.SCAN)
    }

    @Test
    fun `an unknown tab name opens the order tab`() {
        val model = model()

        model.onAction(PageWorkbenchAction.Start(null, "nonsense"))

        assertThat(model.state.value.tab).isEqualTo(WorkbenchTab.ORDER)
        assertThat(PageWorkbenchViewModel.tabOf(null)).isEqualTo(WorkbenchTab.ORDER)
        assertThat(PageWorkbenchViewModel.tabOf(WORKBENCH_TAB_STAMPS)).isEqualTo(WorkbenchTab.STAMPS)
    }

    // ---------------------------------------------------------------- selecting

    @Test
    fun `a range selects the grid positions it names`() {
        val model = model()
        model.add("a")
        model.add("b")

        model.onAction(PageWorkbenchAction.SelectRange("odd"))

        val expected = setOf(model.keys()[0], model.keys()[2], model.keys()[4])
        assertThat(model.state.value.selected).isEqualTo(expected)
    }

    @Test
    fun `an invalid range selects nothing and says why`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.SelectRange("9"))

        assertThat(model.state.value.selected).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo("pdf_range_outside")
    }

    @Test
    fun `a tile toggles its selection`() {
        val model = model()
        model.add("a")
        val key = model.keys().first()

        model.onAction(PageWorkbenchAction.ToggleSelect(key))
        assertThat(model.state.value.selected).containsExactly(key)
        model.onAction(PageWorkbenchAction.ToggleSelect(key))
        assertThat(model.state.value.selected).isEmpty()
    }

    // ---------------------------------------------------------------- ordering

    @Test
    fun `reversing with no selection reverses the whole grid`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Reverse)

        assertThat(model.order()).containsExactly(Pair("a", 2), Pair("a", 1), Pair("a", 0)).inOrder()
    }

    @Test
    fun `reversing with a selection reverses only the selected pages, in their places`() {
        val model = model()
        model.add("a")
        val keys = model.keys()
        model.onAction(PageWorkbenchAction.ToggleSelect(keys[0]))
        model.onAction(PageWorkbenchAction.ToggleSelect(keys[2]))

        model.onAction(PageWorkbenchAction.Reverse)

        assertThat(model.order()).containsExactly(Pair("a", 2), Pair("a", 1), Pair("a", 0)).inOrder()
        assertThat(model.keys()).containsExactly(keys[2], keys[1], keys[0]).inOrder()
    }

    @Test
    fun `sorting by file puts each file's pages back in their own order`() {
        val model = model()
        model.add("a")
        model.add("b")
        model.onAction(PageWorkbenchAction.Reverse)

        model.onAction(PageWorkbenchAction.SortByOrigin)

        assertThat(model.order()).containsExactly(
            Pair("a", 0), Pair("a", 1), Pair("a", 2),
            Pair("b", 0), Pair("b", 1), Pair("b", 2),
        ).inOrder()
    }

    @Test
    fun `interleaving with reversed backs combines the fronts and backs of a duplex scan`() {
        val model = model()
        api.openAnswer = { id, _ -> WorkbenchOpen.Opened(WorkbenchSource(id, "/f.pdf", null, testInfo(2))) }
        model.add("fronts")
        model.add("backs")

        model.onAction(PageWorkbenchAction.Interleave(DocumentId("fronts"), DocumentId("backs"), reverseSecond = true))

        assertThat(model.order()).containsExactly(
            Pair("fronts", 0), Pair("backs", 1), Pair("fronts", 1), Pair("backs", 0),
        ).inOrder()
    }

    @Test
    fun `undo returns to the grid before the last change`() {
        val model = model()
        model.add("a")
        val before = model.order()
        model.onAction(PageWorkbenchAction.Reverse)

        model.onAction(PageWorkbenchAction.Undo)

        assertThat(model.order()).isEqualTo(before)
        assertThat(model.state.value.undoSteps).isEqualTo(0)
    }

    @Test
    fun `moving a selected page earlier swaps it with its neighbour`() {
        val model = model()
        model.add("a")
        val keys = model.keys()
        model.onAction(PageWorkbenchAction.ToggleSelect(keys[1]))
        model.onAction(PageWorkbenchAction.ClearSelection)

        model.onAction(PageWorkbenchAction.MovePage(keys[1], -1))

        assertThat(model.keys()).containsExactly(keys[1], keys[0], keys[2]).inOrder()
    }

    @Test
    fun `rotating a page turns it by quarter turns`() {
        val model = model()
        model.add("a")
        val key = model.keys().first()

        model.onAction(PageWorkbenchAction.RotatePage(key, 1))
        assertThat(model.state.value.pages.first().rotation).isEqualTo(90)
        model.onAction(PageWorkbenchAction.RotatePage(key, 3))
        assertThat(model.state.value.pages.first().rotation).isEqualTo(0)
    }

    @Test
    fun `removing a page takes it out of the grid`() {
        val model = model()
        model.add("a")
        val key = model.keys()[1]

        model.onAction(PageWorkbenchAction.RemovePage(key))

        assertThat(model.order()).containsExactly(Pair("a", 0), Pair("a", 2)).inOrder()
    }

    // ---------------------------------------------------------------- splitting

    @Test
    fun `halves turn each page into a left part and a right part, in reading order`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Split(columns = 2, rows = 1, rightToLeft = false))

        assertThat(model.state.value.pages).hasSize(6)
        val parts = model.state.value.pages.take(2).map { it.part }
        assertThat(parts).containsExactly(PageCell(0, 0, 2, 1), PageCell(1, 0, 2, 1)).inOrder()
    }

    @Test
    fun `a split of a selected page leaves the other pages whole`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.ToggleSelect(model.keys()[1]))

        model.onAction(PageWorkbenchAction.Split(columns = 2, rows = 1, rightToLeft = false))

        assertThat(model.state.value.pages).hasSize(4)
        assertThat(model.state.value.pages.count { it.part != null }).isEqualTo(2)
    }

    @Test
    fun `a part that is already split is not cut again`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.Split(columns = 2, rows = 1, rightToLeft = false))

        model.onAction(PageWorkbenchAction.Split(columns = 2, rows = 2, rightToLeft = false))

        assertThat(model.state.value.pages).hasSize(6)
    }

    @Test
    fun `a grid finer than the allowed size is ignored`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Split(columns = 9, rows = 1, rightToLeft = false))

        assertThat(model.state.value.pages).hasSize(3)
    }

    // ---------------------------------------------------------------- writing

    @Test
    fun `running writes the grid as a new document with its footer`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Run)

        val (job, destination) = api.written.single()
        assertThat(destination).isEqualTo(WorkbenchDestination.NewDocument)
        assertThat(job.pages).hasSize(3)
        assertThat(job.stamps.lines.map { it.template }).containsExactly("Page {page} of {pages}")
        assertThat(model.state.value.resultDocumentId).isEqualTo("out")
    }

    @Test
    fun `a replacement goes to the single file in the grid when it is asked for`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.SetReplaceInPlace(true))
        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written.single().second).isEqualTo(WorkbenchDestination.Replace(DocumentId("a")))
    }

    @Test
    fun `a replacement with two files in the grid is a new document, not a replacement`() {
        val model = model()
        model.add("a")
        model.add("b")

        model.onAction(PageWorkbenchAction.SetReplaceInPlace(true))
        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written.single().second).isEqualTo(WorkbenchDestination.NewDocument)
    }

    @Test
    fun `a failed write is shown with its reason and no result is named`() {
        api.writeAnswer = OsResult.failure(OsError.Failed("pdf_write_failed"))
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Run)

        assertThat(model.state.value.errorKey).isEqualTo("pdf_write_failed")
        assertThat(model.state.value.resultDocumentId).isNull()
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `a run with an empty grid writes nothing`() {
        val model = model()

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
    }

    @Test
    fun `a bates number is drawn as a line that carries its token`() {
        val model = model()
        model.add("a")
        model.onAction(
            PageWorkbenchAction.EditStamps(
                StampForm(batesOn = true, batesPrefix = "ABC", batesStart = "1", batesDigits = "6", footerText = ""),
            ),
        )

        model.onAction(PageWorkbenchAction.Run)

        val job = api.written.single().first
        assertThat(job.stamps.bates?.format(0)).isEqualTo("ABC000001")
        assertThat(job.stamps.lines.map { it.template }).containsExactly("{bates}")
    }

    @Test
    fun `a bates start that is not a number is a form error and nothing is written`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(batesOn = true, batesStart = "one")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `a watermark opacity is read as a percentage`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(watermarkText = "DRAFT", watermarkOpacity = "40", footerText = "")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written.single().first.stamps.watermark?.opacity).isWithin(1e-4f).of(0.4f)
    }

    @Test
    fun `an N-up layout that is not a number is a form error`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditLayout(LayoutForm(mode = WorkbenchLayoutMode.NUP, columns = "two")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `a booklet with a signature size is read into the layout`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditLayout(LayoutForm(mode = WorkbenchLayoutMode.BOOKLET, pagesPerSignature = "8")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written.single().first.layout).isEqualTo(WorkbenchLayout.Booklet(8))
    }

    @Test
    fun `an overlay from a file that is not open is a form error`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditLayout(LayoutForm(overlayDocumentId = DocumentId("letterhead"), overlayPage = "1")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `an overlay page that the file does not have is a form error`() {
        val model = model()
        model.add("a")
        model.add("letterhead")
        model.onAction(PageWorkbenchAction.EditLayout(LayoutForm(overlayDocumentId = DocumentId("letterhead"), overlayPage = "9")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `an overlay from an open file is passed to the job`() {
        val model = model()
        model.add("a")
        model.add("letterhead")
        model.onAction(PageWorkbenchAction.EditLayout(LayoutForm(overlayDocumentId = DocumentId("letterhead"), overlayPage = "2", overlayUnderneath = true)))

        model.onAction(PageWorkbenchAction.Run)

        val overlay = api.written.single().first.overlay
        assertThat(overlay?.pageIndex).isEqualTo(1)
        assertThat(overlay?.underneath).isTrue()
    }

    // ---------------------------------------------------------------- scan and images

    @Test
    fun `making pictures of the pages of one file passes its page numbers`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Rasterize)

        assertThat(api.rasterized.single()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.resultDocumentId).isEqualTo("out")
    }

    @Test
    fun `a resolution that is not a number is a form error for the scan`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditScan(ScanForm(dpi = "fast")))

        model.onAction(PageWorkbenchAction.Rasterize)

        assertThat(api.rasterized).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `making pictures from pages of two files needs one file`() {
        val model = model()
        model.add("a")
        model.add("b")

        model.onAction(PageWorkbenchAction.Rasterize)

        assertThat(api.rasterized).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_ONE_FILE)
    }

    @Test
    fun `saving the images of a file writes them to the output and reports how many`() {
        val model = model()
        model.add("a")
        val output = ByteArrayOutputStream()

        model.onAction(PageWorkbenchAction.ExtractImages(output))

        assertThat(api.extracted.single()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.doneCount).isEqualTo(3)
    }

    @Test
    fun `dismissing a message clears the error and the result`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SelectRange("9"))

        model.onAction(PageWorkbenchAction.DismissMessage)

        assertThat(model.state.value.errorKey).isNull()
    }

    @Test
    fun `the library's PDF documents are offered as they change`() {
        val model = model()
        api.documents.value = listOf(testDocument("a", "Alpha"))

        assertThat(model.state.value.library.map { it.id.value }).containsExactly("a")
    }

    @Test
    fun `targets are every tile when nothing is selected, and the selected tiles when something is`() {
        val model = model()
        model.add("a")
        assertThat(model.state.value.targets).hasSize(3)

        model.onAction(PageWorkbenchAction.ToggleSelect(model.keys()[0]))

        assertThat(model.state.value.targets).hasSize(1)
    }
}
