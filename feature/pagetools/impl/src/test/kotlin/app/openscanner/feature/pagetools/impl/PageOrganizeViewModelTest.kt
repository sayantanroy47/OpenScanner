// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.SavedStateHandle
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.BLANK_PAGE_INDEX
import app.openscanner.engine.pdf.PdfOpenResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

class PageOrganizeViewModelTest {
    private val id = DocumentId("doc")
    private lateinit var tools: FakePdfToolApi
    private val library = FakePdfLibrary()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tools = FakePdfToolApi().apply { add(testDocument("doc", "Contract")) }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun organizer(pages: Int = 3) = PageOrganizeViewModel(
        id,
        SavedStateHandle(),
        tools,
        FakeSignaturePlacements(),
        NoPageThumbnails,
        library,
    ).also {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(pages)) }
        it.onAction(PageOrganizeAction.Unlock(""))
    }

    private fun PageOrganizeViewModel.indexes(): List<Int> = state.value.pages.map { it.sourceIndex }

    @Test
    fun `a working order is kept in the saved state, and a new model starts from it as unsaved changes`() {
        val handle = SavedStateHandle()
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(3)) }
        val first = PageOrganizeViewModel(id, handle, tools, FakeSignaturePlacements(), NoPageThumbnails, library)
        first.onAction(PageOrganizeAction.Move(position = 0, delta = 1))

        val second = PageOrganizeViewModel(id, handle, tools, FakeSignaturePlacements(), NoPageThumbnails, library)

        assertThat(second.indexes()).containsExactly(1, 0, 2).inOrder()
        assertThat(second.state.value.dirty).isTrue()
    }

    @Test
    fun `a document opens with its pages in the order the file has them`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(3)) }
        val model = PageOrganizeViewModel(id, SavedStateHandle(), tools, FakeSignaturePlacements(), NoPageThumbnails, library)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(model.state.value.title).isEqualTo("Contract")
        assertThat(model.indexes()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.dirty).isFalse()
    }

    @Test
    fun `an encrypted document asks for its password before anything can be changed`() {
        tools.inspectAnswer = { _, password ->
            if (password == "pw") PdfOpenResult.Opened(testInfo(2)) else PdfOpenResult.PasswordRequired
        }

        val model = PageOrganizeViewModel(id, SavedStateHandle(), tools, FakeSignaturePlacements(), NoPageThumbnails, library)
        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.PASSWORD_REQUIRED)

        model.onAction(PageOrganizeAction.Move(0, 1))
        assertThat(model.state.value.undoSteps).isEqualTo(0)

        model.onAction(PageOrganizeAction.Unlock("pw"))
        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(model.indexes()).containsExactly(0, 1).inOrder()
    }

    @Test
    fun `a wrong password is reported and the document stays closed`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.WrongPassword }

        val model = PageOrganizeViewModel(id, SavedStateHandle(), tools, FakeSignaturePlacements(), NoPageThumbnails, library)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.WRONG_PASSWORD)
        assertThat(model.state.value.pages).isEmpty()
    }

    @Test
    fun `a file that cannot be read shows its failure reason`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Unreadable("pdf_unreadable") }

        val model = PageOrganizeViewModel(id, SavedStateHandle(), tools, FakeSignaturePlacements(), NoPageThumbnails, library)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.FAILED)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_unreadable")
    }

    @Test
    fun `moving a page changes the working order and counts as one undoable step`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.Move(position = 0, delta = 1))

        assertThat(model.indexes()).containsExactly(1, 0, 2).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(1)
        assertThat(model.state.value.dirty).isTrue()
    }

    @Test
    fun `moving a page off either end does nothing and takes no step`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.Move(position = 0, delta = -1))
        model.onAction(PageOrganizeAction.Move(position = 2, delta = 1))

        assertThat(model.indexes()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(0)
    }

    @Test
    fun `a move can jump several places at once and is clamped to the document`() {
        val model = organizer(pages = 5)

        model.onAction(PageOrganizeAction.Move(position = 0, delta = 9))

        assertThat(model.indexes()).containsExactly(1, 2, 3, 4, 0).inOrder()
    }

    @Test
    fun `the moves of one drag along the strip are one undoable step`() {
        val model = organizer(pages = 5)

        model.onAction(PageOrganizeAction.BeginDrag)
        model.onAction(PageOrganizeAction.Move(position = 0, delta = 1))
        model.onAction(PageOrganizeAction.Move(position = 1, delta = 1))
        model.onAction(PageOrganizeAction.Move(position = 2, delta = 1))
        model.onAction(PageOrganizeAction.EndDrag)

        assertThat(model.indexes()).containsExactly(1, 2, 3, 0, 4).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(1)

        model.onAction(PageOrganizeAction.Undo)

        assertThat(model.indexes()).containsExactly(0, 1, 2, 3, 4).inOrder()
    }

    @Test
    fun `a move made after a drag ends is a step of its own`() {
        val model = organizer(pages = 4)

        model.onAction(PageOrganizeAction.BeginDrag)
        model.onAction(PageOrganizeAction.Move(position = 0, delta = 1))
        model.onAction(PageOrganizeAction.EndDrag)
        model.onAction(PageOrganizeAction.Move(position = 2, delta = -1))

        assertThat(model.state.value.undoSteps).isEqualTo(2)
    }

    @Test
    fun `a page picked up and dropped where it was changes nothing and leaves no pick behind`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.PickUp(1))
        model.onAction(PageOrganizeAction.DropAt(1))

        assertThat(model.state.value.picked).isNull()
        assertThat(model.indexes()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(0)
    }

    @Test
    fun `turning a page adds a quarter turn to the rotation it shows`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.Rotate(position = 1, quarterTurns = 1))
        model.onAction(PageOrganizeAction.Rotate(position = 1, quarterTurns = 1))
        model.onAction(PageOrganizeAction.Rotate(position = 1, quarterTurns = 3))

        // 0 -> 90 -> 180 -> (180 + 270) mod 360 = 90
        assertThat(model.state.value.pages[1].rotation).isEqualTo(90)
        assertThat(model.state.value.undoSteps).isEqualTo(3)
    }

    @Test
    fun `removing a page takes it out of the working order`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.Remove(position = 1))

        assertThat(model.indexes()).containsExactly(0, 2).inOrder()
    }

    @Test
    fun `a document keeps at least one page, so the last one cannot be removed`() {
        val model = organizer(pages = 1)

        model.onAction(PageOrganizeAction.Remove(position = 0))

        assertThat(model.indexes()).containsExactly(0)
        assertThat(model.state.value.errorKey).isEqualTo(PageOrganizeViewModel.REASON_LAST_PAGE)
    }

    @Test
    fun `undo takes back the last change, then the one before it`() {
        val model = organizer()
        model.onAction(PageOrganizeAction.Move(0, 1))
        model.onAction(PageOrganizeAction.Remove(0))

        model.onAction(PageOrganizeAction.Undo)
        assertThat(model.indexes()).containsExactly(1, 0, 2).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(1)

        model.onAction(PageOrganizeAction.Undo)
        assertThat(model.indexes()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.dirty).isFalse()
    }

    @Test
    fun `undo with nothing to undo changes nothing`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.Undo)

        assertThat(model.indexes()).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun `discard throws every unsaved change away at once`() {
        val model = organizer()
        model.onAction(PageOrganizeAction.Move(0, 2))
        model.onAction(PageOrganizeAction.Rotate(0, 2))

        model.onAction(PageOrganizeAction.Discard)

        assertThat(model.indexes()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(0)
        assertThat(model.state.value.dirty).isFalse()
    }

    @Test
    fun `saving writes the working order and then shows what the file now holds`() {
        val model = organizer()
        model.onAction(PageOrganizeAction.Remove(1))
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(2)) }

        model.onAction(PageOrganizeAction.Save)

        assertThat(tools.editPagesCalls.single().third.map { it.sourceIndex }).containsExactly(0, 2).inOrder()
        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(model.state.value.justSaved).isTrue()
        assertThat(model.state.value.dirty).isFalse()
        assertThat(model.state.value.undoSteps).isEqualTo(0)
    }

    @Test
    fun `saving a document with no changes writes nothing`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.Save)

        assertThat(tools.editPagesCalls).isEmpty()
    }

    @Test
    fun `a failed save keeps the edits so the person can try again`() {
        val model = organizer()
        model.onAction(PageOrganizeAction.Move(0, 1))
        tools.editPagesResult = OsResult.failure(OsError.Failed("pdf_edit_encrypted_rewrite"))

        model.onAction(PageOrganizeAction.Save)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.READY)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_edit_encrypted_rewrite")
        assertThat(model.state.value.dirty).isTrue()
        assertThat(model.indexes()).containsExactly(1, 0, 2).inOrder()
    }

    @Test
    fun `the password is passed to every save, since the file needs it to change`() {
        tools.inspectAnswer = { _, password -> if (password == "pw") PdfOpenResult.Opened(testInfo(2)) else PdfOpenResult.PasswordRequired }
        val model = PageOrganizeViewModel(id, SavedStateHandle(), tools, FakeSignaturePlacements(), NoPageThumbnails, library)
        model.onAction(PageOrganizeAction.Unlock("pw"))
        model.onAction(PageOrganizeAction.Move(0, 1))

        model.onAction(PageOrganizeAction.Save)

        assertThat(tools.editPagesCalls.single().second).isEqualTo("pw")
    }

    @Test
    fun `dismissing a message clears it without touching the pages`() {
        val model = organizer(pages = 1)
        model.onAction(PageOrganizeAction.Remove(0))

        model.onAction(PageOrganizeAction.DismissMessage)

        assertThat(model.state.value.errorKey).isNull()
        assertThat(model.indexes()).containsExactly(0)
    }

    @Test
    fun `duplicating a page puts a second copy straight after it`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.Duplicate(position = 1))

        assertThat(model.indexes()).containsExactly(0, 1, 1, 2).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(1)
    }

    @Test
    fun `a blank page goes straight after the page it was asked for`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.InsertBlank(afterPosition = 0))

        assertThat(model.state.value.pages.map { it.sourceIndex })
            .containsExactly(0, BLANK_PAGE_INDEX, 1, 2).inOrder()
    }

    @Test
    fun `the picker lists the library's documents other than this one`() {
        // The organised document is `id` (the "doc" of this class's setUp); it is in the library too, and must not be offered.
        library.library.value = listOf(testDocument("other", "Appendix"), testDocument(id.value, "Contract"))
        val model = organizer()

        assertThat(model.state.value.library.map { it.id.value }).containsExactly("other")
    }

    @Test
    fun `a scan is inserted through its PDF copy, and the copy's pages are the ones placed`() {
        library.library.value = listOf(testScan("scan", "Receipt"))
        library.copies[DocumentId("scan")] = testDocument("scan-copy", "Receipt (PDF)").copy(pdfCopyOf = DocumentId("scan"))
        val model = organizer()

        model.onAction(PageOrganizeAction.InsertFrom(DocumentId("scan")))

        assertThat(library.copyRequests).containsExactly(DocumentId("scan"))
        assertThat(model.state.value.pages.count { it.document == DocumentId("scan-copy") }).isEqualTo(3)
        assertThat(model.state.value.pages.none { it.document == DocumentId("scan") }).isTrue()
    }

    @Test
    fun `inserting from a document places every one of its pages where the picker was opened`() {
        tools.add(testDocument("other", "Appendix"))
        val model = organizer()
        tools.inspectAnswer = { id, _ ->
            if (id.value == "other") PdfOpenResult.Opened(testInfo(2)) else PdfOpenResult.Opened(testInfo(3))
        }
        model.onAction(PageOrganizeAction.OpenPicker(afterPosition = 0))

        model.onAction(PageOrganizeAction.InsertFrom(DocumentId("other")))

        val pages = model.state.value.pages
        assertThat(pages.map { it.sourceIndex }).containsExactly(0, 0, 1, 1, 2).inOrder()
        assertThat(pages.map { it.document?.value }).containsExactly(null, "other", "other", null, null).inOrder()
        assertThat(model.state.value.pickerAfter).isNull()
    }

    @Test
    fun `a locked document cannot be inserted, and the picker says why`() {
        tools.add(testDocument("locked", "Locked"))
        val model = organizer()
        tools.inspectAnswer = { id, _ ->
            if (id.value == "locked") PdfOpenResult.PasswordRequired else PdfOpenResult.Opened(testInfo(3))
        }
        model.onAction(PageOrganizeAction.OpenPicker(afterPosition = 0))

        model.onAction(PageOrganizeAction.InsertFrom(DocumentId("locked")))

        assertThat(model.indexes()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.errorKey).isEqualTo(PageOrganizeViewModel.REASON_LOCKED_INSERT)
    }

    @Test
    fun `selecting pages and extracting them writes the selection in its order as a new document`() {
        val model = organizer()
        model.onAction(PageOrganizeAction.ToggleSelect(position = 2))
        model.onAction(PageOrganizeAction.ToggleSelect(position = 0))

        model.onAction(PageOrganizeAction.ExtractSelected)

        assertThat(tools.extractCalls.single().map { it.sourceIndex }).containsExactly(0, 2).inOrder()
        assertThat(model.state.value.extractedDocumentId).isEqualTo("extracted")
        assertThat(model.state.value.selected).isEmpty()
    }

    @Test
    fun `toggling a selected page off removes it from the selection`() {
        val model = organizer()
        model.onAction(PageOrganizeAction.ToggleSelect(position = 1))

        model.onAction(PageOrganizeAction.ToggleSelect(position = 1))

        assertThat(model.state.value.selected).isEmpty()
    }

    @Test
    fun `a change to the order clears the selection, since positions no longer name the same pages`() {
        val model = organizer()
        model.onAction(PageOrganizeAction.ToggleSelect(position = 1))

        model.onAction(PageOrganizeAction.Move(position = 0, delta = 1))

        assertThat(model.state.value.selected).isEmpty()
    }

    @Test
    fun `extracting with nothing selected does nothing`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.ExtractSelected)

        assertThat(tools.extractCalls).isEmpty()
    }

    @Test
    fun `a picked page is dropped where the next tap puts it, and the other pages keep their order`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.PickUp(0))
        assertThat(model.state.value.picked).isEqualTo(0)
        model.onAction(PageOrganizeAction.DropAt(2))

        assertThat(model.indexes()).containsExactly(1, 2, 0).inOrder()
        assertThat(model.state.value.picked).isNull()
    }

    @Test
    fun `tapping the picked page again puts it back and takes no step`() {
        val model = organizer()

        model.onAction(PageOrganizeAction.PickUp(1))
        model.onAction(PageOrganizeAction.DropAt(1))

        assertThat(model.indexes()).containsExactly(0, 1, 2).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(0)
        assertThat(model.state.value.picked).isNull()
    }

    @Test
    fun `two copies of a page have tile keys of their own, and a turn keeps a tile key`() {
        val copy = OutputPage(sourceIndex = 0, rotation = 0)
        val keys = tileKeysOf(listOf(copy, copy, OutputPage(sourceIndex = 1, rotation = 0)))

        assertThat(keys.distinct()).hasSize(3)
        assertThat(tileKeysOf(listOf(OutputPage(sourceIndex = 0, rotation = 90)))).isEqualTo(tileKeysOf(listOf(copy)))
    }

    @Test
    fun `the pure helpers keep the order and the rotation rules`() {
        val pages = listOf(OutputPage(0, 0), OutputPage(1, 90), OutputPage(2, 0))

        assertThat(PageOrganizeViewModel.moved(pages, position = 2, delta = -1).map { it.sourceIndex })
            .containsExactly(0, 2, 1).inOrder()
        assertThat(PageOrganizeViewModel.rotated(pages, position = 1, quarterTurns = 1)[1].rotation).isEqualTo(180)
        assertThat(PageOrganizeViewModel.rotated(pages, position = 9, quarterTurns = 1)).isEqualTo(pages)
    }

    @Test
    fun `rotate and remove act on every selected page, and one undo takes the change back`() {
        val model = organizer(pages = 4)
        model.onAction(PageOrganizeAction.ToggleSelect(0))
        model.onAction(PageOrganizeAction.ToggleSelect(2))

        model.onAction(PageOrganizeAction.Rotate(0, 1))
        assertThat(model.state.value.pages.map { it.rotation }).containsExactly(90, 0, 90, 0).inOrder()
        assertThat(model.state.value.undoSteps).isEqualTo(1)

        model.onAction(PageOrganizeAction.Undo)
        model.onAction(PageOrganizeAction.ToggleSelect(0))
        model.onAction(PageOrganizeAction.ToggleSelect(2))
        model.onAction(PageOrganizeAction.Remove(2))
        assertThat(model.indexes()).containsExactly(1, 3).inOrder()
    }

    @Test
    fun `a removal that would take every page is refused, and a selection that is every page counts as every page`() {
        val model = organizer(pages = 2)
        model.onAction(PageOrganizeAction.ToggleSelect(0))
        model.onAction(PageOrganizeAction.ToggleSelect(1))

        model.onAction(PageOrganizeAction.Remove(0))

        assertThat(model.indexes()).containsExactly(0, 1).inOrder()
        assertThat(model.state.value.errorKey).isEqualTo(PageOrganizeViewModel.REASON_LAST_PAGE)
    }

    @Test
    fun `a page's turn is shown beyond the rotation its file gives it`() {
        assertThat(shownQuarterTurns(rotation = 90, fileRotation = 0)).isEqualTo(1)
        assertThat(shownQuarterTurns(rotation = 0, fileRotation = 90)).isEqualTo(3)
        assertThat(shownQuarterTurns(rotation = 180, fileRotation = 270)).isEqualTo(3)
        assertThat(
            PageOrganizeViewModel.removed(listOf(OutputPage(0, 0), OutputPage(1, 0), OutputPage(2, 0)), setOf(1)).map { it.sourceIndex },
        )
            .containsExactly(0, 2).inOrder()
    }
}
