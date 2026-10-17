// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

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
