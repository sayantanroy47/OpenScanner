// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.money

import app.openscanner.core.common.OsError
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.WarrantyId
import app.openscanner.core.testing.FakeMoneyStore
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDate
import kotlin.time.Instant

/** M2 6.2-05, FR-AI-013: the warranty tracker's terms, the expiry they give, and an undo that puts a warranty back. */
class WarrantyRepositoryTest {
    private val today = LocalDate.of(2026, 10, 17)
    private val store = FakeMoneyStore()
    private var clock = 10L
    private val repository = WarrantyRepository(
        warranties = store.warranties,
        dispatchers = TestDispatchers(eager = true),
        now = { clock },
        today = { today },
    )

    private fun draft(
        product: String = "Kettle",
        purchased: LocalDate = LocalDate.of(2025, 1, 15),
        months: Int = 24,
        receipt: DocumentId? = null,
        photo: DocumentId? = null,
    ) = WarrantyDraft(
        product = product,
        model = "K-2",
        serial = "SN-1",
        purchasedOn = purchased,
        months = months,
        receiptDocumentId = receipt,
        photoDocumentId = photo,
    )

    @Test
    fun a_warranty_is_saved_and_its_expiry_is_the_last_day_of_its_term() = runTest {
        val saved = repository.save(draft(purchased = LocalDate.of(2025, 1, 15), months = 24)).getOrNull()!!

        assertThat(saved.expiresOn).isEqualTo(LocalDate.of(2027, 1, 14))
        assertThat(repository.warranty(saved.id)).isEqualTo(saved)
    }

    @Test
    fun a_term_of_zero_months_or_more_than_six_hundred_is_refused() = runTest {
        assertThat(repository.save(draft(months = 0)).errorOrNull()).isEqualTo(OsError.Failed("error_warranty_term"))
        assertThat(repository.save(draft(months = 601)).errorOrNull()).isEqualTo(OsError.Failed("error_warranty_term"))
        assertThat(repository.save(draft(months = 600)).isSuccess).isTrue()
    }

    @Test
    fun a_product_without_a_name_is_refused() = runTest {
        assertThat(repository.save(draft(product = "  ")).errorOrNull()).isEqualTo(OsError.Failed("error_warranty_product"))
    }

    @Test
    fun a_purchase_after_today_is_refused() = runTest {
        assertThat(repository.save(draft(purchased = today.plusDays(1))).errorOrNull())
            .isEqualTo(OsError.Failed("error_warranty_future_date"))
    }

    @Test
    fun a_purchase_today_is_allowed() = runTest {
        assertThat(repository.save(draft(purchased = today)).isSuccess).isTrue()
    }

    @Test
    fun a_change_keeps_the_id_and_the_creation_time_and_takes_the_new_values() = runTest {
        clock = 10L
        val first = repository.save(draft(product = "Kettle")).getOrNull()!!
        clock = 20L

        val changed = repository.save(draft(product = "Kettle XL", months = 36), first.id).getOrNull()!!

        assertThat(changed.id).isEqualTo(first.id)
        assertThat(changed.product).isEqualTo("Kettle XL")
        assertThat(changed.months).isEqualTo(36)
        assertThat(changed.createdAt).isEqualTo(first.createdAt)
        assertThat(changed.updatedAt).isEqualTo(Instant.fromEpochMilliseconds(20L))
    }

    @Test
    fun changing_a_warranty_that_is_not_there_is_not_found() = runTest {
        assertThat(repository.save(draft(), WarrantyId("gone")).errorOrNull()).isEqualTo(OsError.NotFound)
    }

    @Test
    fun the_linked_receipt_and_photo_are_kept_with_the_warranty() = runTest {
        val saved = repository.save(draft(receipt = DocumentId("r"), photo = DocumentId("p"))).getOrNull()!!

        assertThat(repository.warranty(saved.id)!!.receiptDocumentId).isEqualTo(DocumentId("r"))
        assertThat(repository.warranty(saved.id)!!.photoDocumentId).isEqualTo(DocumentId("p"))
    }

    @Test
    fun an_undone_delete_puts_back_exactly_the_warranty_that_was_removed() = runTest {
        val saved = repository.save(draft()).getOrNull()!!

        val removed = repository.delete(saved.id).getOrNull()!!
        assertThat(repository.warranty(saved.id)).isNull()

        repository.restore(removed)
        assertThat(repository.warranty(saved.id)).isEqualTo(saved)
    }

    @Test
    fun the_list_is_newest_purchase_first() = runTest {
        repository.save(draft(product = "Old", purchased = LocalDate.of(2024, 5, 1))).getOrNull()
        repository.save(draft(product = "New", purchased = LocalDate.of(2026, 2, 1))).getOrNull()

        assertThat(repository.observeAll().first().map { it.product }).containsExactly("New", "Old").inOrder()
    }
}
