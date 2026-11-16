// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.pagetools.impl

import androidx.lifecycle.SavedStateHandle
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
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

class MergeViewModelTest {
    private lateinit var tools: FakePdfToolApi
    private lateinit var library: FakePdfLibrary

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        library = FakePdfLibrary()
        tools = FakePdfToolApi().apply {
            add(testDocument("a", "Alpha"))
            add(testDocument("b", "Beta"))
            add(testDocument("c", "Gamma"))
            inspectAnswer =
                { _, password -> if (password == "locked-pw") PdfOpenResult.Opened(testInfo(4)) else PdfOpenResult.Opened(testInfo(2)) }
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun model(): MergeViewModel = MergeViewModel(SavedStateHandle(), tools, library)

    private fun MergeViewModel.add(id: String) = onAction(MergeAction.Add(DocumentId(id)))

    @Test
    fun `the list is kept in the saved state, and a new model has it back in its order with its ranges`() {
        val handle = SavedStateHandle()
        val first = MergeViewModel(handle, tools, library)
        first.add("a")
        first.add("b")
        first.onAction(MergeAction.SetRange(1, "2"))
        first.onAction(MergeAction.Move(1, -1))

        val second = MergeViewModel(handle, tools, library)

        assertThat(second.state.value.entries.map { it.documentId.value }).containsExactly("b", "a").inOrder()
        assertThat(second.state.value.entries.first().range).isEqualTo("2")
        assertThat(second.state.value.entries.first().pageCount).isEqualTo(2)
    }

    @Test
    fun `a document unlocked before the list was kept needs its password again, and the password is not kept`() {
        val handle = SavedStateHandle()
        val first = MergeViewModel(handle, tools, library)
        first.add("a")
        first.onAction(MergeAction.Unlock(0, "locked-pw"))
        assertThat(first.state.value.entries.single().locked).isFalse()

        val second = MergeViewModel(handle, tools, library)

        val entry = second.state.value.entries.single()
        assertThat(entry.locked).isTrue()
        assertThat(entry.password).isNull()
        assertThat(handle.get<List<String>>(MergeViewModel.KEY_ENTRIES).orEmpty().joinToString()).doesNotContain("locked-pw")
    }

    @Test
    fun `the picker offers the documents the library offers`() {
        library.library.value = listOf(testDocument("a", "Alpha"), testDocument("b", "Beta"), testDocument("c", "Gamma"))
        val model = model()

        assertThat(model.state.value.library.map { it.id.value }).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun `a scan joins the merge as its PDF copy, which is made for it and is the entry's document`() {
        tools.add(testScan("s", "Invoice"))
        library.copies[DocumentId("s")] = testDocument("c", "Invoice (PDF)")
        val model = model()

        model.add("s")

        assertThat(library.copyRequests).containsExactly(DocumentId("s"))
        val entry = model.state.value.entries.single()
        assertThat(entry.documentId).isEqualTo(DocumentId("c"))
        assertThat(entry.scanId).isEqualTo(DocumentId("s"))
        // The bookmark of a merged scan carries the copy's title (A6-011).
        assertThat(entry.title).isEqualTo("Invoice (PDF)")
        assertThat(model.state.value.copyingTitle).isNull()
    }

    @Test
    fun `a scan whose copy cannot be made is said so, and is not added`() {
        tools.add(testScan("s", "Invoice"))
        library.copyFailure = OsError.Failed("pdf_copy_failed")
        val model = model()

        model.add("s")

        assertThat(model.state.value.entries).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo("pdf_copy_failed")
        assertThat(model.state.value.copyingTitle).isNull()
    }

    @Test
    fun `a scan whose copy cannot be read is said so, and is not added`() {
        tools.add(testScan("s", "Invoice"))
        library.copies[DocumentId("s")] = testDocument("c", "Invoice (PDF)")
        tools.inspectAnswer = { _, _ -> PdfOpenResult.Unreadable("pdf_unreadable") }
        val model = model()

        model.add("s")

        assertThat(model.state.value.entries).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo("pdf_unreadable")
        assertThat(model.state.value.copyingTitle).isNull()
    }

    @Test
    fun `a scan already in the merge, or its copy, is not added again`() {
        tools.add(testScan("s", "Invoice"))
        library.copies[DocumentId("s")] = testDocument("c", "Invoice (PDF)")
        val model = model()

        model.add("s")
        model.add("s")

        assertThat(model.state.value.entries).hasSize(1)
    }

    @Test
    fun `a document added is counted and joins the list in the order added`() {
        val model = model()

        model.add("a")
        model.add("b")

        assertThat(model.state.value.entries.map { it.title }).containsExactly("Alpha", "Beta").inOrder()
        assertThat(model.state.value.entries.map { it.pageCount }).containsExactly(2, 2).inOrder()
    }

    @Test
    fun `a document that has left the library is said so, not added or ignored`() {
        val model = model()

        model.add("gone")

        assertThat(model.state.value.entries).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo("pdf_missing")
    }

    @Test
    fun `adding a document twice does not list it twice`() {
        val model = model()

        model.add("a")
        model.add("a")

        assertThat(model.state.value.entries).hasSize(1)
    }

    @Test
    fun `starting from a document puts it in the merge and names the output`() {
        val model = model()

        model.onAction(MergeAction.Start(DocumentId("b"), defaultTitle = "Merged document"))

        assertThat(model.state.value.entries.map { it.documentId.value }).containsExactly("b")
        assertThat(model.state.value.outputTitle).isEqualTo("Merged document")
    }

    @Test
    fun `documents the library sends join the merge in the order they were chosen, and one is not a merge yet`() {
        val model = model()

        model.onAction(MergeAction.Start(null, defaultTitle = "Merged document", documentIds = listOf(DocumentId("c"), DocumentId("a"))))

        assertThat(model.state.value.entries.map { it.documentId.value }).containsExactly("c", "a").inOrder()
        assertThat(model.state.value.canMerge).isTrue()

        val single = model()
        single.onAction(MergeAction.Start(null, defaultTitle = "Merged document", documentIds = listOf(DocumentId("b"))))

        assertThat(single.state.value.canMerge).isFalse()
    }

    @Test
    fun `a merge needs at least two documents to run`() {
        val model = model()
        model.add("a")

        assertThat(model.state.value.canMerge).isFalse()
        model.onAction(MergeAction.Merge)
        assertThat(tools.mergeCalls).isEmpty()
    }

    @Test
    fun `a locked document blocks the merge until its password is given`() {
        tools.inspectAnswer = { _, password ->
            when (password) {
                "pw" -> PdfOpenResult.Opened(testInfo(3))
                null -> PdfOpenResult.PasswordRequired
                else -> PdfOpenResult.WrongPassword
            }
        }
        val model = model()
        model.add("a")
        model.add("b")
        assertThat(model.state.value.entries.map { it.locked }).containsExactly(true, true).inOrder()
        assertThat(model.state.value.canMerge).isFalse()

        model.onAction(MergeAction.Unlock(0, "wrong"))
        assertThat(model.state.value.errorKey).isEqualTo(MergeViewModel.REASON_WRONG_PASSWORD)
        assertThat(model.state.value.entries[0].locked).isTrue()

        model.onAction(MergeAction.Unlock(0, "pw"))
        model.onAction(MergeAction.Unlock(1, "pw"))

        assertThat(model.state.value.entries.map { it.locked }).containsExactly(false, false).inOrder()
        assertThat(model.state.value.canMerge).isTrue()
    }

    @Test
    fun `entries can be reordered, and the order is the order the merge sends`() {
        val model = model()
        model.add("a")
        model.add("b")
        model.add("c")

        model.onAction(MergeAction.Move(index = 2, delta = -2))
        model.onAction(MergeAction.Merge)

        val requests = tools.mergeCalls.single().first
        assertThat(requests.map { it.documentId.value }).containsExactly("c", "a", "b").inOrder()
    }

    @Test
    fun `an entry can be removed from the merge`() {
        val model = model()
        model.add("a")
        model.add("b")

        model.onAction(MergeAction.Remove(0))

        assertThat(model.state.value.entries.map { it.documentId.value }).containsExactly("b")
    }

    @Test
    fun `a blank range sends every page, and a range sends only its pages`() {
        val model = model()
        model.add("a")
        model.add("b")
        model.onAction(MergeAction.SetRange(index = 1, range = "2"))

        model.onAction(MergeAction.Merge)

        val requests = tools.mergeCalls.single().first
        assertThat(requests[0].pages).containsExactly(0, 1).inOrder()
        assertThat(requests[1].pages).containsExactly(1).inOrder()
    }

    @Test
    fun `an invalid range stops the merge and says why`() {
        val model = model()
        model.add("a")
        model.add("b")
        model.onAction(MergeAction.SetRange(index = 0, range = "9"))

        model.onAction(MergeAction.Merge)

        assertThat(tools.mergeCalls).isEmpty()
        assertThat(model.state.value.errorKey).isEqualTo("pdf_range_outside")
    }

    @Test
    fun `the output is titled with what was typed, or with the default when that is blank`() {
        val model = model()
        model.onAction(MergeAction.Start(initialDocumentId = null, defaultTitle = "Merged document"))
        model.add("a")
        model.add("b")

        model.onAction(MergeAction.Merge)
        assertThat(tools.mergeCalls.last().second).isEqualTo("Merged document")

        model.onAction(MergeAction.SetOutputTitle("Quarterly"))
        model.onAction(MergeAction.Merge)
        assertThat(tools.mergeCalls.last().second).isEqualTo("Quarterly")
    }

    @Test
    fun `the one bookmark per file choice is passed to the merge`() {
        val model = model()
        model.add("a")
        model.add("b")
        model.onAction(MergeAction.SetBookmarkEachFile(false))

        model.onAction(MergeAction.Merge)

        assertThat(tools.mergeCalls.single().third).isFalse()
    }

    @Test
    fun `a keep-bookmarks choice is carried to its document's request`() {
        val model = model()
        model.add("a")
        model.add("b")
        model.onAction(MergeAction.SetKeepBookmarks(index = 1, keep = false))

        model.onAction(MergeAction.Merge)

        assertThat(tools.mergeCalls.single().first.map { it.keepBookmarks }).containsExactly(true, false).inOrder()
    }

    @Test
    fun `a finished merge names the new document so the screen can finish`() {
        val model = model()
        model.add("a")
        model.add("b")

        model.onAction(MergeAction.Merge)

        assertThat(model.state.value.resultDocumentId).isEqualTo("merged")
        assertThat(model.state.value.busy).isFalse()
    }

    @Test
    fun `a failed merge shows its reason and offers the merge again`() {
        tools.mergeResult = OsResult.failure(OsError.Failed("pdf_write_failed"))
        val model = model()
        model.add("a")
        model.add("b")

        model.onAction(MergeAction.Merge)

        assertThat(model.state.value.errorKey).isEqualTo("pdf_write_failed")
        assertThat(model.state.value.resultDocumentId).isNull()
        assertThat(model.state.value.canMerge).isTrue()
    }

    @Test
    fun `the message can be dismissed`() {
        val model = model()
        model.add("a")
        model.add("b")
        model.onAction(MergeAction.SetRange(index = 0, range = "9"))
        model.onAction(MergeAction.Merge)
        assertThat(model.state.value.errorKey).isEqualTo("pdf_range_outside")

        model.onAction(MergeAction.DismissMessage)

        assertThat(model.state.value.errorKey).isNull()
    }
}
