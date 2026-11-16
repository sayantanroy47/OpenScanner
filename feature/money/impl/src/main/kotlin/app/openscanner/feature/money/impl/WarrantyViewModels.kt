// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.money.WarrantyDraft
import app.openscanner.core.data.money.WarrantyRepository
import app.openscanner.core.domain.money.MoneyUseCases
import app.openscanner.core.domain.money.ReportLabels
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Warranty
import app.openscanner.core.model.WarrantyId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.LocalDate
import java.util.Locale

/** The warranty list: every product, and the one a delete just removed until its undo is taken or dismissed. */
data class WarrantiesUiState(
    val warranties: List<Warranty> = emptyList(),
    val today: LocalDate = LocalDate.now(),
    val lastDeleted: Warranty? = null,
    val loaded: Boolean = false,
    /** True when an undo could not put its warranty back; the screen says so once, then the view model clears it. */
    val restoreFailed: Boolean = false,
    /** True when a delete could not be written, so the warranty is still there; the screen says so once, then the view model clears it. */
    val deleteFailed: Boolean = false,
)

/**
 * The warranty list screen (M2 6.2-05, FR-AI-013). Deletes queue: each keeps its undo until the screen shows and dismisses it,
 * so a second delete never makes the first one permanent without an undo.
 */
class WarrantiesViewModel(
    private val warranties: WarrantyRepository,
    private val today: () -> LocalDate = { LocalDate.now() },
) : ViewModel() {
    private val pendingUndo = MutableStateFlow<List<Warranty>>(emptyList())
    private val restoreFailed = MutableStateFlow(false)
    private val deleteFailed = MutableStateFlow(false)
    private val deleting = HashSet<WarrantyId>()

    val state: StateFlow<WarrantiesUiState> = combine(
        warranties.observeAll(),
        pendingUndo,
        restoreFailed,
        deleteFailed,
    ) { all, deleted, restore, deletion ->
        WarrantiesUiState(
            warranties = all,
            today = today(),
            lastDeleted = deleted.firstOrNull(),
            loaded = true,
            restoreFailed = restore,
            deleteFailed = deletion,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = WarrantiesUiState(today = today()),
    )

    fun delete(warranty: Warranty) {
        // A row whose delete is being written is not asked again: a second tap would find it gone and report a failure.
        if (!deleting.add(warranty.id)) return
        launchGuarded("deleting the warranty failed", onFailure = { deleteFailed.value = true }) {
            try {
                warranties.delete(warranty.id)
                    .onSuccess { row -> pendingUndo.update { it + row } }
                    .onFailure { deleteFailed.value = true }
            } finally {
                deleting.remove(warranty.id)
            }
        }
    }

    /** The screen has shown that a delete failed, so the notice is not shown again. */
    fun acknowledgeDeleteFailure() {
        deleteFailed.value = false
    }

    /**
     * Puts back the oldest delete whose undo is offered, and moves on to the next one. When the row cannot be written back, the warranty
     * stays deleted and [WarrantiesUiState.restoreFailed] tells the screen.
     */
    fun undoDelete() {
        val row = pendingUndo.value.firstOrNull() ?: return
        launchGuarded("restoring the warranty failed", onFailure = { restoreFailed.value = true }) {
            try {
                warranties.restore(row).onFailure { restoreFailed.value = true }
            } finally {
                pendingUndo.update { list -> list.filterNot { it.id == row.id } }
            }
        }
    }

    /** The screen has shown that an undo failed, so the notice is not shown again. */
    fun acknowledgeRestoreFailure() {
        restoreFailed.value = false
    }

    /** The undo of the oldest delete was not taken in time: that delete stands, and the next queued one is offered. */
    fun dismissUndo() {
        pendingUndo.update { it.drop(1) }
    }

    private companion object {
        const val STOP_TIMEOUT_MS: Long = 5_000
    }
}

/** The fields of a warranty the form edits. */
enum class WarrantyField { PRODUCT, MODEL, SERIAL, PURCHASED_ON, MONTHS }

/** Why a warranty cannot be saved, or why the claim pack could not be made. */
enum class WarrantyProblem { PRODUCT, PURCHASED_ON, FUTURE_DATE, MONTHS, NOT_FOUND, STORAGE, PACK, RESTORE, DELETE }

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
    /** True while a save or a delete is being written, so a second tap does not write a second warranty or remove it twice. */
    val saving: Boolean = false,
    val problem: WarrantyProblem? = null,
    /** The claim pack written to the share folder, ready to share. */
    val claimPackPath: String? = null,
    val packing: Boolean = false,
    /** Which document slot the document picker is filling, or null when it is closed. */
    val picking: DocumentSlot? = null,
    val documents: List<Document> = emptyList(),
    val loaded: Boolean = false,
    /** True once a field or a linked document has changed, so leaving the form asks before it discards the change (A12c-216). */
    val changed: Boolean = false,
    /** How many saves have succeeded; the screen says Saved when it moves on (A12c-215). */
    val saveCount: Int = 0,
    /** The day the expiry is judged on, read from the ViewModel's clock so the screen and the list agree. */
    val today: LocalDate = LocalDate.now(),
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
    /**
     * The document a new warranty is kept for ("Keep for a warranty"): it becomes the warranty's receipt, and its title the product's
     * name. Ignored for a warranty that already exists, and for a document no longer in the library.
     */
    private val prefillDocumentId: String? = null,
    /**
     * The form's saved state: what was typed and linked, and the picker that was open, are kept in it on each change and read back when the
     * form opens, so a process death does not empty the form (R11c-011).
     */
    private val handle: SavedStateHandle,
    private val today: () -> LocalDate = { LocalDate.now() },
    /** The locale the purchase date is shown and typed in (A12c-212). */
    private val locale: Locale = Locale.getDefault(),
) : ViewModel() {
    private val form = MutableStateFlow(WarrantyFormState())
    val state: StateFlow<WarrantyFormState> = form.asStateFlow()

    init {
        // A store that throws while the form opens shows the storage message with the form open (A12d-005).
        launchGuarded("the warranty form failed to open", onFailure = {
            form.update { it.copy(loaded = true, problem = WarrantyProblem.STORAGE) }
        }) {
            form.update { it.copy(today = today()) }
            launchGuarded("the document list failed", onFailure = {}) {
                documentList.collect { list -> form.update { it.copy(documents = list) } }
            }
            val id = warrantyId?.let { WarrantyId(it) }
            if (id == null) {
                val prefill = prefillDocumentId?.let { DocumentId(it) }
                val document = prefill?.let { wanted -> documentList.first().firstOrNull { it.id == wanted } }
                form.update {
                    it.copy(
                        loaded = true,
                        purchasedOn = MoneyFormat.dateText(today(), locale),
                        receiptDocumentId = document?.id,
                        product = document?.title.orEmpty(),
                    ).withSaved()
                }
            } else {
                val row = warranties.warranty(id)
                form.update { current ->
                    if (row == null) {
                        current.copy(loaded = true, problem = WarrantyProblem.NOT_FOUND)
                    } else {
                        current.copy(loaded = true).withWarranty(row).withSaved()
                    }
                }
            }
        }
    }

    /**
     * The form as it was before a process death, when the handle holds a change: the typed fields, the linked documents and the open picker
     * replace what the store or the prefill gave. A form with no change in the handle is left as the store has it.
     */
    private fun WarrantyFormState.withSaved(): WarrantyFormState {
        if (handle.get<Boolean>(KEY_CHANGED) != true) return this
        return copy(
            product = handle.get<String>(KEY_PRODUCT) ?: product,
            model = handle.get<String>(KEY_MODEL) ?: model,
            serial = handle.get<String>(KEY_SERIAL) ?: serial,
            purchasedOn = handle.get<String>(KEY_PURCHASED_ON) ?: purchasedOn,
            months = handle.get<String>(KEY_MONTHS) ?: months,
            receiptDocumentId =
                if (handle.contains(KEY_RECEIPT)) handle.get<String>(KEY_RECEIPT)?.let { DocumentId(it) } else receiptDocumentId,
            photoDocumentId = if (handle.contains(KEY_PHOTO)) handle.get<String>(KEY_PHOTO)?.let { DocumentId(it) } else photoDocumentId,
            picking = handle.get<String>(KEY_PICKING)?.let { name -> DocumentSlot.entries.firstOrNull { it.name == name } },
            changed = true,
        )
    }

    fun onField(field: WarrantyField, value: String) {
        handle[fieldKey(field)] = value
        handle[KEY_CHANGED] = true
        form.update { current ->
            when (field) {
                WarrantyField.PRODUCT -> current.copy(product = value)
                WarrantyField.MODEL -> current.copy(model = value)
                WarrantyField.SERIAL -> current.copy(serial = value)
                WarrantyField.PURCHASED_ON -> current.copy(purchasedOn = value)
                WarrantyField.MONTHS -> current.copy(months = value)
            }.copy(problem = null, changed = true)
        }
    }

    fun openPicker(slot: DocumentSlot?) {
        handle[KEY_PICKING] = slot?.name
        form.update { it.copy(picking = slot) }
    }

    /** Links the chosen document to [slot] and closes the picker. */
    fun linkDocument(slot: DocumentSlot, id: DocumentId) {
        handle[linkKey(slot)] = id.value
        handle[KEY_PICKING] = null
        handle[KEY_CHANGED] = true
        form.update { current ->
            when (slot) {
                DocumentSlot.RECEIPT -> current.copy(receiptDocumentId = id, picking = null, changed = true)
                DocumentSlot.PHOTO -> current.copy(photoDocumentId = id, picking = null, changed = true)
            }
        }
    }

    fun unlinkDocument(slot: DocumentSlot) {
        handle[linkKey(slot)] = null
        handle[KEY_CHANGED] = true
        form.update { current ->
            when (slot) {
                DocumentSlot.RECEIPT -> current.copy(receiptDocumentId = null, changed = true)
                DocumentSlot.PHOTO -> current.copy(photoDocumentId = null, changed = true)
            }
        }
    }

    private fun fieldKey(field: WarrantyField): String = when (field) {
        WarrantyField.PRODUCT -> KEY_PRODUCT
        WarrantyField.MODEL -> KEY_MODEL
        WarrantyField.SERIAL -> KEY_SERIAL
        WarrantyField.PURCHASED_ON -> KEY_PURCHASED_ON
        WarrantyField.MONTHS -> KEY_MONTHS
    }

    private fun linkKey(slot: DocumentSlot): String = when (slot) {
        DocumentSlot.RECEIPT -> KEY_RECEIPT
        DocumentSlot.PHOTO -> KEY_PHOTO
    }

    fun save() {
        val current = form.value
        val purchased = MoneyFormat.parseDate(current.purchasedOn, locale) ?: return fail(WarrantyProblem.PURCHASED_ON)
        val months = current.months.trim().toIntOrNull() ?: return fail(WarrantyProblem.MONTHS)
        // A new warranty has no id until its write returns, so a second tap in that gap would write a second one.
        if (current.saving) return
        val draft = draftOf(current, purchased, months)
        form.update { it.copy(saving = true) }
        launchGuarded(
            "saving the warranty failed",
            onFailure = { form.update { it.copy(saving = false, problem = WarrantyProblem.STORAGE) } },
        ) {
            val result: OsResult<Warranty> = warranties.save(draft, current.warrantyId)
            result.fold(
                onSuccess = { row ->
                    // What is kept is the store's now, so the handle no longer holds a change to restore.
                    handle[KEY_CHANGED] = false
                    form.update {
                        it.withWarranty(row).copy(problem = null, saving = false, changed = false, saveCount = it.saveCount + 1)
                    }
                },
                onFailure = { error ->
                    form.update { it.copy(saving = false) }
                    fail(problemOf(error))
                },
            )
        }
    }

    fun delete() {
        val current = form.value
        val id = current.warrantyId ?: return
        // A save or a delete already in flight owns the form, so a second tap does not ask the store for the warranty again.
        if (current.saving || current.deleted != null) return
        form.update { it.copy(saving = true) }
        launchGuarded(
            "deleting the warranty failed",
            onFailure = { form.update { it.copy(saving = false, problem = WarrantyProblem.DELETE) } },
        ) {
            warranties.delete(id).fold(
                onSuccess = { row -> form.update { it.copy(deleted = row, saved = null, saving = false) } },
                onFailure = { error ->
                    form.update { it.copy(saving = false) }
                    fail(if (error == OsError.NotFound) WarrantyProblem.NOT_FOUND else WarrantyProblem.DELETE)
                },
            )
        }
    }

    /**
     * Puts the deleted warranty back. When the row cannot be written back, the form keeps what it held as a new, unsaved warranty and
     * says so, so the person sees that the warranty is gone and a Save writes it again.
     */
    fun undoDelete() {
        val row = form.value.deleted ?: return
        launchGuarded(
            "restoring the warranty failed",
            onFailure = { form.update { it.copy(deleted = null, warrantyId = null, saved = null, problem = WarrantyProblem.RESTORE) } },
        ) {
            warranties.restore(row).fold(
                onSuccess = { form.update { it.withWarranty(row).copy(deleted = null) } },
                onFailure = {
                    form.update { it.copy(deleted = null, warrantyId = null, saved = null, problem = WarrantyProblem.RESTORE) }
                },
            )
        }
    }

    /** Writes the claim pack of the warranty as it is on the screen. The row is saved first, so a link chosen but not yet saved is in the pack. */
    fun claimPack(labels: ReportLabels) {
        val current = form.value
        // A pack already being written owns the form: a second tap would write a second pack and a second copy of the warranty's row.
        if (current.packing) return
        val purchased = MoneyFormat.parseDate(current.purchasedOn, locale) ?: return fail(WarrantyProblem.PURCHASED_ON)
        val months = current.months.trim().toIntOrNull() ?: return fail(WarrantyProblem.MONTHS)
        form.update { it.copy(packing = true, claimPackPath = null, problem = null) }
        launchGuarded("the claim pack failed", onFailure = { form.update { it.copy(packing = false, problem = WarrantyProblem.PACK) } }) {
            val result: OsResult<Warranty> = warranties.save(draftOf(current, purchased, months), current.warrantyId)
            val row = result.getOrNull()
            if (row == null) {
                val problem = result.errorOrNull()?.let { problemOf(it) } ?: WarrantyProblem.PACK
                form.update { it.copy(packing = false, problem = problem) }
                return@launchGuarded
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

    companion object {
        /** The keys the form's typed state is kept under in its saved-state handle (R11c-011). */
        internal const val KEY_PRODUCT: String = "warranty.product"
        internal const val KEY_MODEL: String = "warranty.model"
        internal const val KEY_SERIAL: String = "warranty.serial"
        internal const val KEY_PURCHASED_ON: String = "warranty.purchasedOn"
        internal const val KEY_MONTHS: String = "warranty.months"
        internal const val KEY_RECEIPT: String = "warranty.receipt"
        internal const val KEY_PHOTO: String = "warranty.photo"
        internal const val KEY_PICKING: String = "warranty.picking"
        internal const val KEY_CHANGED: String = "warranty.changed"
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
        purchasedOn = MoneyFormat.dateText(row.purchasedOn, locale),
        months = row.months.toString(),
        receiptDocumentId = row.receiptDocumentId,
        photoDocumentId = row.photoDocumentId,
        saved = row,
    )
}
