// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.data.money.WarrantyDraft
import app.openscanner.core.data.money.WarrantyRepository
import app.openscanner.core.testing.FakeMoneyStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/** M2 6.2-05, FR-AI-013: the warranty list, and a delete that can be taken back. */
class WarrantiesViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val today = LocalDate.of(2026, 10, 17)
    private val store = FakeMoneyStore()
    private val repository = WarrantyRepository(store.warranties, TestDispatchers(eager = true), now = { 1L }, today = { today })

    private fun draft(product: String, purchased: LocalDate, months: Int = 24) = WarrantyDraft(
        product = product,
        model = "",
        serial = "",
        purchasedOn = purchased,
        months = months,
    )

    @Test
    fun the_list_is_newest_purchase_first_with_the_day_it_is_read_on() = runTest {
        repository.save(draft("Old", LocalDate.of(2024, 5, 1))).getOrNull()
        repository.save(draft("New", LocalDate.of(2026, 2, 1))).getOrNull()

        val state = WarrantiesViewModel(repository, today = { today }).state.first { it.loaded }

        assertThat(state.warranties.map { it.product }).containsExactly("New", "Old").inOrder()
        assertThat(state.today).isEqualTo(today)
    }

    @Test
    fun a_deleted_warranty_comes_back_when_its_undo_is_taken() = runTest {
        val saved = repository.save(draft("Kettle", LocalDate.of(2026, 2, 1))).getOrNull()!!
        val vm = WarrantiesViewModel(repository, today = { today })
        vm.state.first { it.warranties.isNotEmpty() }

        vm.delete(saved)
        vm.state.first { it.lastDeleted != null && it.warranties.isEmpty() }
        vm.undoDelete()
        val state = vm.state.first { it.lastDeleted == null && it.warranties.isNotEmpty() }

        assertThat(state.warranties.single()).isEqualTo(saved)
    }

    @Test
    fun a_delete_that_cannot_be_written_is_reported() = runTest {
        val saved = repository.save(draft("Lamp", LocalDate.of(2026, 2, 1))).getOrNull()!!
        val vm = WarrantiesViewModel(repository, today = { today })
        vm.state.first { it.warranties.isNotEmpty() }
        repository.delete(saved.id)

        vm.delete(saved)
        val state = vm.state.first { it.deleteFailed }

        assertThat(state.lastDeleted).isNull()
    }
}
