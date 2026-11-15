// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.PageProgress
import app.openscanner.core.domain.pdf.PdfToolApi
import app.openscanner.core.domain.pdf.SplitMode
import app.openscanner.core.domain.pdf.SplitOutcome
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

class SplitViewModelTest {
    private val id = DocumentId("doc")
    private lateinit var tools: FakePdfToolApi

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tools = FakePdfToolApi().apply {
            add(testDocument("doc", "Report"))
            inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(5)) }
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `the document opens with its page count and ranges as the default choice`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(model.state.value.pageCount).isEqualTo(5)
        assertThat(model.state.value.choice).isEqualTo(SplitChoice.RANGES)
    }

    @Test
    fun `a range shows how many parts it makes before anything is written`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.SetRanges("1-2, 4"))

        assertThat(model.state.value.previewParts).isEqualTo(2)
        assertThat(tools.splitCalls).isEmpty()
    }

    @Test
    fun `pages no part names are named as left out of the split`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.SetRanges("1-2"))

        assertThat(model.state.value.leftOutPages).containsExactly(2, 3, 4).inOrder()
    }

    @Test
    fun `a split that names every page, and the size mode, leave no page out`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.SetRanges("1-5"))
        assertThat(model.state.value.leftOutPages).isEmpty()

        model.onAction(SplitAction.Choose(SplitChoice.SIZE))
        assertThat(model.state.value.leftOutPages).isEmpty()
    }

    @Test
    fun `pages left out read as ranges, counted from one`() {
        assertThat(SplitViewModel.pageRunsText(listOf(2))).isEqualTo("3")
        assertThat(SplitViewModel.pageRunsText(listOf(1, 2, 3, 5))).isEqualTo("2-4, 6")
        assertThat(SplitViewModel.pageRunsText(listOf(2, 3, 4))).isEqualTo("3-5")
    }

    @Test
    fun `a range outside the document shows its reason and no preview`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.SetRanges("9"))

        assertThat(model.state.value.previewParts).isNull()
        assertThat(model.state.value.errorKey).isEqualTo("pdf_range_outside")
    }

    @Test
    fun `every N pages previews the number of parts that makes`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.Choose(SplitChoice.EVERY))
        model.onAction(SplitAction.SetEvery("2"))

        assertThat(model.state.value.previewParts).isEqualTo(3)
    }

    @Test
    fun `a page count that is not a number is refused by the planner`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.Choose(SplitChoice.EVERY))
        model.onAction(SplitAction.SetEvery("many"))

        assertThat(model.state.value.errorKey).isEqualTo(app.openscanner.core.domain.pdf.SplitPlanner.REASON_COUNT)
    }

    @Test
    fun `by bookmarks previews one part per top-level bookmark`() {
        tools.inspectAnswer = { _, _ ->
            PdfOpenResult.Opened(testInfo(4, bookmarks = listOf(PdfBookmark("A", 0, 0), PdfBookmark("B", 2, 0))))
        }
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.Choose(SplitChoice.BOOKMARKS))

        assertThat(model.state.value.previewParts).isEqualTo(2)
    }

    @Test
    fun `by bookmarks with none shows the reason`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.Choose(SplitChoice.BOOKMARKS))

        assertThat(model.state.value.errorKey).isEqualTo(app.openscanner.core.domain.pdf.SplitPlanner.REASON_NO_BOOKMARKS)
    }

    @Test
    fun `by target size has no preview, because each page must be measured first`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)

        model.onAction(SplitAction.Choose(SplitChoice.SIZE))

        assertThat(model.state.value.previewParts).isNull()
    }

    @Test
    fun `a target size in megabytes becomes bytes for the split`() {
        val model = SplitViewModel(id, tools, NoPageThumbnails)
        model.onAction(SplitAction.Choose(SplitChoice.SIZE))
        model.onAction(SplitAction.SetTargetMb("2"))

        model.onAction(SplitAction.Split)

        assertThat(tools.splitCalls.single()).isEqualTo(SplitMode.ToTargetSize((2 * 1_048_576L)))
    }

    @Test
    fun `a split with its parts made names the new documents and any oversized pages`() {
        tools.splitResult = OsResult.success(
            SplitOutcome(
                documents = listOf(testDocument("p1"), testDocument("p2")),
                oversizedPages = listOf(3),
            ),
        )
        val model = SplitViewModel(id, tools, NoPageThumbnails)
        model.onAction(SplitAction.SetRanges("1, 2"))

        model.onAction(SplitAction.Split)

        assertThat(model.state.value.resultDocumentIds).containsExactly("p1", "p2").inOrder()
        assertThat(model.state.value.oversizedPages).containsExactly(3)
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `a split that throws is not left busy, and says the write failed`() {
        val throwing = object : PdfToolApi by tools {
            override suspend fun split(
                documentId: DocumentId,
                password: String?,
                info: PdfInfo,
                mode: SplitMode,
                onProgress: PageProgress?,
            ): OsResult<SplitOutcome> = throw IllegalStateException("the disk went away")
        }
        val model = SplitViewModel(id, throwing, NoPageThumbnails)
        model.onAction(SplitAction.SetRanges("1"))

        model.onAction(SplitAction.Split)

        assertThat(model.state.value.busy).isFalse()
        assertThat(model.state.value.failedWrite).isTrue()
        assertThat(model.state.value.errorKey).isEqualTo("pdf_write_failed")
        assertThat(model.state.value.resultDocumentIds).isEmpty()
    }

    @Test
    fun `a failed split shows its reason and makes no documents`() {
        tools.splitResult = OsResult.failure(OsError.Failed("pdf_write_failed"))
        val model = SplitViewModel(id, tools, NoPageThumbnails)
        model.onAction(SplitAction.SetRanges("1"))

        model.onAction(SplitAction.Split)

        assertThat(model.state.value.errorKey).isEqualTo("pdf_write_failed")
        assertThat(model.state.value.resultDocumentIds).isEmpty()
    }

    @Test
    fun `a locked document asks for its password, and opens once it is given`() {
        tools.inspectAnswer = { _, password -> if (password == "pw") PdfOpenResult.Opened(testInfo(5)) else PdfOpenResult.PasswordRequired }
        val model = SplitViewModel(id, tools, NoPageThumbnails)
        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.PASSWORD_REQUIRED)

        model.onAction(SplitAction.Unlock("pw"))

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(model.state.value.pageCount).isEqualTo(5)
    }

    @Test
    fun `the mode and text map to the planner's mode`() {
        val state = SplitUiState(choice = SplitChoice.EVERY, everyText = " 3 ")

        assertThat(SplitViewModel.modeOf(state)).isEqualTo(SplitMode.EveryPages(3))
        assertThat(SplitViewModel.modeOf(state.copy(choice = SplitChoice.BOOKMARKS))).isEqualTo(SplitMode.ByBookmarks)
        assertThat(SplitViewModel.modeOf(state.copy(choice = SplitChoice.RANGES, rangesText = "1"))).isEqualTo(SplitMode.Ranges("1"))
    }

    @Test
    fun `a megabyte figure is read with a decimal comma as well as a point`() {
        assertThat(SplitViewModel.targetBytesOf("1,5")).isEqualTo(1_572_864L)
        assertThat(SplitViewModel.targetBytesOf("1.5")).isEqualTo(1_572_864L)
    }

    @Test
    fun `a megabyte figure that is not a positive number reads as zero, which the planner refuses`() {
        assertThat(SplitViewModel.targetBytesOf("")).isEqualTo(0L)
        assertThat(SplitViewModel.targetBytesOf("-2")).isEqualTo(0L)
        assertThat(SplitViewModel.targetBytesOf("lots")).isEqualTo(0L)
        assertThat(SplitViewModel.targetBytesOf("5000")).isEqualTo(0L)
    }
}
