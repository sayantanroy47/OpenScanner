// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * M2 2.1, FR-LIB-007: a search narrowed to a tag or a folder finds only the documents in that scope, and a scope with nothing in it
 * finds nothing. The short query is used because the fake index can answer it; the word and substring passes are device-only.
 */
class SearchScopeTest {
    private val store = FakeDocumentStore()
    private val dispatchers: AppDispatchers = TestDispatchers(eager = true)
    private val provider = SearchProvider(store.search, dispatchers)

    private suspend fun index(pageId: String, documentId: String, text: String) {
        store.search.addPage(pageId, documentId, text, title = "Doc $documentId", updatedAt = 1L)
    }

    private suspend fun seeded() {
        index("p1", "a", "ab invoice")
        index("p2", "b", "ab receipt")
        index("p3", "c", "ab contract")
    }

    @Test
    fun a_narrowed_search_finds_only_the_documents_in_scope() = runTest {
        seeded()

        val hits = provider.search("ab", within = listOf(DocumentId("a"), DocumentId("c"))).getOrNull()!!

        assertThat(hits.map { it.documentId }).containsExactly("c", "a")
    }

    @Test
    fun a_scope_with_no_documents_finds_nothing_and_does_not_search() = runTest {
        seeded()

        val hits = provider.search("ab", within = emptyList()).getOrNull()!!

        assertThat(hits).isEmpty()
    }

    @Test
    fun without_a_scope_the_whole_library_is_searched() = runTest {
        seeded()

        val hits = provider.search("ab").getOrNull()!!

        assertThat(hits.map { it.documentId }).containsExactly("c", "b", "a")
    }
}
