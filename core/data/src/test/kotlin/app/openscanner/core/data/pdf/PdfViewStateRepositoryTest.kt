// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import app.openscanner.core.database.PdfViewStateDao
import app.openscanner.core.database.PdfViewStateEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfViewMode
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PdfViewStateRepositoryTest {
    /** An in-memory stand-in for the table: one row per document, as the primary key makes it. */
    private class FakeViewStateDao : PdfViewStateDao {
        val rows = MutableStateFlow<Map<String, PdfViewStateEntity>>(emptyMap())

        override fun observe(documentId: String): Flow<PdfViewStateEntity?> = rows.map { it[documentId] }

        override suspend fun get(documentId: String): PdfViewStateEntity? = rows.value[documentId]

        override suspend fun upsert(row: PdfViewStateEntity) {
            rows.value = rows.value + (row.documentId to row)
        }
    }

    private val dao = FakeViewStateDao()
    private val repository = PdfViewStateRepository(dao, TestDispatchers(eager = true), now = { 42L })
    private val id = DocumentId("doc-1")

    @Test
    fun a_document_never_shown_reads_as_the_default_mode() = runTest {
        assertThat(repository.viewMode(id)).isEqualTo(PdfViewMode.CONTINUOUS)
        assertThat(PdfViewMode.DEFAULT).isEqualTo(PdfViewMode.CONTINUOUS)
    }

    @Test
    fun the_mode_set_is_the_mode_read_back_for_that_document_only() = runTest {
        repository.setViewMode(id, PdfViewMode.SPREAD)

        assertThat(repository.viewMode(id)).isEqualTo(PdfViewMode.SPREAD)
        assertThat(repository.viewMode(DocumentId("other"))).isEqualTo(PdfViewMode.CONTINUOUS)
    }

    @Test
    fun setting_a_mode_again_replaces_it_and_stamps_the_time() = runTest {
        repository.setViewMode(id, PdfViewMode.SPREAD)
        repository.setViewMode(id, PdfViewMode.SINGLE_PAGE)

        assertThat(repository.viewMode(id)).isEqualTo(PdfViewMode.SINGLE_PAGE)
        assertThat(dao.rows.value.getValue(id.value).updatedAt).isEqualTo(42L)
    }

    @Test
    fun a_mode_name_this_build_does_not_know_reads_as_the_default() = runTest {
        dao.upsert(PdfViewStateEntity(documentId = id.value, viewMode = "FUTURE_MODE", updatedAt = 1))

        assertThat(repository.viewMode(id)).isEqualTo(PdfViewMode.CONTINUOUS)
    }

    @Test
    fun observing_a_document_gives_its_mode_and_the_default_when_there_is_no_row() = runTest {
        assertThat(repository.observeViewMode(id).first()).isEqualTo(PdfViewMode.CONTINUOUS)
        dao.upsert(PdfViewStateEntity(documentId = id.value, viewMode = "SPREAD", updatedAt = 1))
        assertThat(repository.observeViewMode(id).first()).isEqualTo(PdfViewMode.SPREAD)
    }
}
