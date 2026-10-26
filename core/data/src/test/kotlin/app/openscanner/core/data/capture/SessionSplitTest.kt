// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.capture

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.ocr.OcrStore
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.SourceMode
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/** M1 1.16-04: one session becomes several documents, with their files, their text and what was read off the paper. */
class SessionSplitTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val db = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(
            db.documents, db.pages, db.versions, temp.store, dispatchers,
            search = db.search, ocrResults = db.ocrResults,
        )
    }
    private val persistence by lazy { CapturePersistence(repository, temp.store, dispatchers) }
    private val ocrStore by lazy { OcrStore(db.ocrResults, db.search, db.pages, db.documents, dispatchers) }

    private suspend fun draftWith(count: Int): Pair<DocumentId, List<PageId>> {
        val draft = repository.create(title = "Stack", sourceMode = SourceMode.DOCUMENT, isDraft = true)
        val ids = (0 until count).map { index ->
            val id = Ids.page()
            val original = temp.store.originalFile(draft.id, id).apply {
                parentFile?.mkdirs()
                writeText("page $index")
            }
            repository.addPage(
                draft.id, original.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10,
            )
            id
        }
        return draft.id to ids
    }

    @Test
    fun three_separators_make_four_documents_and_the_sheets_are_gone() = runTest {
        val (draft, p) = draftWith(10)
        // a a S b S c c c S d
        val separators = listOf(p[2], p[4], p[8])
        val groups = listOf(
            SplitGroup(listOf(p[0], p[1]), asn = null, barcode = null),
            SplitGroup(listOf(p[3]), asn = null, barcode = null),
            SplitGroup(listOf(p[5], p[6], p[7]), asn = null, barcode = null),
            SplitGroup(listOf(p[9]), asn = null, barcode = null),
        )

        val made = persistence.finishSessionSplit(draft, separators, groups) { i, n -> "Stack $i of $n" }.getOrNull()!!

        assertThat(made).hasSize(4)
        assertThat(made.map { repository.pages(it).size }).containsExactly(2, 1, 3, 1).inOrder()
        assertThat(made.map { repository.document(it)!!.title })
            .containsExactly("Stack 1 of 4", "Stack 2 of 4", "Stack 3 of 4", "Stack 4 of 4").inOrder()
        assertThat(made.map { repository.document(it)!!.pageCount }).containsExactly(2, 1, 3, 1).inOrder()
        // The draft is gone, and so are the separator sheets' files.
        assertThat(repository.document(draft)).isNull()
        separators.forEach { assertThat(db.pages.byId(it.value)).isNull() }
    }

    @Test
    fun a_pages_files_move_with_it_and_its_rows_point_at_the_new_place() = runTest {
        val (draft, p) = draftWith(3)

        val made = persistence.finishSessionSplit(
            draft, listOf(p[1]), listOf(SplitGroup(listOf(p[0]), null, null), SplitGroup(listOf(p[2]), null, null)),
        ) { i, _ -> "Part $i" }.getOrNull()!!

        val moved = repository.pages(made[1]).single()
        assertThat(moved.documentId).isEqualTo(made[1])
        assertThat(moved.originalPath).isEqualTo(temp.store.originalFile(made[1], p[2]).absolutePath)
        assertThat(File(moved.originalPath).readText()).isEqualTo("page 2")
        // Nothing is left in the folder the page came from.
        assertThat(temp.store.pageDir(draft, p[2]).exists()).isFalse()
    }

    @Test
    fun the_number_and_the_code_are_recorded_on_the_document_they_belong_to() = runTest {
        val (draft, p) = draftWith(4)

        val made = persistence.finishSessionSplit(
            draft, listOf(p[1]),
            listOf(
                SplitGroup(listOf(p[0]), asn = 7L, barcode = null),
                SplitGroup(listOf(p[2], p[3]), asn = null, barcode = "INV-42"),
            ),
        ) { i, _ -> "Part $i" }.getOrNull()!!

        assertThat(repository.document(made[0])!!.asn).isEqualTo(7L)
        assertThat(repository.document(made[0])!!.barcode).isNull()
        assertThat(repository.document(made[1])!!.barcode).isEqualTo("INV-42")
        assertThat(repository.document(made[1])!!.asn).isNull()
    }

    @Test
    fun a_pages_text_goes_with_it_so_search_finds_it_in_the_new_document() = runTest {
        val (draft, p) = draftWith(2)
        ocrStore.save(
            pageId = p[1].value, engine = "e", engineVersion = "1", languageTag = "en",
            resultPath = temp.store.ocrFile(draft, p[1]).absolutePath, meanConfidence = 0.9f, userEdited = false,
            text = "invoice 4242",
        )

        val made = persistence.finishSessionSplit(
            draft, emptyList(), listOf(SplitGroup(listOf(p[0]), null, null), SplitGroup(listOf(p[1]), null, null)),
        ) { i, _ -> "Part $i" }.getOrNull()!!

        val indexed = db.indexedRows.single { it[0] == p[1].value }
        assertThat(indexed[1]).isEqualTo(made[1].value)
        assertThat(indexed[2]).isEqualTo("invoice 4242")
        assertThat(indexed[3]).isEqualTo("Part 2")
        assertThat(db.ocrResults.forPage(p[1].value)!!.resultPath)
            .isEqualTo(temp.store.ocrFile(made[1], p[1]).absolutePath)
    }

    @Test
    fun a_split_that_fails_part_way_leaves_the_draft_as_it_was() = runTest {
        val (draft, p) = draftWith(4)

        // The second part cannot be titled, so the first part has been made and its page moved when the split fails.
        val result = persistence.finishSessionSplit(
            draft, listOf(p[1]),
            listOf(SplitGroup(listOf(p[0]), null, null), SplitGroup(listOf(p[2], p[3]), null, null)),
        ) { i, _ -> if (i == 2) error("the second part cannot be titled") else "Part $i" }

        assertThat(result.isSuccess).isFalse()
        // The page is back in the draft at its place, the separator is back too, and the made document is gone.
        assertThat(repository.pages(draft).map { it.id }).containsExactly(p[0], p[1], p[2], p[3]).inOrder()
        assertThat(repository.isDraft(draft)).isTrue()
        assertThat(repository.allDocumentIds()).containsExactly(draft)
    }

    @Test
    fun a_stack_of_nothing_but_separators_makes_no_document() = runTest {
        val (draft, p) = draftWith(2)

        val made = persistence.finishSessionSplit(draft, p, emptyList()) { i, _ -> "Part $i" }.getOrNull()!!

        assertThat(made).isEmpty()
        assertThat(repository.document(draft)).isNull()
    }

    @Test
    fun pages_the_session_did_not_take_stay_in_the_draft_which_is_finished_with_them() = runTest {
        val (draft, p) = draftWith(3)

        val made = persistence.finishSessionSplit(
            draft, listOf(p[1]), listOf(SplitGroup(listOf(p[2]), null, null)),
        ) { i, _ -> "Part $i" }.getOrNull()!!

        // p[0] was never given to a group: it belongs to the draft, which keeps it and is no longer a draft.
        assertThat(made.first()).isEqualTo(draft)
        assertThat(repository.pages(draft).map { it.id }).containsExactly(p[0])
        assertThat(db.documents.byId(draft.value)!!.isDraft).isFalse()
    }
}
