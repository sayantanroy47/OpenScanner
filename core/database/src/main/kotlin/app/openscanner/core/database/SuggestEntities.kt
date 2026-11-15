// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.openscanner.core.model.NameSortKey

/**
 * A proposal the app made that the person has not accepted yet (M6 6.1-01, FR-AI-002, schema 18).
 *
 * Every AI result below the auto-apply threshold lands here instead of being applied. [id] is derived from the document, the
 * kind and the value, so proposing the same thing twice keeps one row: a suggestion the person rejected stays rejected rather than
 * coming back on the next run. [status] is `PENDING`, `ACCEPTED` or `REJECTED`; only pending rows are shown in the inbox.
 *
 * The evidence is kept with the row: the page and box the value was read from (the source crop), the confidence and the reason in
 * plain words. [targetId] names the object an accepted suggestion attaches to (a folder, a tag, a correspondent or a custom field).
 * There is no foreign key on [pageId]: a page that is later removed leaves its suggestion with no crop, not a broken row.
 */
@Entity(
    tableName = "suggestion",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["documentId"]),
        Index(value = ["status"]),
    ],
)
data class SuggestionEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    /** The suggestion kind id, for example `NAME`, `DATE`, `ISSUER`, `TITLE`, `FOLDER`, `TAG`, `TYPE`, `CORRESPONDENT` or `FIELD:<id>`. */
    @ColumnInfo(name = "kind") val kind: String,
    /** What the suggestion proposes, as text: a name, an ISO date, a folder name and so on. */
    @ColumnInfo(name = "value") val value: String,
    /** The folder, tag, correspondent, type or custom field the value attaches to, or null when there is none. */
    @ColumnInfo(name = "targetId") val targetId: String?,
    @ColumnInfo(name = "confidence") val confidence: Float,
    /** The reason in plain words, as the inbox shows it. */
    @ColumnInfo(name = "reason") val reason: String,
    @ColumnInfo(name = "pageId") val pageId: String?,
    @ColumnInfo(name = "pageIndex") val pageIndex: Int?,
    @ColumnInfo(name = "boxLeft") val boxLeft: Float?,
    @ColumnInfo(name = "boxTop") val boxTop: Float?,
    @ColumnInfo(name = "boxRight") val boxRight: Float?,
    @ColumnInfo(name = "boxBottom") val boxBottom: Float?,
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "resolvedAt") val resolvedAt: Long?,
)

/**
 * One change the app made to a document on its own or on the person's accept (M6 6.1-02, NFR-AI-003, schema 18).
 *
 * Every AI change is a row, whether it was applied automatically or accepted from the inbox. [oldValue] is what the document had
 * before (empty when nothing), and undo writes it back. [undoneAt] is set once that has happened, so the history keeps the record.
 */
@Entity(
    tableName = "ai_change",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    // createdAt since schema 31 (R14c-017): the history lists the newest changes, and its rows are never deleted.
    indices = [Index(value = ["documentId"]), Index(value = ["createdAt"])],
)
data class AiChangeEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "kind") val kind: String,
    /** `AUTO` when the app applied it, `ACCEPTED` when the person accepted a suggestion. */
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "oldValue") val oldValue: String,
    @ColumnInfo(name = "newValue") val newValue: String,
    @ColumnInfo(name = "suggestionId") val suggestionId: String?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "undoneAt") val undoneAt: Long?,
)

/**
 * The example the personal classifier learns from (M6 6.1-03, FR-AI-005): what the person filed a document under, and the words
 * the document was made of when they did (schema 18). One row per document and label kind, so filing a document again replaces its
 * example instead of counting it twice. [tokens] is the space-separated token list the tokenizer produced.
 */
@Entity(
    tableName = "classifier_example",
    primaryKeys = ["documentId", "labelKind"],
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["labelKind"])],
)
data class ClassifierExampleEntity(
    @ColumnInfo(name = "documentId") val documentId: String,
    /** `FOLDER`, `TAG`, `TYPE` or `CORRESPONDENT`. */
    @ColumnInfo(name = "labelKind") val labelKind: String,
    @ColumnInfo(name = "label") val label: String,
    @ColumnInfo(name = "tokens") val tokens: String,
    @ColumnInfo(name = "learnedAt") val learnedAt: Long,
)

/**
 * A correspondent: the person or firm a document comes from (M6 6.1-04, FR-AI-006, schema 18). [key] is the normalised name the
 * repository matches on, so "Acme Ltd" and "ACME Limited" are one correspondent. [taxId] and [iban] are kept when they were read.
 */
@Entity(
    tableName = "correspondent",
    indices = [Index(value = ["matchKey"], unique = true)],
)
data class CorrespondentEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "matchKey") val matchKey: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "taxId") val taxId: String?,
    @ColumnInfo(name = "iban") val iban: String?,
    /**
     * The perceptual hash of the letterhead of the correspondent's documents, a 64-bit difference hash (M6 6.1-04, FR-AI-006). Null
     * until a document from the correspondent has been read with a page image. Compared by Hamming distance, never by equality.
     */
    @ColumnInfo(name = "logoHash") val logoHash: Long? = null,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
) {
    /** The name's sort key ([NameSortKey], schema 29, A14b-006), kept with the name the same way as `document.sortTitle`. */
    @ColumnInfo(name = "sortKey", defaultValue = "''")
    var sortKey: String = NameSortKey.of(name)
}

/**
 * A custom typed field the person defined for one document type (M6 6.1-05, FR-AI-007, schema 18). [docType] is a
 * `DocumentType` id. [kind] is `TEXT`, `NUMBER`, `DATE`, `MONEY` or `CHOICE`; [choices] holds the options of a choice field, one per
 * line, and is empty for the other kinds.
 */
@Entity(
    tableName = "custom_field_def",
    indices = [Index(value = ["docType"])],
)
data class CustomFieldDefEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "docType") val docType: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "choices") val choices: String = "",
    @ColumnInfo(name = "sortOrder", defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
) {
    /** The name's sort key ([NameSortKey], schema 29, A14b-006), kept with the name the same way as `document.sortTitle`. */
    @ColumnInfo(name = "sortKey", defaultValue = "''")
    var sortKey: String = NameSortKey.of(name)
}

/**
 * The value of one custom field on one document (M6 6.1-05, schema 18). [source] is `PERSON` when the person typed or accepted it and
 * `AUTO` when it was filled from the text; a row goes with its document or its field definition.
 */
@Entity(
    tableName = "custom_field_value",
    primaryKeys = ["documentId", "fieldId"],
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = CustomFieldDefEntity::class,
            parentColumns = ["id"],
            childColumns = ["fieldId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["fieldId"])],
)
data class CustomFieldValueEntity(
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "fieldId") val fieldId: String,
    @ColumnInfo(name = "value") val value: String,
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)
