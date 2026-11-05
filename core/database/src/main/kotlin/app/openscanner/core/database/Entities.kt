// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.openscanner.core.model.NameSortKey

/**
 * The document table (ARD 7.2 DOCUMENT).
 *
 * Ids are stored as their string form rather than a value class: the database is the one place where
 * the id shape is a storage concern, and DocumentId is reconstructed at the repository boundary.
 * Timestamps are epoch milliseconds for the same reason, and because SQLite compares them natively.
 */
@Entity(
    tableName = "document",
    indices = [
        Index(value = ["trashedAt"]),
        Index(value = ["updatedAt"]),
        Index(value = ["processingState"]),
        // The library lists one folder at a time (schema 11).
        Index(value = ["folderId"]),
        // The "all documents from this correspondent" view (schema 18).
        Index(value = ["correspondentId"]),
        // The PDF copy of a scan is found by the scan (schema 29, A14-007); the index also serves the foreign key's SET NULL.
        Index(value = ["pdfCopyOf"]),
        // "Already in your library" is a lookup by the imported file's hash (schema 29, A9-D01).
        Index(value = ["contentSha256"]),
    ],
    foreignKeys = [
        // A PDF copy outlives its scan as a PDF of its own: deleting the scan for good only clears the link (schema 29, A14-007).
        // Added to the existing table with `ALTER TABLE ... ADD COLUMN ... REFERENCES`, which SQLite allows for a column whose
        // default is NULL, so the table is not rebuilt (see MigrationSchema29).
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["pdfCopyOf"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
)
data class DocumentEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "docType") val docType: String,
    @ColumnInfo(name = "typeConfidence") val typeConfidence: Float?,
    @ColumnInfo(name = "pageCount") val pageCount: Int,
    @ColumnInfo(name = "sizeBytes") val sizeBytes: Long,
    @ColumnInfo(name = "pinned") val pinned: Boolean,
    @ColumnInfo(name = "color") val color: String?,
    @ColumnInfo(name = "sourceMode") val sourceMode: String,
    @ColumnInfo(name = "processingState") val processingState: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
    @ColumnInfo(name = "trashedAt") val trashedAt: Long?,
    /** Draft documents are capture sessions that have not been finished (FR-CAP-011). */
    @ColumnInfo(name = "isDraft") val isDraft: Boolean,
    /**
     * The first page's thumbnail, copied here so the library's list is one query and not one per card (schema 4).
     * Kept current by `refreshCounters`, which runs whenever a page is added, removed, reordered or given a thumbnail.
     */
    @ColumnInfo(name = "coverThumb", defaultValue = "NULL") val coverThumb: String? = null,
    /**
     * The archive serial number read from an `ASN<digits>` label (M1 1.16-03, schema 9): the number the person stuck on the
     * paper, kept so the document can be found by it. Not unique here; the person owns the numbering.
     */
    @ColumnInfo(name = "asn", defaultValue = "NULL") val asn: Long? = null,
    /** The first other code read on the document's pages, for the `{barcode}` token of a file name (schema 9). */
    @ColumnInfo(name = "barcode", defaultValue = "NULL") val barcode: String? = null,
    /**
     * True once the person has named the document, so automatic naming never renames it (schema 10). Rows that existed
     * before this column are locked: an update the person did not ask for does not change the library's titles.
     */
    @ColumnInfo(name = "titleLocked", defaultValue = "1") val titleLocked: Boolean = false,
    /**
     * The folder the document sits in, or null for the top level (schema 11). Deliberately **not** a foreign key: adding one
     * to an existing table needs a rebuild, and the folder repository clears this column in the same transaction that removes
     * a folder, so no row can point at a folder that is gone.
     */
    @ColumnInfo(name = "folderId", defaultValue = "NULL") val folderId: String? = null,
    /**
     * A card marked sensitive (FR-LIB-016, schema 12): the shelf asks for the app lock before it shows the card. Every row
     * that existed before this column is not sensitive.
     */
    @ColumnInfo(name = "sensitive", defaultValue = "0") val sensitive: Boolean = false,
    /**
     * The symbology the reader reported for [barcode], as its `Symbology` name, or null for a row captured before schema 21 (FR-LIB-016).
     * The card redraw uses it, so a code is drawn in the format it was printed in.
     */
    @ColumnInfo(name = "barcodeFormat", defaultValue = "NULL") val barcodeFormat: String? = null,
    /**
     * The correspondent the document comes from, or null (schema 18, FR-AI-006). Like [folderId] it is not a foreign key: the
     * correspondent repository clears it in the same transaction that removes a correspondent.
     */
    @ColumnInfo(name = "correspondentId", defaultValue = "NULL") val correspondentId: String? = null,
    /**
     * The first non-empty line of the recognised text, trimmed to 48 characters (schema 27, Milestone R R.5). Null until the
     * text is read; an empty string when the text had no line in it. Written by the OCR save and the library's backfill.
     */
    @ColumnInfo(name = "first_line", defaultValue = "NULL") val firstLine: String? = null,
    /** The label of the app a document was shared in from, or null for one made here (schema 27, Milestone R R.5). */
    @ColumnInfo(name = "source_app", defaultValue = "NULL") val sourceApp: String? = null,
    /**
     * For a PDF made from a scan for the PDF tools, the scan's id (schema 29, A14-007); null for every other document. A foreign key
     * with SET NULL: the copy stays a PDF of its own once the scan is deleted for good.
     */
    @ColumnInfo(name = "pdfCopyOf", defaultValue = "NULL") val pdfCopyOf: String? = null,
    /**
     * The scan's `updatedAt` when this copy was last built from it (schema 29). The copy is current while the scan has not changed
     * since; a newer scan means the copy is built again, as a new version of the same document.
     */
    @ColumnInfo(name = "pdfCopySourceAt", defaultValue = "NULL") val pdfCopySourceAt: Long? = null,
    /**
     * The SHA-256 (lower-case hex) of the file this document was imported from (schema 29, A9-D01), so importing the same file again
     * warns. Null for a document that was not imported from one file, and for an older PDF import until it is hashed on demand.
     */
    @ColumnInfo(name = "contentSha256", defaultValue = "NULL") val contentSha256: String? = null,
    /**
     * The size of the last export built from this document (schema 29, A10-104), for the Files app's size column. Cleared when the
     * content changes, because an export of the old content no longer says how large the document is.
     */
    @ColumnInfo(name = "exportSizeBytes", defaultValue = "NULL") val exportSizeBytes: Long? = null,
) {
    /**
     * The title's sort key ([NameSortKey], schema 29, A14b-006): what the library's Name sort orders by. A property of the class
     * body, computed from [title], so every row built or copied with a new title carries the matching key without a caller having to
     * remember it; a row read back gets the stored key, which is the same. The two `UPDATE ... SET title` queries write it too.
     */
    @ColumnInfo(name = "sortTitle", defaultValue = "''")
    var sortTitle: String = NameSortKey.of(title)
}

/**
 * A folder in the library's tree (FR-LIB-002, schema 11).
 *
 * [parentId] is null for a top-level folder. The tree is walked by the repository, which keeps it acyclic; the foreign key
 * only guarantees that a parent exists. [sortOrder] is kept for a future manual order and is 0 for every folder today.
 */
@Entity(
    tableName = "folder",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["parentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["parentId"])],
)
data class FolderEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "parentId") val parentId: String?,
    @ColumnInfo(name = "name") val name: String,
    /** A `DocumentColor` name, or null for no colour label. */
    @ColumnInfo(name = "color") val color: String?,
    @ColumnInfo(name = "sortOrder", defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
) {
    /** The name's sort key ([NameSortKey], schema 29, A14b-006), kept with the name the same way as `document.sortTitle`. */
    @ColumnInfo(name = "sortKey", defaultValue = "''")
    var sortKey: String = NameSortKey.of(name)
}

/**
 * A tag (FR-LIB-002, schema 11). The name is unique; the repository compares names without regard to case before it writes,
 * so "Tax" and "tax" are one tag.
 */
@Entity(
    tableName = "tag",
    indices = [Index(value = ["name"], unique = true)],
)
data class TagEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
) {
    /** The name's sort key ([NameSortKey], schema 29, A14b-006), kept with the name the same way as `document.sortTitle`. */
    @ColumnInfo(name = "sortKey", defaultValue = "''")
    var sortKey: String = NameSortKey.of(name)
}

/**
 * The tags a document carries (FR-LIB-002, schema 11). A row goes with either end: deleting a document or a tag removes it.
 */
@Entity(
    tableName = "document_tag",
    primaryKeys = ["documentId", "tagId"],
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tagId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["tagId"])],
)
data class DocumentTagEntity(
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "tagId") val tagId: String,
)

/**
 * The page table (ARD 7.2 PAGE).
 *
 * The recipe is stored as the JSON the model serialises, so a newer version's unknown ops survive a
 * round-trip through this build (3.8). `index` is reserved in SQLite, hence `pageIndex`.
 */
@Entity(
    tableName = "page",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["documentId", "pageIndex"], unique = true),
        Index(value = ["documentId"]),
    ],
)
data class PageEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "pageIndex") val pageIndex: Int,
    @ColumnInfo(name = "originalPath") val originalPath: String,
    @ColumnInfo(name = "recipeJson") val recipeJson: String,
    @ColumnInfo(name = "recipeVersion") val recipeVersion: Int,
    @ColumnInfo(name = "engineVersion") val engineVersion: String,
    @ColumnInfo(name = "renderPath") val renderPath: String?,
    @ColumnInfo(name = "thumbPath") val thumbPath: String?,
    @ColumnInfo(name = "width") val width: Int,
    @ColumnInfo(name = "height") val height: Int,
    /** Hash of the original bytes; part of the render cache key (ARD 7.4). */
    @ColumnInfo(name = "originalHash") val originalHash: String,
    /** The capture-time quality check's findings, as `QualityFlag` bits; 0 is "nothing found" (schema 3). */
    @ColumnInfo(name = "qualityFlags", defaultValue = "0") val qualityFlags: Int = 0,
    /** True once the user dismissed the retake suggestion for this page (schema 3). */
    @ColumnInfo(name = "qualityDismissed", defaultValue = "0") val qualityDismissed: Boolean = false,
    /** When the page was taken, epoch milliseconds; null for a page made before this was kept (schema 30, A8-010). */
    @ColumnInfo(name = "capturedAt") val capturedAt: Long? = null,
)

/**
 * One OCR result per page (ARD 7.2 OCR_RESULT). Empty until Phase 9; the table exists from the
 * first schema version so the migration story starts clean.
 */
@Entity(
    tableName = "ocr_result",
    foreignKeys = [
        ForeignKey(
            entity = PageEntity::class,
            parentColumns = ["id"],
            childColumns = ["pageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["pageId"], unique = true)],
)
data class OcrResultEntity(
    @PrimaryKey @ColumnInfo(name = "pageId") val pageId: String,
    @ColumnInfo(name = "engine") val engine: String,
    @ColumnInfo(name = "engineVersion") val engineVersion: String,
    @ColumnInfo(name = "lang") val lang: String,
    /** Words, boxes and confidences as JSON, kept out of the row so a big page stays cheap to list. */
    @ColumnInfo(name = "resultPath") val resultPath: String,
    @ColumnInfo(name = "meanConfidence") val meanConfidence: Float,
    @ColumnInfo(name = "userEdited") val userEdited: Boolean,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

/**
 * A snapshot of a document before a destructive operation (FR-PDF-008, ARD 7.2 VERSION).
 *
 * v1.0 keeps the manifest snapshot as JSON; PDF snapshots arrive with the PDF toolkit (v1.1+).
 */
@Entity(
    tableName = "version",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["documentId"])],
)
data class VersionEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "path") val path: String,
    /** The tool that made the snapshot (the reason key, e.g. `pdf_edit`, `compress`), shown in the History screen. */
    @ColumnInfo(name = "reason") val reason: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    /** The snapshot's size in bytes, for the History screen and the retention policy's storage cost (schema 24). */
    @ColumnInfo(name = "sizeBytes", defaultValue = "0") val sizeBytes: Long = 0L,
    /** `pdf` for a PDF file's copy, `manifest` for a scan document's page list (schema 24). */
    @ColumnInfo(name = "kind", defaultValue = "'pdf'") val kind: String = "pdf",
)

/**
 * A saved export setting, including the "Fit under X" presets of FR-PDF-005 and the user's own
 * portal presets (ARD 7.6 export_preset). Populated from Phase 11; declared here so the schema has
 * one version to migrate from.
 */
@Entity(
    tableName = "export_preset",
    indices = [Index(value = ["name"], unique = true)],
)
data class ExportPresetEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "format") val format: String,
    @ColumnInfo(name = "maxBytes") val maxBytes: Long?,
    @ColumnInfo(name = "specJson") val specJson: String,
    @ColumnInfo(name = "isBuiltIn") val isBuiltIn: Boolean,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

/**
 * One thing the barcode mode read (M1 1.7-09).
 *
 * [text] is what the code held, sealed under the app's Tink key (FR-SEC-005): a Wi-Fi password in a QR code is a credential, so the
 * table holds `v1:` followed by ciphertext, bound to the row's id. The repository seals and opens it; the table only stores it.
 * "Copy" and "share" from the history still give back exactly what the code held. Rows written before sealing hold plain text
 * until the repository's one-time pass seals them.
 */
@Entity(
    tableName = "barcode_scan",
    indices = [Index(value = ["scannedAt"])],
)
data class BarcodeScanEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "text") val text: String,
    /** `Symbology.name`, so the table does not depend on the engine's enum and survives a rename of its labels. */
    @ColumnInfo(name = "symbology") val symbology: String,
    @ColumnInfo(name = "scannedAt") val scannedAt: Long,
)

/**
 * What was read off a card or a passport, kept with its document (M1 1.14-03, schema 8).
 *
 * One row per document, and [json] is the whole of it: the model writes it and reads it, and this table does not look
 * inside, so the fields can grow (M6 moves them into custom fields) without a migration of this one. [kind] says what
 * the JSON is (`contact` or `passport`) so a reader can skip a row it does not want without parsing it. The row goes
 * with its document: deleting the document deletes what was read from it.
 */
@Entity(
    tableName = "document_fields",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DocumentFieldsEntity(
    @PrimaryKey @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "json") val json: String,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * One row of the egress ledger (M1 1.9-02): a request the app made, or one it was refused.
 *
 * The destination of a refused request is a digest, never a host (`EgressClient` writes it that way), so this table
 * holds nothing the person did not consent to keep.
 */
@Entity(
    tableName = "egress_entry",
    indices = [Index(value = ["at"])],
)
data class EgressEntryEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    /** `EgressPurpose.name`. */
    @ColumnInfo(name = "purpose") val purpose: String,
    @ColumnInfo(name = "destination") val destination: String,
    /** `EgressOutcome.name`. */
    @ColumnInfo(name = "outcome") val outcome: String,
    @ColumnInfo(name = "bytesSent") val bytesSent: Long,
    @ColumnInfo(name = "bytesReceived") val bytesReceived: Long,
    @ColumnInfo(name = "at") val at: Long,
    @ColumnInfo(name = "errorKey") val errorKey: String?,
)

/**
 * One page's searchable text (M1 1.10-01): the record the two FTS5 indexes are built over.
 *
 * A real table, not a virtual one, so Room owns it (the schema is exported and migrated) and the indexes are derived
 * from it by triggers. A corrupted index is dropped and rebuilt from here, and this table is rebuilt from the pages'
 * `ocr.json` by the reindex worker; nothing in the chain is the only copy of anything.
 *
 * The primary key is an integer rather than the page id because the external-content indexes address rows by rowid, and
 * only an `INTEGER PRIMARY KEY` is guaranteed to keep its rowid across a `VACUUM`.
 */
@Entity(
    tableName = "page_text",
    indices = [
        Index(value = ["pageId"], unique = true),
        Index(value = ["documentId"]),
        Index(value = ["updatedAt"]),
    ],
)
data class PageTextEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "pageId") val pageId: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "text") val text: String,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * One value read from a document's text, with where it was read and how sure the reader was (M1 2.3-02, FR-AI-004).
 *
 * One row per field per document: the document date, the issuer and the title. [literal] is the text the value was read
 * from, as the recogniser wrote it, and the box is where on the page it was. The grounding rule (NFR-AI-001) is that a value
 * is kept only while that text is there. Rows go with their document and with their page (schema 10).
 */
@Entity(
    tableName = "extracted_field",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = PageEntity::class,
            parentColumns = ["id"],
            childColumns = ["pageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["documentId", "field"], unique = true),
        Index(value = ["pageId"]),
    ],
)
data class ExtractedFieldEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "pageId") val pageId: String,
    /** `MetadataField.name`: `DATE`, `ISSUER` or `TITLE`. */
    @ColumnInfo(name = "field") val field: String,
    /** The value as stored: an ISO date for a date, the text itself for the others. */
    @ColumnInfo(name = "value") val value: String,
    /** The text on the page the value was read from. */
    @ColumnInfo(name = "literal") val literal: String,
    @ColumnInfo(name = "pageIndex") val pageIndex: Int,
    /** Where on the page the literal is, as fractions of the page. */
    @ColumnInfo(name = "boxLeft") val boxLeft: Float,
    @ColumnInfo(name = "boxTop") val boxTop: Float,
    @ColumnInfo(name = "boxRight") val boxRight: Float,
    @ColumnInfo(name = "boxBottom") val boxBottom: Float,
    @ColumnInfo(name = "confidence") val confidence: Float,
    @ColumnInfo(name = "extractedAt") val extractedAt: Long,
)
