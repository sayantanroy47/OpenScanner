// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import kotlinx.coroutines.flow.Flow
import app.openscanner.core.data.money.WarrantyDraft
import app.openscanner.core.data.money.WarrantyRepository
import app.openscanner.core.domain.money.MoneyUseCases
import app.openscanner.core.domain.money.ReportLabels
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Warranty
import app.openscanner.core.model.WarrantyId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

/** The warranty list: every product, and the one a delete just removed until its undo is taken or dismissed. */
data class WarrantiesUiState(
    val warranties: List<Warranty> = emptyList(),
    val today: LocalDate = LocalDate.now(),
    val lastDeleted: Warranty? = null,
    val loaded: Boolean = false,
)

/** The warranty list screen (M2 6.2-05, FR-AI-013). */
class WarrantiesViewModel(
    private val warranties: WarrantyRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val lastDeleted = MutableStateFlow<Warranty?>(null)

    val state: StateFlow<WarrantiesUiState> = combine(warranties.observeAll(), lastDeleted) { all, deleted ->
        WarrantiesUiState(warranties = all, today = today(), lastDeleted = deleted, loaded = true)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = WarrantiesUiState(today = today()),
    )

    fun delete(warranty: Warranty) {
        viewModelScope.launch {
            warranties.delete(warranty.id).onSuccess { lastDeleted.value = it }
        }
    }

    fun undoDelete() {
        val row = lastDeleted.value ?: return
        viewModelScope.launch {
            warranties.restore(row)
            lastDeleted.value = null
        }
    }

    fun dismissUndo() {
        lastDeleted.value = null
    }

    private companion object {
        const val STOP_TIMEOUT_MS: Long = 5_000
    }
}

/** The fields of a warranty the form edits. */
enum class WarrantyField { PRODUCT, MODEL, SERIAL, PURCHASED_ON, MONTHS }

/** Why a warranty cannot be saved, or why the claim pack could not be made. */
enum class WarrantyProblem { PRODUCT, PURCHASED_ON, FUTURE_DATE, MONTHS, NOT_FOUND, STORAGE, PACK }

/** The warranty form: what the fields hold, the documents linked to it, the saved warranty, and what is wrong. */
data class WarrantyFormState(
    val warrantyId: WarrantyId? = null,
    val product: String = "",
    val model: String = "",
    val serial: String = "",
    val purchasedOn: String = "",
    val months: String = "",
    val receiptDocumentId: DocumentId? = null,
    val photoDocumentId: DocumentId? = null,
    /** The warranty as stored, once it is; its expiry is worked out from it. */
    val saved: Warranty? = null,
    val deleted: Warranty? = null,
    val problem: WarrantyProblem? = null,
    /** The claim pack written to the share folder, ready to share. */
    val claimPackPath: String? = null,
    val packing: Boolean = false,
    /** Which document slot the document picker is filling, or null when it is closed. */
    val picking: DocumentSlot? = null,
    val documents: List<Document> = emptyList(),
    val loaded: Boolean = false,
) {
    val isNew: Boolean get() = warrantyId == null
}

/** The two links a warranty holds to the library. */
enum class DocumentSlot { RECEIPT, PHOTO }

/**
 * The warranty form (M2 6.2-05, FR-AI-013): add a product, or change one. The expiry is shown once the warranty is saved, computed from
 * the purchase date and the term. The receipt and the photograph are links to documents in the library, chosen from a list, never
 * created here. The claim pack is written only when the person asks for it.
 */
class WarrantyEditorViewModel(
    private val warrantyId: String?,
    private val warranties: WarrantyRepository,
    private val documentList: Flow<List<Document>>,
    private val actions: MoneyUseCases,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val form = MutableStateFlow(WarrantyFormState())
    val state: StateFlow<WarrantyFormState> = form.asStateFlow()

    init {
        viewModelScope.launch {
            launch {
                documentList.collect { list -> form.update { it.copy(documents = list) } }
            }
            val id = warrantyId?.let { WarrantyId(it) }
            if (id == null) {
                form.update { it.copy(loaded = true, purchasedOn = today().toString()) }
            } else {
                val row = warranties.warranty(id)
                form.update { current ->
                    if (row == null) {
                        current.copy(loaded = true, problem = WarrantyProblem.NOT_FOUND)
                    } else {
                        current.copy(loaded = true).withWarranty(row)
                    }
                }
            }
        }
    }

    fun onField(field: WarrantyField, value: String) {
        form.update { current ->
            when (field) {
                WarrantyField.PRODUCT -> current.copy(product = value)
                WarrantyField.MODEL -> current.copy(model = value)
                WarrantyField.SERIAL -> current.copy(serial = value)
                WarrantyField.PURCHASED_ON -> current.copy(purchasedOn = value)
                WarrantyField.MONTHS -> current.copy(months = value)
            }.copy(problem = null)
        }
    }

    fun openPicker(slot: DocumentSlot?) {
        form.update { it.copy(picking = slot) }
    }

    /** Links the chosen document to [slot] and closes the picker. */
    fun linkDocument(slot: DocumentSlot, id: DocumentId) {
        form.update { current ->
            when (slot) {
                DocumentSlot.RECEIPT -> current.copy(receiptDocumentId = id, picking = null)
                DocumentSlot.PHOTO -> current.copy(photoDocumentId = id, picking = null)
            }
        }
    }

    fun unlinkDocument(slot: DocumentSlot) {
        form.update { current ->
            when (slot) {
                DocumentSlot.RECEIPT -> current.copy(receiptDocumentId = null)
                DocumentSlot.PHOTO -> current.copy(photoDocumentId = null)
            }
        }
    }

    fun save() {
        val current = form.value
        val purchased = MoneyFormat.parseDate(current.purchasedOn) ?: return fail(WarrantyProblem.PURCHASED_ON)
        val months = current.months.trim().toIntOrNull() ?: return fail(WarrantyProblem.MONTHS)
        val draft = draftOf(current, purchased, months)
        viewModelScope.launch {
            val result: OsResult<Warranty> = warranties.save(draft, current.warrantyId)
            result.fold(
                onSuccess = { row -> form.update { it.withWarranty(row).copy(problem = null) } },
                onFailure = { error -> fail(problemOf(error)) },
            )
        }
    }

    fun delete() {
        val id = form.value.warrantyId ?: return
        viewModelScope.launch {
            warranties.delete(id).onSuccess { row -> form.update { it.copy(deleted = row, saved = null) } }
        }
    }

    fun undoDelete() {
        val row = form.value.deleted ?: return
        viewModelScope.launch {
            warranties.restore(row)
            form.update { it.withWarranty(row).copy(deleted = null) }
        }
    }

    /** Writes the claim pack of the warranty as it is on the screen. The row is saved first, so a link chosen but not yet saved is in the pack. */
    fun claimPack(labels: ReportLabels) {
        val current = form.value
        val purchased = MoneyFormat.parseDate(current.purchasedOn) ?: return fail(WarrantyProblem.PURCHASED_ON)
        val months = current.months.trim().toIntOrNull() ?: return fail(WarrantyProblem.MONTHS)
        form.update { it.copy(packing = true, claimPackPath = null, problem = null) }
        viewModelScope.launch {
            val result: OsResult<Warranty> = warranties.save(draftOf(current, purchased, months), current.warrantyId)
            val row = result.getOrNull()
            if (row == null) {
                val problem = result.errorOrNull()?.let { problemOf(it) } ?: WarrantyProblem.PACK
                form.update { it.copy(packing = false, problem = problem) }
                return@launch
            }
            form.update { it.withWarranty(row) }
            val packed = actions.claimPack(row, labels)
            packed.fold(
                onSuccess = { path -> form.update { it.copy(packing = false, claimPackPath = path) } },
                onFailure = { form.update { it.copy(packing = false, problem = WarrantyProblem.PACK) } },
            )
        }
    }

    private fun draftOf(current: WarrantyFormState, purchased: LocalDate, months: Int): WarrantyDraft = WarrantyDraft(
        product = current.product,
        model = current.model,
        serial = current.serial,
        purchasedOn = purchased,
        months = months,
        receiptDocumentId = current.receiptDocumentId,
        photoDocumentId = current.photoDocumentId,
    )

    fun dismissPack() {
        form.update { it.copy(claimPackPath = null) }
    }

    private fun fail(problem: WarrantyProblem) {
        form.update { it.copy(problem = problem) }
    }

    private fun problemOf(error: OsError): WarrantyProblem = when (error) {
        is OsError.Failed -> when (error.messageKey) {
            "error_warranty_product" -> WarrantyProblem.PRODUCT
            "error_warranty_term" -> WarrantyProblem.MONTHS
            "error_warranty_future_date" -> WarrantyProblem.FUTURE_DATE
            else -> WarrantyProblem.STORAGE
        }
        OsError.NotFound -> WarrantyProblem.NOT_FOUND
        else -> WarrantyProblem.STORAGE
    }

    private fun WarrantyFormState.withWarranty(row: Warranty): WarrantyFormState = copy(
        warrantyId = row.id,
        product = row.product,
        model = row.model,
        serial = row.serial,
        purchasedOn = row.purchasedOn.toString(),
        months = row.months.toString(),
        receiptDocumentId = row.receiptDocumentId,
        photoDocumentId = row.photoDocumentId,
        saved = row,
    )
}
