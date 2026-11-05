// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.domain.search.SearchSource
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ResultGroupsTest {
    private fun hit(page: String, document: String, title: String = "Title $document") = SearchHit(
        pageId = page,
        documentId = document,
        title = title,
        snippet = "",
        rank = 0.0,
        matchedInTitle = false,
        source = SearchSource.WORD,
    )

    @Test
    fun `the pages of one document form one group, and the groups come in the order their best pages rank`() {
        val hits = listOf(hit("a1", "A"), hit("b1", "B"), hit("a2", "A"), hit("c1", "C"), hit("b2", "B"))

        val groups = groupByDocument(hits)

        assertThat(groups.map { it.documentId }).containsExactly("A", "B", "C").inOrder()
        assertThat(groups.map { group -> group.hits.map { it.pageId } }).containsExactly(
            listOf("a1", "a2"),
            listOf("b1", "b2"),
            listOf("c1"),
        ).inOrder()
    }

    @Test
    fun `a group takes its title from its pages`() {
        val groups = groupByDocument(listOf(hit("a1", "A", "Lease"), hit("a2", "A", "Lease")))

        assertThat(groups.single().title).isEqualTo("Lease")
        assertThat(groups.single().hits).hasSize(2)
    }

    @Test
    fun `no hits give no groups`() {
        assertThat(groupByDocument(emptyList())).isEmpty()
    }
}
