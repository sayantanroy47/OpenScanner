// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** The "See also" list keeps only documents that are still in the library (R09a-011). */
class AppContainerLiveDocumentsTest {
    @Test
    fun a_trashed_or_purged_hit_is_not_offered_as_related() {
        val live = setOf("keep-1", "keep-2")
        val hits = listOf("keep-1", "trashed-1", "purged-1", "keep-2")

        val related = runBlocking { liveDocumentIds(hits) { id -> id.value in live } }

        assertThat(related).containsExactly(DocumentId("keep-1"), DocumentId("keep-2")).inOrder()
    }

    @Test
    fun a_document_with_several_matching_pages_is_listed_once() {
        val related = runBlocking { liveDocumentIds(listOf("a", "b", "a")) { true } }

        assertThat(related).containsExactly(DocumentId("a"), DocumentId("b")).inOrder()
    }
}
