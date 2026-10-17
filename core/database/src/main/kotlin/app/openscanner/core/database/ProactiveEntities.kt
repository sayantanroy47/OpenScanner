// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * A date read from a document's text that the person may want to be reminded of, put in a calendar or passed on as a task
 * (M6 6.3, FR-AI-011).
 *
 * One row per kind and date per document. [state] is `SUGGESTED` when it was read and nothing has been done about it,
 * `REMINDER_SET` once the person asked for a reminder (with [reminderAt] when it fires), and `DISMISSED` when the person
 * waved it away. A dismissed row is kept on purpose: a later reading of the same text must not suggest it again.
 */
@Entity(
    tableName = "document_due",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["documentId", "kind", "dueDate"], unique = true)],
)
data class DocumentDueEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "documentId") val documentId: String,
    /** `DueKind.name`: `DUE`, `EXPIRY`, `APPOINTMENT` or `RENEWAL`. */
    @ColumnInfo(name = "kind") val kind: String,
    /** The date as an ISO local date, `yyyy-MM-dd`. */
    @ColumnInfo(name = "dueDate") val dueDate: String,
    /** The text the date was read from, as written. */
    @ColumnInfo(name = "literal") val literal: String,
    @ColumnInfo(name = "pageIndex") val pageIndex: Int,
    @ColumnInfo(name = "confidence") val confidence: Float,
    /** `DueState.name`. */
    @ColumnInfo(name = "state") val state: String,
    /** When the reminder fires, in epoch milliseconds; null until the person asks for one. */
    @ColumnInfo(name = "reminderAt") val reminderAt: Long?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * A request found in a document's text that is not a date: sign, pay, reply, return, bring, call or confirm (M6 6.3, FR-AI-011).
 *
 * One row per request per document. [itemKey] is the request's letters and digits in lower case, which is the key a re-read is merged
 * by. [state] takes the same three values a due date does, and the row goes with its document.
 */
@Entity(
    tableName = "document_action",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["documentId", "itemKey"], unique = true)],
)
data class DocumentActionEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "documentId") val documentId: String,
    /** `ActionKind.name`. */
    @ColumnInfo(name = "kind") val kind: String,
    /** The whole line the request is on, as written. */
    @ColumnInfo(name = "literal") val literal: String,
    @ColumnInfo(name = "itemKey") val itemKey: String,
    @ColumnInfo(name = "pageIndex") val pageIndex: Int,
    @ColumnInfo(name = "confidence") val confidence: Float,
    /** `DueState.name`. */
    @ColumnInfo(name = "state") val state: String,
    @ColumnInfo(name = "reminderAt") val reminderAt: Long?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * The perceptual hash and the blank-page verdict of one page (M6 6.3, FR-AI-016).
 *
 * Written once per page when the document is processed, from the page's render, so duplicate detection and the blank-page
 * warning cost a lookup rather than a decode. The row goes with its page.
 */
@Entity(
    tableName = "page_fingerprint",
    foreignKeys = [
        ForeignKey(
            entity = PageEntity::class,
            parentColumns = ["id"],
            childColumns = ["pageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["documentId"]),
        Index(value = ["pageIndex"]),
    ],
)
data class PageFingerprintEntity(
    @PrimaryKey @ColumnInfo(name = "pageId") val pageId: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "pageIndex") val pageIndex: Int,
    /** A 64-bit difference hash of the page's picture, stored as the signed value SQLite keeps. */
    @ColumnInfo(name = "dhash") val dhash: Long,
    @ColumnInfo(name = "blank") val blank: Boolean,
    @ColumnInfo(name = "computedAt") val computedAt: Long,
)

/**
 * A reference number read from a document's text (an invoice number, a policy number, an order number), normalised to its
 * letters and digits (M6 6.3, FR-AI-015). Two documents that carry the same one are related. Rows go with their document.
 */
@Entity(
    tableName = "document_reference",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["documentId", "value"], unique = true),
        Index(value = ["value"]),
    ],
)
data class DocumentReferenceEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "value") val value: String,
)

/**
 * A link a person made between two documents (M3 6.3, FR-AI-015): an invoice that pays a bill, a warranty for a product, a
 * service visit, an amendment to a contract. The direction is "from is a [kind] of to". Only links the person made are stored;
 * a suggestion becomes a row only when it is accepted. Rows go with either document.
 */
@Entity(
    tableName = "document_link",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["fromDocumentId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["toDocumentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["fromDocumentId", "toDocumentId"], unique = true),
        Index(value = ["toDocumentId"]),
    ],
)
data class DocumentLinkEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "fromDocumentId") val fromDocumentId: String,
    @ColumnInfo(name = "toDocumentId") val toDocumentId: String,
    /** `LinkKind.name`. */
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)
