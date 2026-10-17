// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.storage

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.StorageBreakdown
import org.junit.Assert.assertEquals
import org.junit.Test

/** The storage manager's list of the largest documents: the order, the cut, and what is left out (FR-LIB-013). */
class RankLargestTest {
    private fun usage(id: String, title: String, bytes: Long) = DocumentUsage(
        id = DocumentId(id),
        title = title,
        breakdown = StorageBreakdown(originalBytes = bytes),
    )

    @Test
    fun theLargestDocumentComesFirst() {
        val ranked = rankLargest(listOf(usage("a", "Small", 10), usage("b", "Big", 300), usage("c", "Mid", 50)), limit = 10)
        assertEquals(listOf("b", "c", "a"), ranked.map { it.id.value })
    }

    @Test
    fun theListIsCutToTheLimit() {
        val all = (1..5).map { usage("d$it", "Doc $it", it.toLong()) }
        assertEquals(listOf("d5", "d4"), rankLargest(all, limit = 2).map { it.id.value })
    }

    @Test
    fun aDocumentWithNoBytesIsLeftOut() {
        val ranked = rankLargest(listOf(usage("empty", "Empty", 0), usage("full", "Full", 1)), limit = 10)
        assertEquals(listOf("full"), ranked.map { it.id.value })
    }

    @Test
    fun equalSizesKeepTheirTitleOrderSoTheListDoesNotShuffle() {
        val ranked = rankLargest(listOf(usage("z", "Zebra", 5), usage("a", "Apple", 5)), limit = 10)
        assertEquals(listOf("Apple", "Zebra"), ranked.map { it.title })
    }

    @Test
    fun aZeroLimitListsNothingAndANegativeOneDoesNotFail() {
        val all = listOf(usage("a", "A", 1))
        assertEquals(emptyList<DocumentUsage>(), rankLargest(all, limit = 0))
        assertEquals(emptyList<DocumentUsage>(), rankLargest(all, limit = -3))
    }

    @Test
    fun aUsageTotalIsEveryKindAddedTogether() {
        val usage = DocumentUsage(
            id = DocumentId("m"),
            title = "Mixed",
            breakdown = StorageBreakdown(originalBytes = 4, cacheBytes = 3, audioBytes = 2),
        )
        assertEquals(9L, usage.total)
    }
}
