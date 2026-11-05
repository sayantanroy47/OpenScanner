// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.money

import app.openscanner.core.common.OsError
import app.openscanner.core.model.BuiltInExpenseCategories
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.model.ExpenseId
import app.openscanner.core.testing.FakeMoneyStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDate
import kotlin.time.Instant

/** M2 6.2-03, FR-AI-012: the ledger's categories and entries, what is refused, and what an undo puts back. */
class ExpenseRepositoryTest {
    private val store = FakeMoneyStore()
    private var clock = 1_000L
    private val repository = ExpenseRepository(store.expenses, TestDispatchers(eager = true), now = { clock })

    private fun draft(
        vendor: String = "Acme",
        on: LocalDate = LocalDate.of(2026, 10, 3),
        amount: Long = 1250,
        tax: Long? = null,
        currency: String = "EUR",
        category: ExpenseCategoryId? = null,
        note: String = "",
        document: DocumentId? = null,
    ) = ExpenseDraft(
        vendor = vendor,
        occurredOn = on,
        amountMinor = amount,
        taxMinor = tax,
        currency = currency,
        categoryId = category,
        note = note,
        documentId = document,
    )

    @Test
    fun the_built_in_categories_are_seeded_in_their_order() = runTest {
        repository.ensureBuiltInCategories()

        val names = repository.observeCategories().first().map { it.builtInKey }

        assertThat(names).containsExactlyElementsIn(BuiltInExpenseCategories.keys).inOrder()
    }

    @Test
    fun seeding_twice_adds_nothing_more() = runTest {
        repository.ensureBuiltInCategories()
        repository.ensureBuiltInCategories()

        assertThat(repository.observeCategories().first()).hasSize(BuiltInExpenseCategories.keys.size)
    }

    @Test
    fun a_built_in_category_cannot_be_renamed_or_removed() = runTest {
        repository.ensureBuiltInCategories()
        val travel = BuiltInExpenseCategories.idOf(BuiltInExpenseCategories.TRAVEL)

        assertThat(repository.renameCategory(travel, "Trips").errorOrNull()).isEqualTo(OsError.Failed("error_category_builtin"))
        assertThat(repository.deleteCategory(travel).errorOrNull()).isEqualTo(OsError.Failed("error_category_builtin"))
    }

    @Test
    fun a_category_the_person_makes_is_listed_with_its_name_trimmed() = runTest {
        repository.ensureBuiltInCategories()

        val made = repository.addCategory("  Client lunches  ").getOrNull()!!

        assertThat(made.name).isEqualTo("Client lunches")
        assertThat(made.builtInKey).isNull()
        assertThat(repository.observeCategories().first().map { it.name }).contains("Client lunches")
    }

    @Test
    fun a_blank_category_name_is_refused() = runTest {
        assertThat(repository.addCategory("   ").errorOrNull()).isEqualTo(OsError.Failed("error_category_name_empty"))
    }

    @Test
    fun a_category_name_already_used_is_refused_in_any_case() = runTest {
        repository.ensureBuiltInCategories()

        assertThat(repository.addCategory("travel").errorOrNull()).isEqualTo(OsError.Failed("error_category_exists"))
    }

    @Test
    fun a_custom_category_can_be_renamed_but_not_to_another_name_in_use() = runTest {
        repository.ensureBuiltInCategories()
        val first = repository.addCategory("Books").getOrNull()!!
        repository.addCategory("Gifts").getOrNull()!!

        assertThat(repository.renameCategory(first.id, "Gifts").errorOrNull()).isEqualTo(OsError.Failed("error_category_exists"))
        assertThat(repository.renameCategory(first.id, "Reading").isSuccess).isTrue()
        assertThat(repository.observeCategories().first().map { it.name }).contains("Reading")
    }

    @Test
    fun removing_a_custom_category_keeps_its_entries_uncategorised() = runTest {
        val made = repository.addCategory("Parking").getOrNull()!!
        val added = repository.add(draft(category = made.id)).getOrNull()!!

        repository.deleteCategory(made.id)

        assertThat(repository.entry(added.id)!!.categoryId).isNull()
    }

    @Test
    fun an_entry_is_stored_with_its_amount_currency_and_the_time_it_was_made() = runTest {
        clock = 5_000L

        val added = repository.add(draft(vendor = " Acme Ltd ", amount = 2499, tax = 417, note = " lunch ")).getOrNull()!!

        assertThat(added.vendor).isEqualTo("Acme Ltd")
        assertThat(added.amountMinor).isEqualTo(2499)
        assertThat(added.taxMinor).isEqualTo(417)
        assertThat(added.currency).isEqualTo("EUR")
        assertThat(added.note).isEqualTo("lunch")
        assertThat(added.createdAt).isEqualTo(Instant.fromEpochMilliseconds(5_000L))
        assertThat(repository.entry(added.id)).isEqualTo(added)
    }

    @Test
    fun a_refund_is_stored_as_a_negative_entry_with_its_tax_negative_too() = runTest {
        val refund = repository.add(draft(amount = -1250, tax = -208)).getOrNull()!!

        assertThat(refund.amountMinor).isEqualTo(-1250)
        assertThat(refund.taxMinor).isEqualTo(-208)
        assertThat(repository.entry(refund.id)).isEqualTo(refund)
    }

    @Test
    fun a_tax_whose_sign_disagrees_with_the_amount_is_refused_and_nothing_is_written() = runTest {
        assertThat(repository.add(draft(amount = -1250, tax = 208)).errorOrNull()).isEqualTo(OsError.Failed("error_money_tax_sign"))
        assertThat(repository.add(draft(amount = 1250, tax = -208)).errorOrNull()).isEqualTo(OsError.Failed("error_money_tax_sign"))
        assertThat(store.expenses.entryCount()).isEqualTo(0)
    }

    @Test
    fun an_entry_with_no_date_is_refused_so_the_person_enters_one() = runTest {
        val result = repository.add(draft().copy(occurredOn = null))

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("error_expense_needs_date"))
        assertThat(store.expenses.entryCount()).isEqualTo(0)
    }

    @Test
    fun a_currency_that_is_not_three_capital_letters_is_refused() = runTest {
        assertThat(repository.add(draft(currency = "EU")).errorOrNull()).isEqualTo(OsError.Failed("error_money_currency"))
        assertThat(repository.add(draft(currency = "eur")).errorOrNull()).isEqualTo(OsError.Failed("error_money_currency"))
    }

    @Test
    fun an_entry_needs_a_vendor_or_a_note_to_say_what_it_was() = runTest {
        assertThat(repository.add(draft(vendor = " ", note = "")).errorOrNull())
            .isEqualTo(OsError.Failed("error_expense_needs_vendor"))
        assertThat(repository.add(draft(vendor = " ", note = "bus fare")).isSuccess).isTrue()
    }

    @Test
    fun a_change_keeps_when_the_entry_was_made_and_stamps_the_change() = runTest {
        clock = 1_000L
        val added = repository.add(draft(amount = 100)).getOrNull()!!
        clock = 2_000L

        val changed = repository.update(added.id, draft(amount = 350)).getOrNull()!!

        assertThat(changed.amountMinor).isEqualTo(350)
        assertThat(changed.createdAt).isEqualTo(added.createdAt)
        assertThat(changed.updatedAt).isEqualTo(Instant.fromEpochMilliseconds(2_000L))
    }

    @Test
    fun a_change_to_an_entry_that_is_not_there_is_not_found() = runTest {
        assertThat(repository.update(ExpenseId("missing"), draft()).errorOrNull()).isEqualTo(OsError.NotFound)
    }

    @Test
    fun a_delete_returns_the_row_and_an_undo_puts_back_exactly_that_row() = runTest {
        val added = repository.add(draft(amount = 777, note = "keep me")).getOrNull()!!

        val removed = repository.delete(added.id).getOrNull()!!
        assertThat(repository.entry(added.id)).isNull()

        repository.restore(removed)
        assertThat(repository.entry(added.id)).isEqualTo(added)
    }

    @Test
    fun deleting_an_entry_that_is_not_there_is_not_found() = runTest {
        assertThat(repository.delete(ExpenseId("nope")).errorOrNull()).isEqualTo(OsError.NotFound)
    }

    @Test
    fun the_range_is_inclusive_at_both_ends_and_ordered_oldest_first_for_the_report() = runTest {
        repository.add(draft(on = LocalDate.of(2026, 9, 30))).getOrNull()
        repository.add(draft(on = LocalDate.of(2026, 10, 1), amount = 100)).getOrNull()
        repository.add(draft(on = LocalDate.of(2026, 10, 31), amount = 200)).getOrNull()
        repository.add(draft(on = LocalDate.of(2026, 11, 1))).getOrNull()

        val inMonth = repository.between(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))

        assertThat(inMonth.map { it.amountMinor }).containsExactly(100L, 200L).inOrder()
    }

    @Test
    fun the_ledger_lists_the_range_newest_first() = runTest {
        repository.add(draft(on = LocalDate.of(2026, 10, 2), amount = 1)).getOrNull()
        repository.add(draft(on = LocalDate.of(2026, 10, 9), amount = 2)).getOrNull()

        val listed: List<ExpenseEntry> = repository.observeEntries(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31)).first()

        assertThat(listed.map { it.occurredOn }).containsExactly(LocalDate.of(2026, 10, 9), LocalDate.of(2026, 10, 2)).inOrder()
    }

    @Test
    fun the_entries_of_one_document_are_found_by_it() = runTest {
        val doc = DocumentId("doc-1")
        repository.add(draft(document = doc)).getOrNull()
        repository.add(draft(document = null)).getOrNull()

        assertThat(repository.entriesOfDocument(doc)).hasSize(1)
    }
}
