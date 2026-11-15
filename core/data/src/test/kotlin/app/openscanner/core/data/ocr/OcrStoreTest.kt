// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.ocr

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The index is written whenever a page has text, and kept in step with the documents (M1 1.8-05, 1.8-08). */
class OcrStoreTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val db = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(db.documents, db.pages, db.versions, temp.store, dispatchers, search = db.search)
    }
    private val store by lazy { OcrStore(db.ocrResults, db.search, db.pages, db.documents, dispatchers) }

    private suspend fun page(title: String = "Invoice"): Pair<String, String> {
        val doc = repository.create(title = title, isDraft = false)
        val id = Ids.page()
        val original = temp.store.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
        return doc.id.value to id.value
    }

    private suspend fun save(pageId: String, text: String) = store.save(
        pageId = pageId,
        engine = "e",
        engineVersion = "1",
        languageTag = "en",
        resultPath = "/x/ocr.json",
        meanConfidence = 0.9f,
        userEdited = false,
        text = text,
    )

    /**
     * The index is written before the OCR row (R14b). A save whose indexing fails must leave no row, so the page is read again; a row with
     * no words would stop the backfill from ever reading it.
     */
    @Test
    fun a_failed_index_leaves_no_ocr_row_so_the_page_is_read_again() = runTest {
        val (_, pageId) = page("Invoice")
        val failing = OcrStore(
            db.ocrResults,
            db.search,
            db.pages,
            db.documents,
            dispatchers,
            onIndexed = { _, _, _ -> throw java.io.IOException("no space left on device") },
        )

        val result = failing.save(
            pageId = pageId,
            engine = "e",
            engineVersion = "1",
            languageTag = "en",
            resultPath = "/x/ocr.json",
            meanConfidence = 0.9f,
            userEdited = false,
            text = "total due 40 euro",
        )

        assertThat(result.isSuccess).isFalse()
        assertThat(db.ocrResults.forPage(pageId)).isNull()
    }

    @Test
    fun saving_the_text_of_a_page_records_it_and_indexes_it_with_the_title_of_its_document() = runTest {
        val (documentId, pageId) = page("Invoice")

        assertThat(save(pageId, "total due 40 euro").isSuccess).isTrue()

        assertThat(db.indexedRows).containsExactly(listOf(pageId, documentId, "total due 40 euro", "Invoice"))
        assertThat(db.ocrResults.forPage(pageId)?.lang).isEqualTo("en")
    }

    @Test
    fun saving_again_leaves_exactly_one_row_for_the_page() = runTest {
        val (_, pageId) = page()
        save(pageId, "first reading")
        save(pageId, "corrected reading")

        assertThat(db.indexedRows.map { it[2] }).containsExactly("corrected reading")
    }

    @Test
    fun a_page_with_no_text_keeps_only_its_title_in_the_index() = runTest {
        val (_, pageId) = page("Invoice")
        save(pageId, "something")
        save(pageId, "   ")

        // Still findable by its document's title (the search field promises titles and page text), but the old text is gone.
        val row = db.indexedRows.single()
        assertThat(row[2].isBlank()).isTrue()
        assertThat(row[3]).isEqualTo("Invoice")
    }

    @Test
    fun renaming_the_document_retitles_its_indexed_pages() = runTest {
        val (documentId, pageId) = page("Invoice")
        save(pageId, "total")

        repository.rename(DocumentId(documentId), "Tax 2026")

        assertThat(db.indexedRows.single()[3]).isEqualTo("Tax 2026")
    }

    @Test
    fun deleting_a_page_or_a_document_takes_its_text_out_of_the_index() = runTest {
        val (_, pageId) = page()
        save(pageId, "gone soon")
        repository.deletePage(PageId(pageId))
        assertThat(db.indexedRows).isEmpty()

        val (secondDocument, secondPage) = page()
        save(secondPage, "also gone")
        repository.purge(DocumentId(secondDocument))
        assertThat(db.indexedRows).isEmpty()
    }

    @Test
    fun a_page_that_was_deleted_while_being_read_is_a_quiet_success() = runTest {
        val result = save("p-gone", "text")

        assertThat(result.isSuccess).isTrue()
        assertThat(db.indexedRows).isEmpty()
    }
}
