// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.database.ScanHitRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.SearchHitRow
import app.openscanner.core.database.UnindexedRow
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The one- and two-character path (the scan) with punctuation in the query. The scan matches its text literally, so a query
 * typed with a full stop or a comma must be given the words it is read as, or "CV." finds nothing on a page that says "CV".
 */
class SearchProviderShortQueryTest {
    private val dao = ScanOnlyDao()
    private val provider = SearchProvider(dao, TestDispatchers(eager = true))

    @Test
    fun `a short query typed with a full stop finds the page its word is on`() = runTest {
        dao.pages += ScanOnlyDao.Page("p1", "d1", "Bank statement", "CV Bank statement for March")

        val hits = provider.search("CV.").getOrThrow()

        assertThat(dao.scannedFor).isEqualTo("CV")
        assertThat(hits.map { it.pageId }).containsExactly("p1")
        assertThat(hits.single().snippet).isEqualTo("CV Bank statement for March")
        assertThat(hits.single().highlights).containsExactly(0..1)
    }

    @Test
    fun `a short query typed with a comma is searched as its word`() = runTest {
        dao.pages += ScanOnlyDao.Page("p2", "d2", "Letter", "Dear Mr Smith, thank you")

        val hits = provider.search("Mr,").getOrThrow()

        assertThat(dao.scannedFor).isEqualTo("Mr")
        assertThat(hits.map { it.pageId }).containsExactly("p2")
    }

    @Test
    fun `a short query without punctuation is searched as typed`() = runTest {
        dao.pages += ScanOnlyDao.Page("p3", "d3", "Notes", "a note about the boiler")

        provider.search("ab").getOrThrow()

        assertThat(dao.scannedFor).isEqualTo("ab")
    }

    @Test
    fun `two short words find a page that holds both, in any order, and mark each`() = runTest {
        dao.pages += ScanOnlyDao.Page("p4", "d4", "Team", "Li, Jo and Ng")
        dao.pages += ScanOnlyDao.Page("p5", "d5", "Team", "Jo only here")

        val hits = provider.search("Jo Li").getOrThrow()

        assertThat(hits.map { it.pageId }).containsExactly("p4")
        assertThat(hits.single().snippet).isEqualTo("Li, Jo and Ng")
        assertThat(hits.single().highlights).containsExactly(0..1, 4..5).inOrder()
    }

    /**
     * Answers only the scan, by literal containment in the page text or title, as the real query does. Every other read is empty:
     * these tests are about which words the scan is given.
     */
    private class ScanOnlyDao : SearchDao {
        data class Page(val pageId: String, val documentId: String, val title: String, val text: String)

        val pages = mutableListOf<Page>()
        var scannedFor: String? = null

        // The spelled queries behind SearchDao's two defaults (R14c-001); this fake answers the defaults itself.
        override suspend fun searchSubstringSpelled(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
            v1: String,
            v2: String,
            v3: String,
            v4: String,
        ): List<ScanHitRow> = searchSubstring(match, v1, limit, filtered, docIds)

        override suspend fun scanShortSpelled(
            v1: String,
            v2: String,
            v3: String,
            v4: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = scanShort(v1, scanned, limit, filtered, docIds)

        override suspend fun scanShort(query: String, scanned: Int, limit: Int, filtered: Boolean, docIds: List<String>): List<ScanHitRow> {
            scannedFor = query
            return pages
                .filter { it.text.contains(query, ignoreCase = true) || it.title.contains(query, ignoreCase = true) }
                .take(limit)
                .map { ScanHitRow(it.pageId, it.documentId, it.title, it.text, titleMatched = false, updatedAt = 0L) }
        }

        override suspend fun addPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long) = Unit

        override suspend fun retitle(documentId: String, title: String) = Unit

        override suspend fun unindexPage(pageId: String) = Unit

        override suspend fun unindexDocument(documentId: String) = Unit

        override suspend fun searchWords(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<SearchHitRow> = emptyList()

        override suspend fun searchSubstring(
            match: String,
            needle: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = emptyList()

        override suspend fun indexedPageCount(): Int = pages.size

        override suspend fun indexedDocumentCount(): Int = pages.map { it.documentId }.toSet().size

        override suspend fun clear() = Unit

        override suspend fun indexedTextOf(pageId: String): String? = pages.firstOrNull { it.pageId == pageId }?.text

        override suspend fun hasPage(pageId: String): Int = pages.count { it.pageId == pageId }

        override suspend fun unindexed(after: String, limit: Int): List<UnindexedRow> = emptyList()

        override suspend fun rebuildWords() = Unit

        override suspend fun rebuildSubstrings() = Unit
    }
}
