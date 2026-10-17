// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.tag

import app.openscanner.core.common.OsError
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.TagId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.seed
import app.openscanner.core.testing.tag
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** M2 2.1, FR-LIB-002 and FR-LIB-004: tags, their names, and the undo of adding and removing them. */
class TagRepositoryTest {
    private val store = FakeDocumentStore()
    private val repository = TagRepository(store.tags, TestDispatchers(eager = true), now = { 100L })

    private fun did(value: String) = DocumentId(value)
    private fun tid(value: String) = TagId(value)

    @Test
    fun creating_a_name_that_exists_returns_that_tag_whatever_its_case() = runTest {
        val first = repository.create("Tax").getOrNull()!!

        val again = repository.create("tAX").getOrNull()!!

        assertThat(again.id).isEqualTo(first.id)
        assertThat(repository.observeAll().first()).hasSize(1)
    }

    @Test
    fun a_blank_tag_name_is_refused() = runTest {
        assertThat(repository.create("  ").errorOrNull()).isEqualTo(OsError.Failed("error_tag_name_empty"))
    }

    @Test
    fun renaming_onto_another_tags_name_is_refused_and_keeping_the_own_name_is_fine() = runTest {
        store.seed(tags = listOf(tag("t1", "Tax"), tag("t2", "Home")))

        assertThat(repository.rename(tid("t1"), "home").errorOrNull()).isEqualTo(OsError.Failed("error_tag_exists"))
        assertThat(repository.rename(tid("t1"), "Tax").isSuccess).isTrue()
        assertThat(repository.rename(tid("t1"), "Receipts").isSuccess).isTrue()
    }

    @Test
    fun tagging_documents_adds_the_pairs_and_undo_removes_only_those() = runTest {
        store.seed(
            documents = listOf(doc("a"), doc("b")),
            tags = listOf(tag("t1", "Tax"), tag("t2", "Home")),
        )
        // "a" already carries Tax before the bulk action: undo must leave that pair alone.
        repository.assign(listOf(did("a")), listOf(tid("t1")))

        val change = repository.assign(listOf(did("a"), did("b")), listOf(tid("t1"), tid("t2"))).getOrNull()!!

        assertThat(change.documentCount).isEqualTo(2)
        assertThat(repository.countsOf(listOf(did("a"), did("b")))).containsExactly(tid("t1"), 2, tid("t2"), 2)

        assertThat(repository.undo(change).isSuccess).isTrue()

        assertThat(repository.countsOf(listOf(did("a"), did("b")))).containsExactly(tid("t1"), 1)
    }

    @Test
    fun a_pair_already_present_is_not_recorded_as_added() = runTest {
        store.seed(documents = listOf(doc("a")), tags = listOf(tag("t1", "Tax")))
        repository.assign(listOf(did("a")), listOf(tid("t1")))

        val change = repository.assign(listOf(did("a")), listOf(tid("t1"))).getOrNull()!!

        assertThat(change.documentCount).isEqualTo(0)
    }

    @Test
    fun untagging_then_undo_puts_back_exactly_the_links_that_were_removed() = runTest {
        store.seed(
            documents = listOf(doc("a"), doc("b")),
            tags = listOf(tag("t1", "Tax"), tag("t2", "Home")),
        )
        repository.assign(listOf(did("a"), did("b")), listOf(tid("t1"), tid("t2")))

        val change = repository.unassign(listOf(did("a"), did("b")), listOf(tid("t1"))).getOrNull()!!
        assertThat(repository.countsOf(listOf(did("a"), did("b")))).containsExactly(tid("t2"), 2)

        repository.undo(change)

        assertThat(repository.countsOf(listOf(did("a"), did("b")))).containsExactly(tid("t1"), 2, tid("t2"), 2)
    }

    @Test
    fun deleting_a_tag_removes_its_links_and_restoring_it_brings_them_back() = runTest {
        store.seed(documents = listOf(doc("a")), tags = listOf(tag("t1", "Tax")))
        repository.assign(listOf(did("a")), listOf(tid("t1")))

        val removal = repository.remove(tid("t1")).getOrNull()!!
        assertThat(repository.countsOf(listOf(did("a")))).isEmpty()
        assertThat(removal.name).isEqualTo("Tax")

        assertThat(repository.restoreRemoved(removal).isSuccess).isTrue()
        assertThat(repository.countsOf(listOf(did("a")))).containsExactly(tid("t1"), 1)
    }

    @Test
    fun the_tags_of_one_document_come_back_by_name() = runTest {
        store.seed(
            documents = listOf(doc("a"), doc("b")),
            tags = listOf(tag("t1", "zeta"), tag("t2", "Alpha")),
        )
        repository.assign(listOf(did("a")), listOf(tid("t1"), tid("t2")))
        repository.assign(listOf(did("b")), listOf(tid("t1")))

        val mine = repository.observeOf(did("a")).first()

        assertThat(mine.map { it.name }).containsExactly("Alpha", "zeta").inOrder()
    }

    @Test
    fun the_tag_list_counts_only_live_documents() = runTest {
        store.seed(
            documents = listOf(doc("a"), doc("b", trashedAt = 2L), doc("c", isDraft = true)),
            tags = listOf(tag("t1", "Tax")),
        )
        repository.assign(listOf(did("a"), did("b"), did("c")), listOf(tid("t1")))

        val all = repository.observeAll().first()

        assertThat(all.single().documentCount).isEqualTo(1)
    }

    @Test
    fun nothing_is_written_for_an_empty_selection_or_an_empty_tag_list() = runTest {
        val change = repository.assign(emptyList(), listOf(tid("t1"))).getOrNull()!!

        assertThat(change.documentCount).isEqualTo(0)
        assertThat(repository.countsOf(emptyList())).isEmpty()
    }
}
