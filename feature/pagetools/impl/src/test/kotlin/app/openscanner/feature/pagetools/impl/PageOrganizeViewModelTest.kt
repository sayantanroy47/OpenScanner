// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.pdf.OutputPage
import app.openscanner.core.model.DocumentId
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

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        tools = FakePdfToolApi().apply { add(testDocument("doc", "Contract")) }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun organizer(pages: Int = 3) = PageOrganizeViewModel(id, tools).also {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(pages)) }
        it.onAction(PageOrganizeAction.Unlock(""))
    }

    private fun PageOrganizeViewModel.indexes(): List<Int> = state.value.pages.map { it.sourceIndex }

    @Test
    fun `a document opens with its pages in the order the file has them`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Opened(testInfo(3)) }
        val model = PageOrganizeViewModel(id, tools)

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

        val model = PageOrganizeViewModel(id, tools)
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

        val model = PageOrganizeViewModel(id, tools)

        assertThat(model.state.value.status).isEqualTo(OrganizeStatus.WRONG_PASSWORD)
        assertThat(model.state.value.pages).isEmpty()
    }

    @Test
    fun `a file that cannot be read shows its failure reason`() {
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Unreadable("pdf_unreadable") }

        val model = PageOrganizeViewModel(id, tools)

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
        val model = PageOrganizeViewModel(id, tools)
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
    fun `the pure helpers keep the order and the rotation rules`() {
        val pages = listOf(OutputPage(0, 0), OutputPage(1, 90), OutputPage(2, 0))

        assertThat(PageOrganizeViewModel.moved(pages, position = 2, delta = -1).map { it.sourceIndex })
            .containsExactly(0, 2, 1).inOrder()
        assertThat(PageOrganizeViewModel.rotated(pages, position = 1, quarterTurns = 1)[1].rotation).isEqualTo(180)
        assertThat(PageOrganizeViewModel.rotated(pages, position = 9, quarterTurns = 1)).isEqualTo(pages)
    }
}
