// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * What the Recent searches row holds once the stored searches are read (Milestone R, N2). A search recorded before the store was read
 * stays in front; a stored one that repeats it, in any case, is dropped; the row keeps [RecentSearches.LIMIT].
 */
class RecentSearchesMergeTest {
    @Test
    fun `what was recorded before the store was read stays in front of the stored searches`() {
        val merged = RecentSearches.mergeStored(listOf("passport"), listOf("invoice", "tenancy"))

        assertThat(merged).containsExactly("passport", "invoice", "tenancy").inOrder()
    }

    @Test
    fun `a stored search that repeats a recorded one, in any case, is listed once`() {
        val merged = RecentSearches.mergeStored(listOf("Invoice"), listOf("invoice", "tenancy"))

        assertThat(merged).containsExactly("Invoice", "tenancy").inOrder()
    }

    @Test
    fun `the row keeps no more than its limit`() {
        val stored = (1..10).map { "query $it" }

        assertThat(RecentSearches.mergeStored(emptyList(), stored)).hasSize(RecentSearches.LIMIT)
    }
}
