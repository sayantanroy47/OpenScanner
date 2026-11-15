// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlin.time.Instant

class TimelineViewModelTest {
    @Before
    fun installMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    private fun at(date: LocalDate): Instant =
        Instant.fromEpochMilliseconds(date.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli())

    private fun doc(id: String, date: LocalDate, trashed: Boolean = false) = Document(
        id = DocumentId(id),
        title = "Doc $id",
        pageCount = 2,
        createdAt = at(date),
        updatedAt = at(date),
        trashedAt = if (trashed) at(date) else null,
    )

    @Test
    fun `an empty library is loaded once read, and has no months`() {
        val viewModel = TimelineViewModel(MutableStateFlow(emptyList<Document>()), ZoneOffset.UTC, Dispatchers.Unconfined)

        assertThat(viewModel.uiState.value.loaded).isTrue()
        assertThat(viewModel.uiState.value.months).isEmpty()
    }

    @Test
    fun `the library's documents are grouped by month, newest first`() {
        val library = MutableStateFlow(
            listOf(doc("a", LocalDate.of(2026, 8, 2)), doc("b", LocalDate.of(2026, 10, 9))),
        )

        val viewModel = TimelineViewModel(library, ZoneOffset.UTC, Dispatchers.Unconfined)

        assertThat(viewModel.uiState.value.months.map { it.month })
            .containsExactly(YearMonth.of(2026, 10), YearMonth.of(2026, 8)).inOrder()
    }

    @Test
    fun `a document added to the library appears under its month without the screen being reopened`() {
        val library = MutableStateFlow(listOf(doc("a", LocalDate.of(2026, 8, 2))))
        val viewModel = TimelineViewModel(library, ZoneOffset.UTC, Dispatchers.Unconfined)

        library.value = library.value + doc("b", LocalDate.of(2026, 8, 20))

        assertThat(viewModel.uiState.value.months.single().count).isEqualTo(2)
    }

    @Test
    fun `a library read that fails keeps the list on screen and does not end the screen`() {
        val failing = flow {
            emit(listOf(doc("a", LocalDate.of(2026, 8, 2))))
            error("the library could not be read")
        }

        val viewModel = TimelineViewModel(failing, ZoneOffset.UTC, Dispatchers.Unconfined)

        assertThat(viewModel.uiState.value.months.single().count).isEqualTo(1)
    }

    @Test
    fun `a trashed document leaves the timeline when the library drops it`() {
        val library = MutableStateFlow(listOf(doc("a", LocalDate.of(2026, 8, 2)), doc("b", LocalDate.of(2026, 8, 3))))
        val viewModel = TimelineViewModel(library, ZoneOffset.UTC, Dispatchers.Unconfined)

        library.value = listOf(doc("a", LocalDate.of(2026, 8, 2), trashed = true), doc("b", LocalDate.of(2026, 8, 3)))

        assertThat(viewModel.uiState.value.months.single().documents.map { it.id.value }).containsExactly("b")
    }

    @Test
    fun `a library read that fails with nothing to keep says so, and Try again reads it again`() {
        var attempts = 0
        val library = flow {
            attempts++
            if (attempts == 1) error("the library could not be read")
            emit(listOf(doc("a", LocalDate.of(2026, 8, 2))))
        }

        val viewModel = TimelineViewModel(library, ZoneOffset.UTC, Dispatchers.Unconfined)

        assertThat(viewModel.uiState.value.failed).isTrue()
        assertThat(viewModel.uiState.value.months).isEmpty()

        viewModel.retry()

        assertThat(viewModel.uiState.value.failed).isFalse()
        assertThat(viewModel.uiState.value.months.single().count).isEqualTo(1)
    }
}
