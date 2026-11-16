// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.SavedStateHandle
import app.openscanner.core.data.money.WarrantyDraft
import app.openscanner.core.data.money.WarrantyRepository
import app.openscanner.core.domain.money.ReportLabels
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.WarrantyId
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.util.Locale
import kotlin.time.Instant

/** M2 6.2-05, FR-AI-013: the warranty form — its fields and their problems, the expiry once saved, the links to documents, and the claim pack. */
class WarrantyEditorViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val fixture = LedgerFixture()
    private val fake = FakeMoneyUseCases()
    private val warranties = WarrantyRepository(
        warranties = fixture.store.warranties,
        dispatchers = TestDispatchers(eager = true),
        now = { 1L },
        today = { fixture.today },
    )

    private fun labels() = ReportLabels(
        reportHeading = "Report", period = "Period", entries = "Entries", totals = "Total", date = "Date", vendor = "Vendor",
        category = "Category", amount = "Amount", warrantyHeading = "Warranty", product = "Product", model = "Model", serial = "Serial",
        purchased = "Purchased", months = "Months", expires = "Expires", status = "Status", statusActive = "Active",
        statusSoon = "Soon", statusExpired = "Expired", item = "Item", detail = "Detail", receipt = "Receipt", photo = "Photo",
        linked = "Linked", notLinked = "Not linked", generated = "Made on", receipts = "Receipts",
        tax = "Tax", currency = "Currency", note = "Note",
    )

    private fun editor(id: String? = null, handle: SavedStateHandle = SavedStateHandle()) = WarrantyEditorViewModel(
        warrantyId = id,
        warranties = warranties,
        documentList = flowOf(emptyList()),
        actions = fake,
        handle = handle,
        today = { fixture.today },
        locale = Locale.US,
    )

    private fun fill(vm: WarrantyEditorViewModel, purchased: String = "2025-01-15", months: String = "24") {
        vm.onField(WarrantyField.PRODUCT, "Kettle")
        vm.onField(WarrantyField.PURCHASED_ON, purchased)
        vm.onField(WarrantyField.MONTHS, months)
    }

    @Test
    fun a_new_warranty_opens_with_today_as_its_purchase_date() = runTest {
        val state = editor().state.first { it.loaded }

        assertThat(state.isNew).isTrue()
        assertThat(MoneyFormat.parseDate(state.purchasedOn, Locale.US)).isEqualTo(LocalDate.of(2026, 10, 17))
    }

    @Test
    fun a_saved_warranty_shows_its_expiry_and_is_kept() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        fill(vm)

        vm.save()
        val state = vm.state.first { it.saved != null }

        assertThat(state.saved!!.expiresOn).isEqualTo(LocalDate.of(2027, 1, 14))
        assertThat(warranties.warranty(state.saved!!.id)).isEqualTo(state.saved)
    }

    @Test
    fun a_save_is_counted_so_the_screen_can_say_saved_and_stay_open() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        fill(vm)

        vm.save()
        val state = vm.state.first { it.saveCount == 1 }

        assertThat(state.saved).isNotNull()
        assertThat(state.changed).isFalse()
    }

    @Test
    fun a_change_to_the_form_is_marked_changed_until_it_is_saved() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        assertThat(vm.state.value.changed).isFalse()

        vm.onField(WarrantyField.PRODUCT, "Kettle")
        assertThat(vm.state.value.changed).isTrue()
    }

    @Test
    fun a_term_that_is_not_a_number_is_named_and_nothing_is_saved() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        fill(vm, months = "two")

        vm.save()

        assertThat(vm.state.value.problem).isEqualTo(WarrantyProblem.MONTHS)
        assertThat(vm.state.value.saved).isNull()
    }

    @Test
    fun a_purchase_in_the_future_is_named_as_such() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        fill(vm, purchased = "2030-01-01")

        vm.save()

        assertThat(vm.state.value.problem).isEqualTo(WarrantyProblem.FUTURE_DATE)
    }

    @Test
    fun a_claim_pack_needs_a_complete_warranty_and_is_offered_with_its_path() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.claimPack(labels())
        assertThat(fake.packedWarranties).isEmpty()

        fill(vm)
        vm.save()
        vm.state.first { it.saved != null }
        vm.claimPack(labels())
        val state = vm.state.first { it.claimPackPath != null }

        assertThat(fake.packedWarranties.single().product).isEqualTo("Kettle")
        assertThat(state.claimPackPath).isEqualTo("/shared/claim.zip")
        assertThat(state.packing).isFalse()
    }

    @Test
    fun a_receipt_linked_but_not_yet_saved_is_saved_first_and_is_in_the_claim_pack() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        fill(vm)
        vm.linkDocument(DocumentSlot.RECEIPT, DocumentId("receipt-1"))

        vm.claimPack(labels())
        vm.state.first { it.claimPackPath != null }

        assertThat(fake.packedWarranties.single().receiptDocumentId).isEqualTo(DocumentId("receipt-1"))
    }

    @Test
    fun a_linked_receipt_is_kept_and_closes_the_picker_and_can_be_removed() = runTest {
        val vm = editor()
        vm.state.first { it.loaded }
        vm.openPicker(DocumentSlot.RECEIPT)
        assertThat(vm.state.value.picking).isEqualTo(DocumentSlot.RECEIPT)

        vm.linkDocument(DocumentSlot.RECEIPT, DocumentId("receipt-1"))
        assertThat(vm.state.value.receiptDocumentId).isEqualTo(DocumentId("receipt-1"))
        assertThat(vm.state.value.picking).isNull()

        vm.unlinkDocument(DocumentSlot.RECEIPT)
        assertThat(vm.state.value.receiptDocumentId).isNull()
    }

    @Test
    fun an_existing_warranty_opens_with_its_fields_and_a_delete_can_be_undone() = runTest {
        val saved = warranties.save(WarrantyDraft("Toaster", "T-9", "SN-7", LocalDate.of(2025, 2, 1), 12)).getOrNull()!!
        val vm = editor(id = saved.id.value)

        val loaded = vm.state.first { it.loaded && it.product.isNotEmpty() }
        assertThat(loaded.product).isEqualTo("Toaster")
        assertThat(loaded.months).isEqualTo("12")

        vm.delete()
        vm.state.first { it.deleted != null }
        assertThat(warranties.warranty(saved.id)).isNull()

        vm.undoDelete()
        vm.state.first { it.deleted == null && it.saved != null }
        assertThat(warranties.warranty(saved.id)).isEqualTo(saved)
    }

    @Test
    fun an_unknown_warranty_is_reported_not_found() = runTest {
        val state = editor(id = WarrantyId("gone").value).state.first { it.loaded }

        assertThat(state.problem).isEqualTo(WarrantyProblem.NOT_FOUND)
    }

    @Test
    fun keeping_a_receipt_for_a_warranty_makes_it_the_receipt_and_names_the_product() = runTest {
        val receipt = Document(
            id = DocumentId("receipt-1"),
            title = "Kettle receipt",
            createdAt = Instant.fromEpochMilliseconds(1L),
            updatedAt = Instant.fromEpochMilliseconds(1L),
        )
        val vm = WarrantyEditorViewModel(
            warrantyId = null,
            warranties = warranties,
            documentList = flowOf(listOf(receipt)),
            actions = fake,
            prefillDocumentId = "receipt-1",
            handle = SavedStateHandle(),
            today = { fixture.today },
        )

        val state = vm.state.first { it.loaded }

        assertThat(state.isNew).isTrue()
        assertThat(state.receiptDocumentId).isEqualTo(DocumentId("receipt-1"))
        assertThat(state.product).isEqualTo("Kettle receipt")
    }

    @Test
    fun a_document_no_longer_in_the_library_is_not_linked_by_a_prefill() = runTest {
        val vm = WarrantyEditorViewModel(
            warrantyId = null,
            warranties = warranties,
            documentList = flowOf(emptyList()),
            actions = fake,
            prefillDocumentId = "gone",
            handle = SavedStateHandle(),
            today = { fixture.today },
        )

        val state = vm.state.first { it.loaded }

        assertThat(state.receiptDocumentId).isNull()
        assertThat(state.product).isEmpty()
    }

    /** R11c-011: a form built from a handle that holds what was typed starts with it, after a process death. */
    @Test
    fun a_form_built_from_a_saved_handle_starts_with_what_was_typed() = runTest {
        val handle = SavedStateHandle(
            mapOf(
                WarrantyEditorViewModel.KEY_CHANGED to true,
                WarrantyEditorViewModel.KEY_PRODUCT to "Kettle",
                WarrantyEditorViewModel.KEY_MONTHS to "24",
                WarrantyEditorViewModel.KEY_PICKING to DocumentSlot.PHOTO.name,
            ),
        )

        val state = editor(handle = handle).state.first { it.loaded }

        assertThat(state.product).isEqualTo("Kettle")
        assertThat(state.months).isEqualTo("24")
        assertThat(state.picking).isEqualTo(DocumentSlot.PHOTO)
        assertThat(state.changed).isTrue()
    }

    /** R11c-011: the typed fields in a handle replace the stored warranty's values, and the stored row is kept as it is. */
    @Test
    fun the_typed_fields_in_a_handle_replace_the_stored_values_they_were_typed_over() = runTest {
        val saved = warranties.save(WarrantyDraft("Heater", "H-1", "SN-2", LocalDate.of(2025, 3, 1), 12)).getOrNull()!!
        val handle = SavedStateHandle(
            mapOf(
                WarrantyEditorViewModel.KEY_CHANGED to true,
                WarrantyEditorViewModel.KEY_PRODUCT to "Heater v2",
            ),
        )

        val state = editor(id = saved.id.value, handle = handle).state.first { it.loaded }

        assertThat(state.product).isEqualTo("Heater v2")
        assertThat(state.model).isEqualTo("H-1")
        assertThat(state.saved?.product).isEqualTo("Heater")
    }

    /** R11c-011: what is typed, linked and the open picker are written to the handle as they change, so a process death keeps them. */
    @Test
    fun typed_fields_and_links_are_written_to_the_handle_as_they_change() = runTest {
        val handle = SavedStateHandle()
        val vm = editor(handle = handle)
        vm.state.first { it.loaded }

        vm.onField(WarrantyField.PRODUCT, "Kettle")
        vm.openPicker(DocumentSlot.RECEIPT)
        assertThat(handle.get<String>(WarrantyEditorViewModel.KEY_PICKING)).isEqualTo("RECEIPT")
        vm.linkDocument(DocumentSlot.RECEIPT, DocumentId("receipt-1"))

        assertThat(handle.get<String>(WarrantyEditorViewModel.KEY_PRODUCT)).isEqualTo("Kettle")
        assertThat(handle.get<String>(WarrantyEditorViewModel.KEY_RECEIPT)).isEqualTo("receipt-1")
        assertThat(handle.get<String>(WarrantyEditorViewModel.KEY_PICKING)).isNull()
        assertThat(handle.get<Boolean>(WarrantyEditorViewModel.KEY_CHANGED)).isTrue()
    }

    @Test
    fun a_warranty_already_gone_is_named_as_no_longer_there_and_the_form_keeps_it() = runTest {
        val saved = warranties.save(WarrantyDraft("Heater", "H-1", "SN-2", LocalDate.of(2025, 3, 1), 12)).getOrNull()!!
        val vm = editor(id = saved.id.value)
        vm.state.first { it.loaded && it.product.isNotEmpty() }
        warranties.delete(saved.id)

        vm.delete()
        val state = vm.state.first { it.problem == WarrantyProblem.NOT_FOUND }

        assertThat(state.deleted).isNull()
        assertThat(state.saving).isFalse()
    }
}
