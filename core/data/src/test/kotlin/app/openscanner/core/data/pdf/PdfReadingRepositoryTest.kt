// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.pdf

import app.openscanner.core.database.PdfReadingStateDao
import app.openscanner.core.database.PdfReadingStateEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PdfReadingPosition
import app.openscanner.core.model.PdfReadingTheme
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test

class PdfReadingRepositoryTest {
    /** One row per document, as the primary key makes it. */
    private class FakeReadingDao : PdfReadingStateDao {
        val rows = MutableStateFlow<Map<String, PdfReadingStateEntity>>(emptyMap())
        var upserts = 0

        override suspend fun get(documentId: String): PdfReadingStateEntity? = rows.value[documentId]

        override suspend fun upsert(row: PdfReadingStateEntity) {
            upserts++
            rows.value = rows.value + (row.documentId to row)
        }
    }

    private val dao = FakeReadingDao()
    private var clock = 10L
    private val repository = PdfReadingRepository(dao, TestDispatchers(eager = true), now = { clock })
    private val id = DocumentId("doc-1")

    @Test
    fun a_document_never_read_starts_at_the_top_in_paper_and_awake_off() = runTest {
        val state = repository.state(id)
        assertThat(state).isEqualTo(PdfReadingState.DEFAULT)
        assertThat(state.position).isEqualTo(PdfReadingPosition.START)
        assertThat(state.theme).isEqualTo(PdfReadingTheme.PAPER)
        assertThat(state.keepAwake).isFalse()
    }

    @Test
    fun a_saved_place_is_read_back_with_its_page_fraction_and_zoom() = runTest {
        repository.savePosition(id, PdfReadingPosition(page = 4, pageFraction = 0.25f, zoom = 1.5f))
        assertThat(repository.state(id).position).isEqualTo(PdfReadingPosition(4, 0.25f, 1.5f))
    }

    @Test
    fun saving_a_place_keeps_the_theme_and_the_keep_awake_switch() = runTest {
        repository.setTheme(id, PdfReadingTheme.NIGHT)
        repository.setKeepAwake(id, true)
        repository.savePosition(id, PdfReadingPosition(page = 2))

        val state = repository.state(id)
        assertThat(state.theme).isEqualTo(PdfReadingTheme.NIGHT)
        assertThat(state.keepAwake).isTrue()
        assertThat(state.position.page).isEqualTo(2)
    }

    @Test
    fun changing_the_theme_keeps_the_place_it_was_read_at() = runTest {
        repository.savePosition(id, PdfReadingPosition(page = 7, pageFraction = 0.5f, zoom = 2f))
        repository.setTheme(id, PdfReadingTheme.SEPIA)

        assertThat(repository.state(id).position).isEqualTo(PdfReadingPosition(7, 0.5f, 2f))
        assertThat(repository.state(id).theme).isEqualTo(PdfReadingTheme.SEPIA)
    }

    @Test
    fun each_write_stamps_the_time_it_was_made() = runTest {
        clock = 100L
        repository.setTheme(id, PdfReadingTheme.NIGHT)
        clock = 200L
        repository.setKeepAwake(id, true)
        assertThat(dao.rows.value.getValue(id.value).updatedAt).isEqualTo(200L)
    }

    @Test
    fun the_state_of_one_document_is_not_another_documents() = runTest {
        repository.setTheme(id, PdfReadingTheme.NIGHT)
        assertThat(repository.state(DocumentId("other")).theme).isEqualTo(PdfReadingTheme.PAPER)
    }

    @Test
    fun an_unknown_theme_name_reads_as_paper() = runTest {
        dao.upsert(
            PdfReadingStateEntity(
                documentId = id.value,
                theme = "HOLOGRAM",
                pageIndex = 1,
                pageFraction = 0.5f,
                zoom = 1f,
                keepAwake = false,
                updatedAt = 1,
            ),
        )
        assertThat(repository.state(id).theme).isEqualTo(PdfReadingTheme.PAPER)
    }

    @Test
    fun a_stored_place_out_of_range_is_brought_back_into_range() = runTest {
        dao.upsert(
            PdfReadingStateEntity(
                documentId = id.value,
                theme = "NIGHT",
                pageIndex = -3,
                pageFraction = 1.7f,
                zoom = 0f,
                keepAwake = true,
                updatedAt = 1,
            ),
        )
        val position = repository.state(id).position
        assertThat(position.page).isEqualTo(0)
        assertThat(position.pageFraction).isEqualTo(1f)
        assertThat(position.zoom).isEqualTo(1f)
    }

    @Test
    fun every_change_is_one_row_write() = runTest {
        repository.setTheme(id, PdfReadingTheme.SEPIA)
        repository.setKeepAwake(id, true)
        repository.savePosition(id, PdfReadingPosition(page = 1))
        assertThat(dao.upserts).isEqualTo(3)
        assertThat(dao.rows.value).hasSize(1)
    }
}
