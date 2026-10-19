// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.testing.FakeSemanticDao
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SmartFoldersTest {
    private val dao = FakeSemanticDao()
    private var ids = 0

    private fun folders(clock: () -> Long = { 100L }) = SmartFolders(
        dao = dao,
        dispatchers = TestDispatchers(eager = true),
        now = clock,
        newId = { "f${++ids}" },
    )

    @Test
    fun `a saved folder keeps its name and its query, trimmed`() = runTest {
        val saved = folders().save("  Receipts over 50  ", "  receipts over 50 ").getOrNull()!!

        assertThat(saved.name).isEqualTo("Receipts over 50")
        assertThat(saved.query).isEqualTo("receipts over 50")
        assertThat(saved.id).isEqualTo("f1")
        assertThat(saved.createdAt).isEqualTo(100L)
    }

    @Test
    fun `observing lists the folders oldest first, and a new one appears at the end`() = runTest {
        val store = folders()
        store.save("First", "invoices")
        store.save("Second", "passports")

        val listed = store.observe().first()

        assertThat(listed.map { it.name }).containsExactly("First", "Second").inOrder()
    }

    @Test
    fun `a blank name is refused and nothing is saved`() = runTest {
        val result = folders().save("   ", "invoices")

        assertThat(result.isSuccess).isFalse()
        assertThat(result.errorOrNull()?.messageKey).isEqualTo(SmartFolders.ERROR_INVALID)
        assertThat(dao.savedRows).isEmpty()
    }

    @Test
    fun `a name longer than the limit is refused`() = runTest {
        val result = folders().save("x".repeat(SmartFolders.MAX_NAME + 1), "invoices")

        assertThat(result.isSuccess).isFalse()
        assertThat(dao.savedRows).isEmpty()
    }

    @Test
    fun `a name exactly at the limit is accepted`() = runTest {
        assertThat(folders().save("x".repeat(SmartFolders.MAX_NAME), "invoices").isSuccess).isTrue()
    }

    @Test
    fun `a blank query is refused, because it would match everything`() = runTest {
        val result = folders().save("Everything", "  ")

        assertThat(result.isSuccess).isFalse()
        assertThat(dao.savedRows).isEmpty()
    }

    @Test
    fun `renaming changes only the name`() = runTest {
        val store = folders()
        val saved = store.save("Old", "invoices").getOrNull()!!

        val renamed = store.rename(saved.id, "  New name ")

        assertThat(renamed.isSuccess).isTrue()
        val row = dao.savedRows.single()
        assertThat(row.name).isEqualTo("New name")
        assertThat(row.queryText).isEqualTo("invoices")
    }

    @Test
    fun `renaming to a blank name is refused and the name is kept`() = runTest {
        val store = folders()
        val saved = store.save("Keep", "invoices").getOrNull()!!

        val renamed = store.rename(saved.id, " ")

        assertThat(renamed.isSuccess).isFalse()
        assertThat(dao.savedRows.single().name).isEqualTo("Keep")
    }

    @Test
    fun `deleting removes the folder, and only the folder`() = runTest {
        val store = folders()
        val saved = store.save("Gone", "invoices").getOrNull()!!
        dao.addPage("p1", "d1", "An invoice.")

        assertThat(store.delete(saved.id).isSuccess).isTrue()

        assertThat(dao.savedRows).isEmpty()
        assertThat(dao.pageText).containsKey("p1")
    }

    @Test
    fun `a folder is only its query, so two folders may hold the same words`() = runTest {
        val store = folders()
        store.save("A", "invoices")
        store.save("B", "invoices")

        assertThat(dao.savedRows.map { it.queryText }).containsExactly("invoices", "invoices").inOrder()
    }
}
