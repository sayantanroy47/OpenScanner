// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.money

import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.WarrantyDao
import app.openscanner.core.database.WarrantyEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Warranty
import app.openscanner.core.model.WarrantyId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.time.Clock
import kotlin.time.Instant

/** What the person typed for one warranty (FR-AI-013). [months] is the cover's term; [receiptDocumentId] and [photoDocumentId] are optional. */
data class WarrantyDraft(
    val product: String,
    val model: String,
    val serial: String,
    val purchasedOn: LocalDate,
    val months: Int,
    val receiptDocumentId: DocumentId? = null,
    val photoDocumentId: DocumentId? = null,
)

/**
 * The warranty tracker (M2 6.2-05, FR-AI-013).
 *
 * A warranty is stored with its purchase date and term; its expiry is computed from them by [Warranty.expiresOn], so an edit can never
 * leave a stale expiry. A term must be a whole number of months from 1 to [MAX_MONTHS]; a purchase date after today is refused, since a
 * product cannot be bought tomorrow. Delete returns the row for an undo, as the ledger does.
 */
class WarrantyRepository(
    private val warranties: WarrantyDao,
    private val dispatchers: AppDispatchers,
    /** The wall clock; a test passes a fixed one. */
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** The day the purchase date is checked against. */
    private val today: () -> LocalDate = { LocalDate.now() },
) {
    fun observeAll(): Flow<List<Warranty>> = warranties.observeAll().map { rows -> rows.map(WarrantyEntity::toDomain) }

    suspend fun warranty(id: WarrantyId): Warranty? = withContext(dispatchers.io) {
        warranties.byId(id.value)?.toDomain()
    }

    /** Adds a warranty, or changes the one [id] names. The creation time is kept on a change. */
    suspend fun save(draft: WarrantyDraft, id: WarrantyId? = null): OsResult<Warranty> = withContext(dispatchers.io) {
        val problem = validate(draft)
        if (problem != null) return@withContext OsResult.failure(problem)
        val stamp = Instant.fromEpochMilliseconds(now())
        val existing = id?.let { warranties.byId(it.value)?.toDomain() ?: return@withContext OsResult.failure(OsError.NotFound) }
        val warranty = Warranty(
            id = existing?.id ?: Ids.warranty(),
            product = draft.product.trim(),
            model = draft.model.trim(),
            serial = draft.serial.trim(),
            purchasedOn = draft.purchasedOn,
            months = draft.months,
            receiptDocumentId = draft.receiptDocumentId,
            photoDocumentId = draft.photoDocumentId,
            createdAt = existing?.createdAt ?: stamp,
            updatedAt = stamp,
        )
        catchingUnlessCancelled {
            if (existing == null) warranties.insert(warranty.toEntity()) else warranties.update(warranty.toEntity())
        }.fold({ OsResult.success(warranty) }, { OsResult.failure(OsError.Failed("error_warranty_save", it)) })
    }

    /** Removes a warranty and returns the row it had, for an undo. */
    suspend fun delete(id: WarrantyId): OsResult<Warranty> = withContext(dispatchers.io) {
        val row = warranties.byId(id.value)?.toDomain() ?: return@withContext OsResult.failure(OsError.NotFound)
        catchingUnlessCancelled { warranties.delete(id.value) }
            .fold({ OsResult.success(row) }, { OsResult.failure(OsError.Failed("error_warranty_delete", it)) })
    }

    /** Puts back a warranty that [delete] removed, exactly as it was. */
    suspend fun restore(warranty: Warranty): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { warranties.insert(warranty.toEntity()) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_warranty_restore", it)) })
    }

    private fun validate(draft: WarrantyDraft): OsError? = when {
        draft.product.isBlank() -> OsError.Failed("error_warranty_product")
        draft.months !in 1..MAX_MONTHS -> OsError.Failed("error_warranty_term")
        draft.purchasedOn.isAfter(today()) -> OsError.Failed("error_warranty_future_date")
        else -> null
    }

    companion object {
        /** A term of 50 years is the longest a warranty is written for; anything longer is a typing error. */
        const val MAX_MONTHS: Int = 600
    }
}
