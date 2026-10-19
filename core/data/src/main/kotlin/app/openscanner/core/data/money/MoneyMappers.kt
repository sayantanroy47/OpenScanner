// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.money

import app.openscanner.core.database.ExpenseCategoryEntity
import app.openscanner.core.database.ExpenseEntryEntity
import app.openscanner.core.database.WarrantyEntity
import app.openscanner.core.model.BuiltInExpenseCategories
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.model.ExpenseId
import app.openscanner.core.model.Warranty
import app.openscanner.core.model.WarrantyId
import java.time.LocalDate
import kotlin.time.Instant

/** The English names the built-in categories are stored with. The screens show the person's language; these are the fallback. */
internal val BUILT_IN_NAMES: Map<String, String> = mapOf(
    BuiltInExpenseCategories.TRAVEL to "Travel",
    BuiltInExpenseCategories.MEALS to "Meals",
    BuiltInExpenseCategories.OFFICE to "Office",
    BuiltInExpenseCategories.UTILITIES to "Utilities",
    BuiltInExpenseCategories.HEALTH to "Health",
    BuiltInExpenseCategories.OTHER to "Other",
)

internal fun ExpenseCategoryEntity.toDomain(): ExpenseCategory = ExpenseCategory(
    id = ExpenseCategoryId(id),
    builtInKey = builtInKey,
    name = name,
)

internal fun ExpenseEntryEntity.toDomain(): ExpenseEntry = ExpenseEntry(
    id = ExpenseId(id),
    documentId = documentId?.let { DocumentId(it) },
    vendor = vendor,
    occurredOn = LocalDate.parse(occurredOn),
    amountMinor = amountMinor,
    taxMinor = taxMinor,
    currency = currency,
    categoryId = categoryId?.let { ExpenseCategoryId(it) },
    note = note,
    createdAt = Instant.fromEpochMilliseconds(createdAt),
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
)

internal fun ExpenseEntry.toEntity(): ExpenseEntryEntity = ExpenseEntryEntity(
    id = id.value,
    documentId = documentId?.value,
    vendor = vendor,
    occurredOn = occurredOn.toString(),
    amountMinor = amountMinor,
    taxMinor = taxMinor,
    currency = currency,
    categoryId = categoryId?.value,
    note = note,
    createdAt = createdAt.toEpochMilliseconds(),
    updatedAt = updatedAt.toEpochMilliseconds(),
)

internal fun WarrantyEntity.toDomain(): Warranty = Warranty(
    id = WarrantyId(id),
    product = product,
    model = model,
    serial = serial,
    purchasedOn = LocalDate.parse(purchasedOn),
    months = months,
    receiptDocumentId = receiptDocumentId?.let { DocumentId(it) },
    photoDocumentId = photoDocumentId?.let { DocumentId(it) },
    createdAt = Instant.fromEpochMilliseconds(createdAt),
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
)

internal fun Warranty.toEntity(): WarrantyEntity = WarrantyEntity(
    id = id.value,
    product = product,
    model = model,
    serial = serial,
    purchasedOn = purchasedOn.toString(),
    months = months,
    receiptDocumentId = receiptDocumentId?.value,
    photoDocumentId = photoDocumentId?.value,
    createdAt = createdAt.toEpochMilliseconds(),
    updatedAt = updatedAt.toEpochMilliseconds(),
)
