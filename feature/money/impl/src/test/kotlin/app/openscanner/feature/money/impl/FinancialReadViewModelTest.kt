// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadBox
import app.openscanner.core.model.ReadText
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/** M2 6.2-01 and 6.2-02, FR-AI-008, FR-CNV-015: what the read screen shows, and filing a read as a ledger entry that can be undone. */
class FinancialReadViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val fixture = LedgerFixture()
    private val fake = FakeMoneyUseCases()
    private val sample = FinancialRead(
        source = FinancialSource.OCR,
        vendor = ReadText("Acme", 0.8f),
        date = ReadText("2026-10-03", 0.7f),
        currency = ReadText("EUR", 0.9f),
        total = ReadAmount(1250, 0.85f),
    )

    private fun viewModel(document: String? = null, path: String? = null) = FinancialReadViewModel(
        documentId = document,
        filePath = path,
        actions = fake,
        expenses = fixture.expenses,
        documentList = flowOf(emptyList()),
        defaultCurrency = "EUR",
    )

    @Test
    fun a_document_is_read_and_shown_with_nothing_filed_yet() = runTest {
        fake.documentRead = sample

        val state = viewModel(document = "doc").state.first { it.read != null }

        assertThat(state.read).isEqualTo(sample)
        assertThat(state.filed).isNull()
        assertThat(state.fromFile).isFalse()
    }

    @Test
    fun the_desk_gets_the_pages_and_opens_on_the_page_the_numbers_come_from() = runTest {
        fake.documentRead = FinancialRead(
            source = FinancialSource.OCR,
            vendor = ReadText("Acme", 0.8f, pageIndex = 1, box = ReadBox(0.1f, 0.1f, 0.5f, 0.2f)),
            total = ReadAmount(1250, 0.85f),
        )
        val pages = listOf(
            Page(id = PageId("p0"), documentId = DocumentId("doc"), index = 0, originalPath = "p0.jpg", engineVersion = "1"),
            Page(id = PageId("p1"), documentId = DocumentId("doc"), index = 1, originalPath = "p1.jpg", engineVersion = "1"),
        )
        val vm = FinancialReadViewModel(
            documentId = "doc",
            filePath = null,
            actions = fake,
            expenses = fixture.expenses,
            documentList = flowOf(emptyList()),
            defaultCurrency = "EUR",
            pagesOf = { pages },
        )

        val state = vm.state.first { it.read != null }
        assertThat(state.pages).hasSize(2)
        assertThat(state.pageIndex).isEqualTo(1)

        vm.showPage(0)
        assertThat(vm.state.value.pageIndex).isEqualTo(0)
        vm.showPage(9)
        assertThat(vm.state.value.pageIndex).isEqualTo(1)
    }

    @Test
    fun a_document_with_nothing_to_read_says_so() = runTest {
        fake.documentRead = null

        val state = viewModel(document = "doc").state.first { it.loaded }

        assertThat(state.read).isNull()
        assertThat(state.problem).isEqualTo(ReadProblem.NO_DOCUMENT)
    }

    @Test
    fun with_neither_a_document_nor_a_file_the_person_is_asked_which_document() = runTest {
        val state = viewModel().state.first { it.loaded }

        assertThat(state.choosing).isTrue()
        assertThat(state.read).isNull()
    }

    @Test
    fun a_file_with_an_invoice_is_read_and_a_file_without_one_says_so() = runTest {
        fake.fileRead = sample
        val read = viewModel(path = "/shared/invoice.xml").state.first { it.read != null }
        assertThat(read.fromFile).isTrue()

        fake.fileRead = null
        val none = viewModel(path = "/shared/other.xml").state.first { it.loaded }
        assertThat(none.problem).isEqualTo(ReadProblem.NOT_AN_INVOICE)
    }

    @Test
    fun filing_writes_one_ledger_entry_and_an_undo_removes_it() = runTest {
        fake.documentRead = sample
        val vm = viewModel(document = "doc")
        vm.state.first { it.read != null }

        vm.file()
        val filed = vm.state.first { it.filed != null }
        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).hasSize(1)
        assertThat(filed.filed!!.amountMinor).isEqualTo(1250L)

        vm.undoFiling()
        vm.state.first { it.filed == null }
        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).isEmpty()
    }

    @Test
    fun a_read_with_no_total_is_not_filed_and_the_person_is_told_why() = runTest {
        fake.documentRead = sample.copy(total = null)
        val vm = viewModel(document = "doc")
        vm.state.first { it.read != null }

        vm.file()
        val state = vm.state.first { it.problem == ReadProblem.NO_TOTAL }

        assertThat(state.filed).isNull()
        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).isEmpty()
    }

    @Test
    fun choosing_another_document_puts_the_list_back_and_forgets_the_read() = runTest {
        fake.documentRead = sample
        val vm = viewModel(document = "doc")
        vm.state.first { it.read != null }

        vm.chooseAnother()
        val state = vm.state.first { it.choosing }

        assertThat(state.read).isNull()
    }

    @Test
    fun a_refund_is_filed_as_a_negative_entry_that_nets_the_total() = runTest {
        fake.documentRead = sample.copy(total = ReadAmount(-500, 0.85f))
        val vm = viewModel(document = "doc")
        vm.state.first { it.read != null }

        vm.file()
        val state = vm.state.first { it.filed != null }

        assertThat(state.filed!!.amountMinor).isEqualTo(-500L)
    }

    @Test
    fun a_receipt_with_no_date_is_not_filed_until_the_person_enters_one() = runTest {
        fake.documentRead = sample.copy(date = null)
        val vm = viewModel(document = "doc")
        vm.state.first { it.read != null }

        vm.file()
        val state = vm.state.first { it.problem == ReadProblem.NO_DATE }

        assertThat(state.filed).isNull()
        assertThat(fixture.expenses.between(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31))).isEmpty()
    }

    @Test
    fun an_undo_of_a_filing_that_is_already_gone_clears_it_without_an_error() = runTest {
        fake.documentRead = sample
        val vm = viewModel(document = "doc")
        vm.state.first { it.read != null }
        vm.file()
        val filed = vm.state.first { it.filed != null }.filed!!
        fixture.expenses.delete(filed.id)

        vm.undoFiling()
        val state = vm.state.first { it.filed == null }

        assertThat(state.problem).isNull()
    }
}
