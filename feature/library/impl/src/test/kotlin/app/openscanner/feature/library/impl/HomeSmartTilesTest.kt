// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.domain.search.SearchSource
import app.openscanner.core.domain.search.SmartFolder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The counts a smart folder's Home tile shows, and which queries are run to make them (M6 6.4, FR-UX-013). */
class HomeSmartTilesTest {
    private fun folder(id: String, query: String) = SmartFolder(id = id, name = id, query = query, createdAt = 1L)

    @Test
    fun eachSmartFolderGetsTheCountItsOwnQueryFinds() {
        val counts = runBlocking {
            smartCounts(listOf(folder("f1", "invoices"), folder("f2", "receipts over 50"))) { query ->
                when (query) {
                    "invoices" -> 4
                    "receipts over 50" -> 2
                    else -> 0
                }
            }
        }
        assertEquals(mapOf("f1" to 4, "f2" to 2), counts)
    }

    @Test
    fun noSmartFoldersMeansNoCounts() {
        val counts = runBlocking { smartCounts(emptyList()) { 1 } }
        assertEquals(emptyMap<String, Int>(), counts)
    }

    @Test
    fun aFolderWithNoHitsShowsZeroNotNothing() {
        val counts = runBlocking { smartCounts(listOf(folder("f1", "passports"))) { 0 } }
        assertEquals(0, counts["f1"])
    }

    @Test
    fun aTileCountsDocumentsNotTheirPages() {
        fun hit(page: String, document: String) = SearchHit(
            pageId = page,
            documentId = document,
            title = "IKEA",
            snippet = "",
            rank = 0.0,
            matchedInTitle = false,
            source = SearchSource.WORD,
        )
        // Three matching pages of one receipt and one page of another are two documents, as the folder lists them.
        assertEquals(2, documentCount(listOf(hit("p1", "d1"), hit("p2", "d1"), hit("p3", "d1"), hit("p4", "d2"))))
        assertEquals(0, documentCount(emptyList()))
    }

    @Test
    fun theQueryRunForEachFolderIsTheFoldersOwn() {
        val asked = mutableListOf<String>()
        runBlocking {
            smartCounts(listOf(folder("a", "one"), folder("b", "two"))) { query ->
                asked += query
                1
            }
        }
        assertEquals(listOf("one", "two"), asked)
    }
}
