// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertFailsWith

/** The failure switches of [FakeDocumentStore]: a write told to fail throws and leaves its row alone, and clearing the switch lets it through. */
class FakeDocumentStoreFailureTest {
    @Test
    fun `a trash write told to fail throws and leaves the document in the library`() = runTest {
        val store = FakeDocumentStore().seedDocument(doc("d1"))
        store.failOn(FakeDocumentStore.FakeWrite.SET_TRASHED)

        assertFailsWith<IllegalStateException> { store.documents.setTrashed("d1", 5L, 6L) }

        assertThat(store.documentRow("d1")?.trashedAt).isNull()
    }

    @Test
    fun `a draft write told to fail throws and keeps the draft flag`() = runTest {
        val store = FakeDocumentStore().seedDocument(doc("d1", isDraft = true))
        store.failOn(FakeDocumentStore.FakeWrite.SET_DRAFT)

        assertFailsWith<IllegalStateException> { store.documents.setDraft("d1", false, 6L) }

        assertThat(store.documentRow("d1")?.isDraft).isTrue()
    }

    @Test
    fun `a document delete told to fail leaves the document in place`() = runTest {
        val store = FakeDocumentStore().seedDocument(doc("d1"))
        store.failOn(FakeDocumentStore.FakeWrite.DELETE_DOCUMENT)

        assertFailsWith<IllegalStateException> { store.documents.delete("d1") }

        assertThat(store.documentRow("d1")).isNotNull()
    }

    @Test
    fun `failures touch only the writes named, and clearFailures lets them through again`() = runTest {
        val store = FakeDocumentStore().seedDocument(doc("d1"))
        store.failOn(FakeDocumentStore.FakeWrite.SET_DRAFT)

        store.documents.setTrashed("d1", 5L, 6L)
        assertThat(store.documentRow("d1")?.trashedAt).isEqualTo(5L)

        store.clearFailures()
        store.documents.setDraft("d1", true, 7L)
        assertThat(store.documentRow("d1")?.isDraft).isTrue()
    }
}
