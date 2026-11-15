// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseId
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadText
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/** M2 6.2-03, FR-AI-012: the entry form — what is refused, what is written, what a read pre-fills, and the delete that can be undone. */
class ExpenseEditorViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val fixture = LedgerFixture()

    private fun editor(entry: String? = null, document: String? = null) = ExpenseEditorViewModel(
        entryId = entry,
        documentId = document,
        expenses = fixture.expenses,
        reads = fixture.reads,
        today = { fixture.today },
        defaultCurrency = "EUR",
        locale = Locale.US,
    )

    @Test
    fun a_typed_change_marks_the_form_changed_and_a_new_form_is_not() = runTest {
        val vm = editor()
        assertThat(vm.state.first { it.loaded }.changed).isFalse()

        vm.onField(ExpenseField.VENDOR, "Corner Shop")

        assertThat(vm.state.value.changed).isTrue()
    }

    @Test
    fun a_new_entry_opens_on_today_in_the_default_currency() = runTest {
        val state = editor().state.first { it.loaded }

        assertThat(state.isNew).isTrue()
        assertThat(MoneyFormat.parseDate(state.date, Locale.US)).isEqualTo(LocalDate.of(2026, 10, 17))
        assertThat(state.currency).isEqualTo("EUR")
    }

    @Test
    fun a_receipt_that_already_has_an_entry_opens_that_entry_and_files_no_second_one() = runTest {
        val document = DocumentId("doc-1")
        fixture.add(LocalDate.of(2026, 10, 2), 1250, vendor = "Shop", document = document)

        val state = editor(document = document.value).state.first { it.loaded }

        assertThat(state.isNew).isFalse()
        assertThat(state.vendor).isEqualTo("Shop")
        assertThat(fixture.expenses.entriesOfDocument(document)).hasSize(1)
    }

    @Test
    fun a_valid_entry_is_written_and_the_form_says_so() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.onField(ExpenseField.VENDOR, "Acme")
        vm.onField(ExpenseField.AMOUNT, "12,50")

        vm.save()
        val state = vm.state.first { it.saved }

        assertThat(state.problem).isNull()
        val written = fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)).single()
        assertThat(written.vendor).isEqualTo("Acme")
        assertThat(written.amountMinor).isEqualTo(1250L)
    }

    @Test
    fun a_date_that_is_not_a_date_is_named_and_nothing_is_written() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.onField(ExpenseField.VENDOR, "Acme")
        vm.onField(ExpenseField.AMOUNT, "5")
        vm.onField(ExpenseField.DATE, "32/13/2026")

        vm.save()

        assertThat(vm.state.value.problem).isEqualTo(FormProblem.DATE)
        assertThat(vm.state.value.saved).isFalse()
        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).isEmpty()
    }

    @Test
    fun an_amount_that_is_not_an_amount_is_named() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.onField(ExpenseField.VENDOR, "Acme")
        vm.onField(ExpenseField.AMOUNT, "twelve")

        vm.save()

        assertThat(vm.state.value.problem).isEqualTo(FormProblem.AMOUNT)
    }

    @Test
    fun a_refund_typed_with_a_minus_sign_is_saved_as_a_negative_entry() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.onField(ExpenseField.VENDOR, "Acme")
        vm.onField(ExpenseField.AMOUNT, "-12,50")

        vm.save()
        vm.state.first { it.saved }

        val written = fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)).single()
        assertThat(written.amountMinor).isEqualTo(-1250L)
    }

    @Test
    fun a_refund_whose_tax_is_positive_is_refused_as_a_tax_problem() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.onField(ExpenseField.VENDOR, "Acme")
        vm.onField(ExpenseField.AMOUNT, "-12,50")
        vm.onField(ExpenseField.TAX, "2,08")

        vm.save()

        assertThat(vm.state.first { it.problem != null }.problem).isEqualTo(FormProblem.TAX)
        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).isEmpty()
    }

    @Test
    fun a_receipt_with_no_date_leaves_the_date_blank_and_saving_asks_for_one() = runTest {
        fixture.reads.save(
            DocumentId("undated"),
            FinancialRead(
                source = FinancialSource.OCR,
                vendor = ReadText("Acme", 0.8f),
                currency = ReadText("EUR", 0.9f),
                total = ReadAmount(1250, 0.85f),
            ),
        )
        val vm = editor(document = "undated")
        val state = vm.state.first { it.loaded && it.prefilled }

        assertThat(state.date).isEmpty()
        assertThat(state.amount).isEqualTo("12.50")

        vm.save()

        assertThat(vm.state.value.problem).isEqualTo(FormProblem.DATE)
        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).isEmpty()
    }

    @Test
    fun a_currency_that_is_not_a_code_is_named() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.onField(ExpenseField.VENDOR, "Acme")
        vm.onField(ExpenseField.AMOUNT, "5")
        vm.onField(ExpenseField.CURRENCY, "EU")

        vm.save()

        assertThat(vm.state.value.problem).isEqualTo(FormProblem.CURRENCY)
    }

    @Test
    fun a_lower_case_currency_is_taken_in_capitals() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.onField(ExpenseField.VENDOR, "Acme")
        vm.onField(ExpenseField.AMOUNT, "5")
        vm.onField(ExpenseField.CURRENCY, "usd")

        vm.save()

        assertThat(vm.state.first { it.saved }.problem).isNull()
        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)).single().currency).isEqualTo("USD")
    }

    @Test
    fun an_entry_opened_for_change_shows_its_fields_and_saving_changes_it() = runTest {
        val existing = fixture.add(LocalDate.of(2026, 10, 2), 1250, vendor = "Rail")
        val vm = editor(entry = existing.id.value)
        val loaded = vm.state.first { it.loaded && it.vendor.isNotEmpty() }

        assertThat(loaded.isNew).isFalse()
        assertThat(loaded.amount).isEqualTo("12.50")

        vm.onField(ExpenseField.AMOUNT, "20")
        vm.save()
        vm.state.first { it.saved }

        assertThat(fixture.expenses.entry(existing.id)!!.amountMinor).isEqualTo(2000L)
    }

    @Test
    fun an_entry_that_is_not_there_is_reported_not_found() = runTest {
        val state = editor(entry = "missing").state.first { it.loaded }

        assertThat(state.problem).isEqualTo(FormProblem.NOT_FOUND)
    }

    @Test
    fun a_delete_is_undone_and_the_entry_comes_back() = runTest {
        val existing = fixture.add(LocalDate.of(2026, 10, 2), 1250)
        val vm = editor(entry = existing.id.value)
        vm.state.first { it.loaded && it.entryId != null }

        vm.delete()
        val deleted = vm.state.first { it.deleted != null }
        assertThat(fixture.expenses.entry(existing.id)).isNull()

        vm.undoDelete()
        val back = vm.state.first { it.deleted == null && it.entryId != null }
        assertThat(back.entryId).isEqualTo(ExpenseId(existing.id.value))
        assertThat(fixture.expenses.entry(existing.id)).isEqualTo(deleted.deleted)
    }

    @Test
    fun a_form_opened_from_a_document_is_filled_from_its_read_and_says_so() = runTest {
        fixture.reads.save(
            DocumentId("doc"),
            FinancialRead(
                source = FinancialSource.OCR,
                vendor = ReadText("Acme", 0.8f),
                date = ReadText("2026-10-03", 0.7f),
                currency = ReadText("EUR", 0.9f),
                total = ReadAmount(1250, 0.85f),
            ),
        )

        val state = editor(document = "doc").state.first { it.loaded && it.prefilled }

        assertThat(state.vendor).isEqualTo("Acme")
        assertThat(MoneyFormat.parseDate(state.date, Locale.US)).isEqualTo(LocalDate.of(2026, 10, 3))
        assertThat(state.amount).isEqualTo("12.50")
        assertThat(state.documentId).isEqualTo(DocumentId("doc"))
    }

    @Test
    fun a_document_with_no_read_opens_an_empty_form() = runTest {
        val state = editor(document = "unread").state.first { it.loaded }

        assertThat(state.prefilled).isFalse()
        assertThat(state.vendor).isEmpty()
    }

    @Test
    fun a_new_category_is_made_and_the_entry_filed_under_it() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }

        vm.addCategory("Parking")
        val state = vm.state.first { it.categoryId != null }

        assertThat(state.categories.map { it.name }).contains("Parking")
    }

    @Test
    fun a_category_name_already_in_use_is_named_as_the_problem() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }

        vm.addCategory("travel")
        val state = vm.state.first { it.problem == FormProblem.CATEGORY }

        assertThat(state.categoryId).isNull()
    }

    @Test
    fun a_refused_category_name_does_not_report_that_it_was_added() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        var added = false

        vm.addCategory("travel") { added = true }
        vm.state.first { it.problem == FormProblem.CATEGORY }

        // The screen clears its name field only when onAdded runs, so a refused name stays in the field.
        assertThat(added).isFalse()
    }

    @Test
    fun saving_twice_writes_the_new_entry_once() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.onField(ExpenseField.VENDOR, "Acme")
        vm.onField(ExpenseField.AMOUNT, "12,50")

        vm.save()
        vm.save()
        vm.state.first { it.saved }

        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).hasSize(1)
    }

    @Test
    fun an_unchanged_amount_in_a_three_decimal_currency_is_saved_as_it_was() = runTest {
        val existing = fixture.add(LocalDate.of(2026, 10, 2), 12500, currency = "BHD", vendor = "Hotel")
        val vm = editor(entry = existing.id.value)
        val loaded = vm.state.first { it.loaded && it.vendor.isNotEmpty() }
        assertThat(loaded.amount).isEqualTo("12.500")

        vm.onField(ExpenseField.NOTE, "Paid by card")
        vm.save()
        vm.state.first { it.saved }

        // The text `12.500` reads back as thousands; the entry must keep the 12.500 it was filled with, not 12,500.
        assertThat(fixture.expenses.entry(existing.id)!!.amountMinor).isEqualTo(12500L)
    }

    @Test
    fun a_delete_of_an_entry_that_is_already_gone_says_it_is_no_longer_there() = runTest {
        val existing = fixture.add(LocalDate.of(2026, 10, 2), 1250)
        val vm = editor(entry = existing.id.value)
        vm.state.first { it.loaded && it.entryId != null }
        fixture.expenses.delete(existing.id)

        vm.delete()
        val state = vm.state.first { it.problem == FormProblem.NOT_FOUND }

        assertThat(state.deleted).isNull()
        assertThat(state.saving).isFalse()
    }

    @Test
    fun `a locale that names no region has no currency of its own, so a new entry flags the fallback as assumed`() {
        assertThat(localeHasCurrency(Locale.US)).isTrue()
        assertThat(localeHasCurrency(Locale.GERMANY)).isTrue()
        assertThat(localeHasCurrency(Locale("en"))).isFalse()
        assertThat(localeCurrency(Locale("en"))).isEqualTo(FALLBACK_CURRENCY)
    }
}
