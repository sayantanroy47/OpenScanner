// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/** M2 6.2-03 and 6.2-04, FR-AI-012: the ledger's period, its narrowing, its totals, and the delete that can be taken back. */
class LedgerViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val fixture = LedgerFixture()

    private fun viewModel() = LedgerViewModel(fixture.expenses, today = { fixture.today })

    @Test
    fun the_month_shows_its_entries_and_their_totals_in_each_currency() = runTest {
        fixture.add(LocalDate.of(2026, 10, 2), 1250)
        fixture.add(LocalDate.of(2026, 10, 9), 300, currency = "USD")
        fixture.add(LocalDate.of(2026, 9, 30), 999)

        val state = viewModel().state.first { it.loaded && it.entries.isNotEmpty() }

        assertThat(state.entries).hasSize(2)
        assertThat(state.totalsByCurrency).isEqualTo(mapOf("EUR" to 1250L, "USD" to 300L))
    }

    @Test
    fun the_year_period_brings_in_the_earlier_months_of_the_year() = runTest {
        fixture.add(LocalDate.of(2026, 3, 1), 500)
        fixture.add(LocalDate.of(2026, 10, 9), 100)
        val vm = viewModel()

        vm.pickPeriod(MoneyPeriod.THIS_YEAR)
        val state = vm.state.first { it.period == MoneyPeriod.THIS_YEAR && it.entries.size == 2 }

        assertThat(state.totalsByCurrency).isEqualTo(mapOf("EUR" to 600L))
    }

    @Test
    fun a_category_narrows_the_list_and_the_totals_follow_it() = runTest {
        val travel = fixture.expenses.addCategory("Trips").getOrNull()!!.id
        fixture.add(LocalDate.of(2026, 10, 2), 1250, category = travel)
        fixture.add(LocalDate.of(2026, 10, 3), 400)
        val vm = viewModel()

        vm.pickCategory(travel)
        val state = vm.state.first { it.categoryFilter == travel && it.loaded }

        assertThat(state.entries.map { it.amountMinor }).containsExactly(1250L)
        assertThat(state.totalsByCurrency).isEqualTo(mapOf("EUR" to 1250L))
    }

    @Test
    fun the_built_in_categories_are_there_once_the_ledger_opens() = runTest {
        val state = viewModel().state.first { it.loaded }

        assertThat(state.categories.mapNotNull { it.builtInKey }).containsExactly(
            "travel", "meals", "office", "utilities", "health", "other",
        ).inOrder()
    }

    @Test
    fun a_delete_can_be_undone_and_the_entry_comes_back_as_it_was() = runTest {
        val kept = fixture.add(LocalDate.of(2026, 10, 2), 1250, vendor = "Rail")
        val vm = viewModel()
        vm.state.first { it.entries.isNotEmpty() }

        vm.delete(kept)
        val afterDelete = vm.state.first { it.lastDeleted != null }
        assertThat(afterDelete.entries).isEmpty()

        vm.undoDelete()
        val restored = vm.state.first { it.lastDeleted == null && it.entries.isNotEmpty() }
        assertThat(restored.entries.single()).isEqualTo(kept)
    }

    @Test
    fun dismissing_the_undo_keeps_the_delete() = runTest {
        val entry = fixture.add(LocalDate.of(2026, 10, 2), 1250)
        val vm = viewModel()
        vm.state.first { it.entries.isNotEmpty() }

        vm.delete(entry)
        vm.dismissUndo()
        val state = vm.state.first { it.lastDeleted == null }

        assertThat(state.entries).isEmpty()
        assertThat(fixture.expenses.entry(entry.id)).isNull()
    }

    @Test
    fun a_second_delete_does_not_take_the_first_undo_away() = runTest {
        val first = fixture.add(LocalDate.of(2026, 10, 2), 1250, vendor = "Rail")
        val second = fixture.add(LocalDate.of(2026, 10, 3), 400, vendor = "Lunch")
        val vm = viewModel()
        vm.state.first { it.entries.size == 2 }

        vm.delete(first)
        vm.state.first { it.lastDeleted == first }
        vm.delete(second)
        val bothGone = vm.state.first { it.entries.isEmpty() }
        assertThat(bothGone.lastDeleted).isEqualTo(first)

        // The first delete stands once its undo is dismissed; the second one's undo is then the one offered.
        vm.dismissUndo()
        vm.state.first { it.lastDeleted == second }
        assertThat(fixture.expenses.entry(first.id)).isNull()

        vm.undoDelete()
        val restored = vm.state.first { it.lastDeleted == null && it.entries.isNotEmpty() }
        assertThat(restored.entries.single()).isEqualTo(second)
        assertThat(fixture.expenses.entry(first.id)).isNull()
    }

    @Test
    fun a_delete_that_cannot_be_written_is_reported_and_can_be_acknowledged() = runTest {
        val entry = fixture.add(LocalDate.of(2026, 10, 2), 1250)
        val vm = viewModel()
        vm.state.first { it.entries.isNotEmpty() }
        fixture.expenses.delete(entry.id)

        vm.delete(entry)
        val state = vm.state.first { it.deleteFailed }

        assertThat(state.lastDeleted).isNull()
        vm.acknowledgeDeleteFailure()
        assertThat(vm.state.first { !it.deleteFailed }.deleteFailed).isFalse()
    }

    @Test
    fun coming_back_to_the_front_counts_this_month_from_today_again() = runTest {
        var day = LocalDate.of(2026, 10, 31)
        fixture.add(LocalDate.of(2026, 11, 2), 700)
        val vm = LedgerViewModel(fixture.expenses, today = { day })

        val before = vm.state.first { it.loaded }
        assertThat(before.range.from).isEqualTo(LocalDate.of(2026, 10, 1))
        assertThat(before.entries).isEmpty()

        day = LocalDate.of(2026, 11, 1)
        vm.refreshToday()
        val after = vm.state.first { it.range.from == LocalDate.of(2026, 11, 1) && it.entries.isNotEmpty() }
        assertThat(after.totalsByCurrency).isEqualTo(mapOf("EUR" to 700L))
    }
}
