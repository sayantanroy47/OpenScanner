// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.openscanner.core.model.NameSortKey

/**
 * A category of the expense ledger (M2 6.2-03, FR-AI-012, schema 18).
 *
 * [builtInKey] is set for the categories the app starts with, so their names come from resources in the person's language; a
 * category the person made has no key and keeps the name typed. Names are unique, compared without regard to case by the repository.
 */
@Entity(
    tableName = "expense_category",
    indices = [Index(value = ["name"], unique = true)],
)
data class ExpenseCategoryEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "builtInKey") val builtInKey: String?,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "sortOrder", defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
) {
    /** The name's sort key ([NameSortKey], schema 29, A14b-006), kept with the name the same way as `document.sortTitle`. */
    @ColumnInfo(name = "sortKey", defaultValue = "''")
    var sortKey: String = NameSortKey.of(name)
}

/**
 * One line of the expense ledger (M2 6.2-03, FR-AI-012, schema 18).
 *
 * The amount is in minor units of [currency], so a total is an exact integer sum. [occurredOn] is an ISO `yyyy-MM-dd` text: that
 * sorts as a date and a range is a text comparison. A receipt that is deleted leaves its entry, with the document cleared.
 */
@Entity(
    tableName = "expense_entry",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.SET_NULL,
        ),
        ForeignKey(
            entity = ExpenseCategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["occurredOn"]),
        Index(value = ["categoryId"]),
        Index(value = ["documentId"]),
    ],
)
data class ExpenseEntryEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "documentId") val documentId: String?,
    @ColumnInfo(name = "vendor") val vendor: String,
    @ColumnInfo(name = "occurredOn") val occurredOn: String,
    @ColumnInfo(name = "amountMinor") val amountMinor: Long,
    @ColumnInfo(name = "taxMinor") val taxMinor: Long?,
    @ColumnInfo(name = "currency") val currency: String,
    @ColumnInfo(name = "categoryId") val categoryId: String?,
    @ColumnInfo(name = "note") val note: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * A product's warranty (M2 6.2-05, FR-AI-013, schema 18).
 *
 * The expiry is not stored: it is the purchase date plus [months], which the model computes, so a changed date or term can never leave
 * a stale expiry behind. [receiptDocumentId] and [photoDocumentId] are documents of the library; deleting one clears the link.
 */
@Entity(
    tableName = "warranty",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["receiptDocumentId"],
            onDelete = ForeignKey.SET_NULL,
        ),
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["photoDocumentId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["receiptDocumentId"]),
        Index(value = ["photoDocumentId"]),
        Index(value = ["purchasedOn"]),
    ],
)
data class WarrantyEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "product") val product: String,
    @ColumnInfo(name = "model") val model: String,
    @ColumnInfo(name = "serial") val serial: String,
    @ColumnInfo(name = "purchasedOn") val purchasedOn: String,
    @ColumnInfo(name = "months") val months: Int,
    @ColumnInfo(name = "receiptDocumentId") val receiptDocumentId: String?,
    @ColumnInfo(name = "photoDocumentId") val photoDocumentId: String?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * What was read from one document's financial paper (M2 6.2-01, FR-AI-008, FR-AI-009, schema 18): one row per document, and [json] is
 * the whole `FinancialRead`. The table does not look inside, so the read can grow without a migration. The row goes with its document.
 */
@Entity(
    tableName = "financial_read",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class FinancialReadEntity(
    @PrimaryKey @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "json") val json: String,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)
