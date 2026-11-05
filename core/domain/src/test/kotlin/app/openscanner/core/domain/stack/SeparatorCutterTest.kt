// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.document.PageOperations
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

/** Cutting a saved document at its separator sheets, and putting it back (M1 1.16-04). */
class SeparatorCutterTest {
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
    private val cutter by lazy { SeparatorCutter(repository, PageMoves(repository), PageOperations(repository)) }

    private suspend fun stack(count: Int): Pair<DocumentId, List<PageId>> {
        val document = repository.create(title = "Post", isDraft = false)
        val ids = (0 until count).map { index ->
            val id = Ids.page()
            val original = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(index.toByte()))
            }
            repository.addPage(
                document.id, original.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10,
            )
            id
        }
        return document.id to ids
    }

    @Test
    fun a_stack_is_cut_at_its_separators_and_one_undo_puts_it_back_as_it_was() = runTest {
        // a1 a2 | SEP(ASN 42) | b1 | SEP | c1
        val (doc, ids) = stack(6)
        val separator = PageReading(separator = true)
        val readings = listOf(
            ids[0] to PageReading(),
            ids[1] to PageReading(),
            ids[2] to separator.copy(asn = 42),
            ids[3] to PageReading(),
            ids[4] to separator,
            ids[5] to PageReading(),
        )

        val cut = cutter.cut(doc, readings, "%1\$s (%2\$d/%3\$d)").getOrNull()!!

        assertThat(cut.documents).hasSize(3)
        assertThat(cut.documents.first()).isEqualTo(doc)
        assertThat(repository.pages(doc).map { it.id }).containsExactly(ids[0], ids[1]).inOrder()
        assertThat(repository.pages(cut.documents[1]).map { it.id }).containsExactly(ids[3])
        assertThat(repository.pages(cut.documents[2]).map { it.id }).containsExactly(ids[5])
        assertThat(repository.document(doc)!!.title).isEqualTo("Post (1/3)")
        assertThat(repository.document(cut.documents[1])!!.asn).isEqualTo(42L)

        // The undo reports whether every step was put back (A8b-026).
        assertThat(cut.undo!!.invoke().isSuccess).isTrue()

        assertThat(repository.pages(doc).map { it.id }).isEqualTo(ids)
        assertThat(repository.document(doc)!!.title).isEqualTo("Post")
        assertThat(repository.document(cut.documents[1])).isNull()
        assertThat(repository.document(cut.documents[2])).isNull()
    }

    @Test
    fun a_cut_that_leaves_one_part_removes_the_sheet_and_keeps_the_title() = runTest {
        // SEP | a1 a2: one part, so the title is not numbered as "(1/1)".
        val (doc, ids) = stack(3)
        val readings = listOf(
            ids[0] to PageReading(separator = true),
            ids[1] to PageReading(),
            ids[2] to PageReading(),
        )

        val cut = cutter.cut(doc, readings, "%1\$s (%2\$d/%3\$d)").getOrNull()!!

        assertThat(cut.documents).containsExactly(doc)
        assertThat(repository.pages(doc).map { it.id }).containsExactly(ids[1], ids[2]).inOrder()
        assertThat(repository.document(doc)!!.title).isEqualTo("Post")
    }

    @Test
    fun a_document_with_no_separator_is_left_alone() = runTest {
        val (doc, ids) = stack(2)

        val cut = cutter.cut(doc, ids.map { it to PageReading() }, "%1\$s (%2\$d/%3\$d)").getOrNull()!!

        assertThat(cut.documents).isEmpty()
        assertThat(repository.pages(doc).map { it.id }).isEqualTo(ids)
    }
}
