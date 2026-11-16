// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.PageProgress
import app.openscanner.core.domain.pdf.workbench.ImagesExtracted
import app.openscanner.core.domain.pdf.workbench.PageCell
import app.openscanner.core.domain.pdf.workbench.PageKind
import app.openscanner.core.domain.pdf.workbench.PdfWorkbenchApi
import app.openscanner.core.domain.pdf.workbench.StampFont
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
import kotlinx.coroutines.CompletableDeferred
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

    /** When set, a write waits on this until the test completes it, so the screen is seen while the write runs. */
    var writeGate: CompletableDeferred<Unit>? = null

    override suspend fun write(
        job: WorkbenchJob,
        destination: WorkbenchDestination,
        onProgress: PageProgress?,
    ): OsResult<WorkbenchOutcome> {
        written += Pair(job, destination)
        writeGate?.await()
        return writeAnswer
    }

    override suspend fun rasterize(
        source: WorkbenchSource,
        pages: List<Int>,
        dpi: Int,
        deskew: Boolean,
        ocr: Boolean,
        pictureLabel: String,
        onProgress: PageProgress?,
    ): OsResult<WorkbenchOutcome> {
        rasterized += pages
        rasterLabels += pictureLabel
        rasterOcr += ocr
        return writeAnswer
    }

    val rasterOcr = mutableListOf<Boolean>()
    val rasterLabels = mutableListOf<String>()
    val imageLabels = mutableListOf<String>()
    val classified = mutableListOf<Pair<List<Int>, Boolean>>()
    var kindsAnswer: (List<Int>) -> List<PageKind> = { pages -> pages.map { PageKind.CONTENT } }
    val imagesRemoved = mutableListOf<List<Int>>()

    override suspend fun classifyPages(source: WorkbenchSource, pages: List<Int>, detectSeparators: Boolean): OsResult<List<PageKind>> {
        classified += Pair(pages, detectSeparators)
        return OsResult.success(kindsAnswer(pages))
    }

    override suspend fun removeImages(source: WorkbenchSource, pages: List<Int>, withoutImagesLabel: String): OsResult<WorkbenchOutcome> {
        imagesRemoved += pages
        imageLabels += withoutImagesLabel
        return writeAnswer
    }

    var imagesSkipped = 0

    override suspend fun extractImagesZip(source: WorkbenchSource, pages: List<Int>, output: OutputStream): OsResult<ImagesExtracted> {
        extracted += pages
        output.write(ByteArray(0))
        return OsResult.success(ImagesExtracted(pages.size, imagesSkipped))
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

    private val pdfLibrary = FakePdfLibrary()

    private fun model(): PageWorkbenchViewModel = PageWorkbenchViewModel(api, NoPageThumbnails, pdfLibrary)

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
            if (password == "secret")
                WorkbenchOpen.Opened(WorkbenchSource(id, "/f.pdf", password, testInfo(2)))
            else
                WorkbenchOpen.PasswordRequired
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
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(footerText = DEFAULT_FOOTER)))

        model.onAction(PageWorkbenchAction.Run)

        val (job, destination) = api.written.single()
        assertThat(destination).isEqualTo(WorkbenchDestination.NewDocument)
        assertThat(job.pages).hasSize(3)
        assertThat(job.stamps.lines.map { it.template }).containsExactly("Page {page} of {pages}")
        assertThat(model.state.value.resultDocumentId).isEqualTo("out")
    }

    @Test
    fun `the order tab writes the pages with no footer, which the numbers tab would stamp on them`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written.single().first.stamps.lines).isEmpty()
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
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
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
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(batesOn = true, batesStart = "one")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `a watermark opacity is read as a percentage`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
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
    fun `a booklet signature that is not whole folded sheets is a form error, not a crash`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditLayout(LayoutForm(mode = WorkbenchLayoutMode.BOOKLET, pagesPerSignature = "6")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `an exhibit prefix longer than the stamp allows is a form error, not a crash`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(exhibitOn = true, exhibitPrefix = "Y".repeat(41))))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `a header with a token the stamps do not have is refused before the run`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(headerText = "Ref {nmae}")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_UNKNOWN_TOKEN)
    }

    @Test
    fun `a watermark number that does not read names the watermark, not the general form`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.EditStamps(StampForm(watermarkText = "DRAFT", watermarkOpacity = "a lot")))
        model.onAction(PageWorkbenchAction.Run)

        assertThat(model.state.value.errorKey).isEqualTo("pdf_workbench_watermark_form")
        assertThat(api.written).isEmpty()
    }

    @Test
    fun `a margin that does not read keeps the general form message`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.EditStamps(StampForm(footerText = "Page {page}", marginText = "wide")))
        model.onAction(PageWorkbenchAction.Run)

        assertThat(model.state.value.errorKey).isEqualTo("pdf_workbench_form")
    }

    @Test
    fun `an edit waits while a write runs, so the grid on screen is the one the result holds`() {
        api.writeGate = CompletableDeferred()
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Run)
        val during = model.order()
        model.onAction(PageWorkbenchAction.Reverse)
        model.onAction(PageWorkbenchAction.Undo)

        assertThat(model.state.value.busy).isTrue()
        assertThat(model.order()).isEqualTo(during)
        api.writeGate?.complete(Unit)
    }

    @Test
    fun `stop cancels a run that is writing, keeps the grid, and names no result`() {
        api.writeGate = CompletableDeferred()
        val model = model()
        model.add("a")
        val before = model.order()
        model.onAction(PageWorkbenchAction.Run)
        assertThat(model.state.value.busy).isTrue()

        model.onAction(PageWorkbenchAction.Stop)

        assertThat(model.state.value.busy).isFalse()
        assertThat(model.state.value.errorKey).isEqualTo(REASON_STOPPED)
        assertThat(model.state.value.failedWrite).isFalse()
        assertThat(model.state.value.resultDocumentId).isNull()
        assertThat(model.order()).isEqualTo(before)
    }

    @Test
    fun `stop does nothing when no run is writing`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.Stop)

        assertThat(model.state.value.errorKey).isNull()
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `undo after removing a file brings it back, so the result can still be written from it`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.RemoveFile(DocumentId("a")))

        model.onAction(PageWorkbenchAction.Undo)
        model.onAction(PageWorkbenchAction.Run)

        assertThat(model.state.value.files.map { it.documentId.value }).containsExactly("a")
        assertThat(api.written.single().first.sources.map { it.documentId.value }).containsExactly("a")
    }

    @Test
    fun `removing a file while a write runs does nothing, so its source is there for the next run`() {
        api.writeGate = CompletableDeferred()
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.Run)

        model.onAction(PageWorkbenchAction.RemoveFile(DocumentId("a")))
        api.writeGate?.complete(Unit)
        model.onAction(PageWorkbenchAction.Run)

        assertThat(model.state.value.files.map { it.documentId.value }).containsExactly("a")
        assertThat(api.written.last().first.sources.map { it.documentId.value }).containsExactly("a")
    }

    @Test
    fun `undo after a finished run takes its result card away, as an edit does`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.Reverse)
        model.onAction(PageWorkbenchAction.Run)
        assertThat(model.state.value.resultDocumentId).isNotNull()

        model.onAction(PageWorkbenchAction.Undo)

        assertThat(model.state.value.resultDocumentId).isNull()
    }

    @Test
    fun `after a replacement the grid is read again from the file, so a second run writes the file as it now is`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetReplaceInPlace(true))
        api.writeAnswer = OsResult.success(WorkbenchOutcome(testDocument("a", "A"), 5))
        api.openAnswer = { id, _ -> WorkbenchOpen.Opened(WorkbenchSource(id, "/files/${id.value}.pdf", null, testInfo(5))) }

        model.onAction(PageWorkbenchAction.Run)

        assertThat(model.order()).isEqualTo((0..4).map { Pair<String?, Int>("a", it) })
        model.onAction(PageWorkbenchAction.Run)
        assertThat(api.written.last().second).isEqualTo(WorkbenchDestination.Replace(DocumentId("a")))
        assertThat(api.written.last().first.pages.map { it.pageIndex }).containsExactly(0, 1, 2, 3, 4).inOrder()
        assertThat(api.written.last().first.sources.single().info.pageCount).isEqualTo(5)
    }

    @Test
    fun `a second start does not add a file the person removed`() {
        val model = model()
        model.onAction(PageWorkbenchAction.Start(DocumentId("a"), null))
        model.onAction(PageWorkbenchAction.RemoveFile(DocumentId("a")))

        model.onAction(PageWorkbenchAction.Start(DocumentId("a"), null))

        assertThat(model.state.value.files).isEmpty()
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
        model.onAction(
            PageWorkbenchAction.EditLayout(
                LayoutForm(overlayDocumentId = DocumentId("letterhead"), overlayPage = "2", overlayUnderneath = true),
            ),
        )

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
        assertThat(model.state.value.skippedCount).isEqualTo(0)
    }

    @Test
    fun `images that could not be decoded are counted on the done card`() {
        api.imagesSkipped = 2
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.ExtractImages(ByteArrayOutputStream()))

        assertThat(model.state.value.doneCount).isEqualTo(3)
        assertThat(model.state.value.skippedCount).isEqualTo(2)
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
    fun `the library's documents are offered as they change`() {
        val model = model()
        pdfLibrary.library.value = listOf(testDocument("a", "Alpha"))

        assertThat(model.state.value.library.map { it.id.value }).containsExactly("a")
    }

    @Test
    fun `a scan added to the grid is added through its PDF copy, and the grid names the copy`() {
        val copy = testDocument("scan-copy", "Receipt (PDF)").copy(pdfCopyOf = DocumentId("scan"))
        pdfLibrary.library.value = listOf(testScan("scan", "Receipt"))
        pdfLibrary.copies[DocumentId("scan")] = copy
        val model = model()

        model.add("scan")

        assertThat(pdfLibrary.copyRequests).containsExactly(DocumentId("scan"))
        assertThat(model.state.value.files.map { it.documentId.value }).containsExactly("scan-copy")
        assertThat(model.state.value.files.single().title).isEqualTo("Receipt (PDF)")
        assertThat(model.state.value.pages.mapNotNull { it.documentId?.value }.distinct()).containsExactly("scan-copy")
    }

    // ---------------------------------------------------------------- redo, and moving between files

    @Test
    fun `redo puts back the change that undo took away`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.Reverse)
        val reversed = model.order()

        model.onAction(PageWorkbenchAction.Undo)
        assertThat(model.state.value.redoSteps).isEqualTo(1)
        model.onAction(PageWorkbenchAction.Redo)

        assertThat(model.order()).isEqualTo(reversed)
        assertThat(model.state.value.redoSteps).isEqualTo(0)
    }

    @Test
    fun `a new change after undo discards the redo steps`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.Reverse)
        model.onAction(PageWorkbenchAction.Undo)

        model.onAction(PageWorkbenchAction.RotatePage(model.keys()[0], 1))

        assertThat(model.state.value.redoSteps).isEqualTo(0)
    }

    @Test
    fun `a picked page is dropped in front of a page of another file`() {
        val model = model()
        model.add("a")
        model.add("b")
        val pickedKey = model.keys()[4] // b, page 1
        val targetKey = model.keys()[0] // a, page 0

        model.onAction(PageWorkbenchAction.PickUp(pickedKey))
        model.onAction(PageWorkbenchAction.DropBefore(targetKey))

        assertThat(model.order()).containsExactly(
            Pair("b", 1), Pair("a", 0), Pair("a", 1), Pair("a", 2), Pair("b", 0), Pair("b", 2),
        ).inOrder()
        assertThat(model.state.value.picked).isNull()
    }

    @Test
    fun `dropping a page on itself changes nothing and clears the pick`() {
        val model = model()
        model.add("a")
        val key = model.keys()[1]

        model.onAction(PageWorkbenchAction.PickUp(key))
        model.onAction(PageWorkbenchAction.DropBefore(key))

        assertThat(model.order()).containsExactly(Pair("a", 0), Pair("a", 1), Pair("a", 2)).inOrder()
        assertThat(model.state.value.picked).isNull()
        assertThat(model.state.value.undoSteps).isEqualTo(0)
    }

    @Test
    fun `a pick can be cancelled`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.PickUp(model.keys()[0]))
        model.onAction(PageWorkbenchAction.CancelPick)

        assertThat(model.state.value.picked).isNull()
    }

    // ---------------------------------------------------------------- classifying and splitting

    @Test
    fun `removing blank pages needs the file classified first`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.RemoveBlankPages)

        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_NOT_CLASSIFIED)
        assertThat(model.state.value.pages).hasSize(3)
    }

    @Test
    fun `classifying records each page's kind and removing blanks takes the blank ones out`() {
        val model = model()
        model.add("a")
        api.kindsAnswer = { pages -> pages.map { if (it == 1) PageKind.BLANK else PageKind.CONTENT } }

        model.onAction(PageWorkbenchAction.Classify(detectSeparators = false))
        model.onAction(PageWorkbenchAction.RemoveBlankPages)

        assertThat(api.classified.single().second).isFalse()
        assertThat(model.order()).containsExactly(Pair("a", 0), Pair("a", 2)).inOrder()
    }

    @Test
    fun `classifying for separators asks for them, and their pages are kept with the next section`() {
        val model = model()
        model.add("a")
        api.kindsAnswer = { pages -> pages.map { if (it == 1) PageKind.SEPARATOR else PageKind.CONTENT } }
        model.onAction(PageWorkbenchAction.Classify(detectSeparators = true))

        model.onAction(PageWorkbenchAction.SplitAtBreaks(PageKind.SEPARATOR, keepSeparator = true))

        assertThat(api.classified.single().second).isTrue()
        // Sections: page 0 alone, then the separator (page 1) opening the section with page 2.
        assertThat(model.state.value.resultDocumentIds).hasSize(2)
        assertThat(model.state.value.errorKey).isNull()
    }

    @Test
    fun `splitting at separators without keeping them drops them`() {
        val model = model()
        model.add("a")
        api.kindsAnswer = { pages -> pages.map { if (it == 1) PageKind.SEPARATOR else PageKind.CONTENT } }
        model.onAction(PageWorkbenchAction.Classify(detectSeparators = true))

        model.onAction(PageWorkbenchAction.SplitAtBreaks(PageKind.SEPARATOR, keepSeparator = false))

        assertThat(api.written.map { it.first.pages.map { page -> page.pageIndex } })
            .containsExactly(listOf(0), listOf(2)).inOrder()
    }

    @Test
    fun `a split with no break page says so and writes nothing`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.Classify(detectSeparators = false))

        model.onAction(PageWorkbenchAction.SplitAtBreaks(PageKind.SEPARATOR, keepSeparator = true))

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_NOTHING_TO_SPLIT)
    }

    @Test
    fun `classifying with pages from two files needs one file`() {
        val model = model()
        model.add("a")
        model.add("b")

        model.onAction(PageWorkbenchAction.Classify(detectSeparators = false))

        assertThat(api.classified).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_ONE_FILE)
    }

    // ---------------------------------------------------------------- images, OCR, stamps, crop

    @Test
    fun `removing images writes the file's pages without their images`() {
        val model = model()
        model.add("a")

        model.onAction(PageWorkbenchAction.RemoveImages)

        assertThat(api.imagesRemoved.single()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.resultDocumentId).isEqualTo("out")
    }

    @Test
    fun `the text layer switch reaches the rasterize call`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditScan(ScanForm(dpi = "300", ocr = true)))

        model.onAction(PageWorkbenchAction.Rasterize)

        assertThat(api.rasterOcr.single()).isTrue()
    }

    @Test
    fun `the font and the margin reach the stamps of the job`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(font = StampFont.TIMES, marginText = "20", footerText = "x")))

        model.onAction(PageWorkbenchAction.Run)

        val footer = api.written.single().first.stamps.lines.single()
        assertThat(footer.font).isEqualTo(StampFont.TIMES)
        assertThat(footer.marginPt).isEqualTo(20f)
    }

    @Test
    fun `a margin that is not a number is a form error`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(marginText = "wide")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `exhibit numbering can be numbers instead of letters`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(exhibitOn = true, exhibitNumbers = true, footerText = "")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written.single().first.stamps.exhibit?.format(0)).isEqualTo("Exhibit 1")
    }

    @Test
    fun `free crop margins reach the job, and none means no crop`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditCrop(CropForm(left = "10", top = "20")))

        model.onAction(PageWorkbenchAction.Run)

        val crop = api.written.single().first.cropInsets
        assertThat(crop?.leftPt).isEqualTo(10f)
        assertThat(crop?.topPt).isEqualTo(20f)
        assertThat(crop?.rightPt).isEqualTo(0f)
    }

    @Test
    fun `a crop that is not a number, or is negative, is a form error`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.EditCrop(CropForm(left = "-4")))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo(PageWorkbenchViewModel.REASON_FORM)
    }

    @Test
    fun `a chosen image becomes the image watermark of the job, with its size`() {
        val model = model()
        model.add("a")
        val image = WatermarkImageSource(jpeg = ByteArray(8), widthPx = 400, heightPx = 200)
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.SetWatermarkImage(image))
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.EditStamps(StampForm(watermarkImageWidth = "150", footerText = "")))

        model.onAction(PageWorkbenchAction.Run)

        val mark = api.written.single().first.stamps.watermark
        assertThat(mark?.text).isNull()
        assertThat(mark?.image?.widthPt).isEqualTo(150f)
        assertThat(mark?.image?.jpeg?.widthPx).isEqualTo(400)
        assertThat(mark?.image?.jpeg?.components).isEqualTo(3)
    }

    @Test
    fun `clearing the image watermark leaves the text one, or none`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.SetWatermarkImage(WatermarkImageSource(ByteArray(4), 2, 2)))
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.SetWatermarkImage(null))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written.single().first.stamps.watermark).isNull()
    }

    @Test
    fun `an image watermark is written on the order tab too, as the text one is`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetWatermarkImage(WatermarkImageSource(ByteArray(8), widthPx = 400, heightPx = 200)))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(model.state.value.tab).isEqualTo(WorkbenchTab.ORDER)
        assertThat(api.written.single().first.stamps.watermark?.image).isNotNull()
    }

    @Test
    fun `opening the numbers tab writes no footer until page numbers are switched on`() {
        val model = model()
        model.add("a")
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.STAMPS))
        model.onAction(PageWorkbenchAction.SetTab(WorkbenchTab.ORDER))

        model.onAction(PageWorkbenchAction.Run)

        assertThat(api.written.single().first.stamps.lines).isEmpty()
    }

    @Test
    fun `rotate and remove act on every selected tile, and one undo takes the whole change back`() {
        val model = model()
        model.add("a")
        val keys = model.keys()
        model.onAction(PageWorkbenchAction.ToggleSelect(keys[0]))
        model.onAction(PageWorkbenchAction.ToggleSelect(keys[1]))

        model.onAction(PageWorkbenchAction.RotatePage(keys[0], 1))
        assertThat(model.state.value.pages.map { it.rotation }).containsExactly(90, 90, 0).inOrder()

        model.onAction(PageWorkbenchAction.Undo)
        assertThat(model.state.value.pages.map { it.rotation }).containsExactly(0, 0, 0).inOrder()

        model.onAction(PageWorkbenchAction.ToggleSelect(keys[0]))
        model.onAction(PageWorkbenchAction.ToggleSelect(keys[1]))
        model.onAction(PageWorkbenchAction.RemovePage(keys[1]))
        assertThat(model.order()).containsExactly(Pair("a", 2)).inOrder()
    }

    @Test
    fun `discard brings back a file taken out of the grid, in its place`() {
        val model = model()
        model.add("a")
        model.add("b")
        model.onAction(PageWorkbenchAction.RemoveFile(DocumentId("a")))
        assertThat(model.state.value.files.map { it.documentId.value }).containsExactly("b")

        model.onAction(PageWorkbenchAction.Discard)

        assertThat(model.state.value.files.map { it.documentId.value }).containsExactly("a", "b").inOrder()
        assertThat(model.order()).hasSize(6)
        model.onAction(PageWorkbenchAction.Run)
        assertThat(api.written.single().first.sources.map { it.documentId.value }).containsExactly("a", "b")
    }

    @Test
    fun `removing blank pages takes out only the chosen blank pages when a selection exists`() {
        val model = model()
        model.add("a")
        api.kindsAnswer = { pages -> pages.map { if (it == 1) PageKind.BLANK else PageKind.CONTENT } }
        model.onAction(PageWorkbenchAction.Classify(detectSeparators = false))
        val keys = model.keys()

        model.onAction(PageWorkbenchAction.ToggleSelect(keys[0]))
        model.onAction(PageWorkbenchAction.RemoveBlankPages)
        assertThat(model.order()).containsExactly(Pair("a", 0), Pair("a", 1), Pair("a", 2)).inOrder()

        model.onAction(PageWorkbenchAction.ClearSelection)
        model.onAction(PageWorkbenchAction.ToggleSelect(keys[1]))
        model.onAction(PageWorkbenchAction.RemoveBlankPages)
        assertThat(model.order()).containsExactly(Pair("a", 0), Pair("a", 2)).inOrder()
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
