// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import app.openscanner.core.model.NameSortKey

/**
 * A note on a document (FR-LIB-014, schema 12). A row goes with its document.
 *
 * [kind] is `TEXT` or `VOICE`. A text note has [body]; a voice note has [audioPath] (a path under the document's folder, kept
 * by `FileStore`) and [durationMs]. Both kinds are plain rows, so the library's search and export never see them unless asked.
 */
@Entity(
    tableName = "document_note",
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
data class NoteEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "body") val body: String?,
    @ColumnInfo(name = "audioPath") val audioPath: String?,
    @ColumnInfo(name = "durationMs") val durationMs: Long?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
    /**
     * When the note was deleted, or null while it is kept. A deleted note is hidden at once and can be restored by its undo until
     * it is purged (schema 21): the recording is removed only by that purge, so an undo never finds its audio gone.
     */
    @ColumnInfo(name = "deletedAt") val deletedAt: Long? = null,
)

/**
 * One direction of a link between two documents (FR-LIB-014, schema 12). The repository writes both directions, so each
 * document lists the other with a single query. A row goes with either document.
 */
@Entity(
    tableName = "linked_document",
    primaryKeys = ["documentId", "linkedId"],
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["linkedId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["linkedId"])],
)
data class LinkedDocumentEntity(
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "linkedId") val linkedId: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

/**
 * A person, pet, vehicle or home (FR-LIB-015, schema 12). [kind] is a `PersonKind` stored name.
 */
@Entity(tableName = "person")
data class PersonEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
) {
    /** The name's sort key ([NameSortKey], schema 29, A14b-006), kept with the name the same way as `document.sortTitle`. */
    @ColumnInfo(name = "sortKey", defaultValue = "''")
    var sortKey: String = NameSortKey.of(name)
}

/**
 * A document assigned to a person (FR-LIB-015, schema 12), with the date it expires when the person gave one. A row goes with
 * either end.
 */
@Entity(
    tableName = "document_person",
    primaryKeys = ["documentId", "personId"],
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["personId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["personId"])],
)
data class DocumentPersonEntity(
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "personId") val personId: String,
    @ColumnInfo(name = "expiresAt", defaultValue = "NULL") val expiresAt: Long? = null,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

/**
 * An application kit (FR-LIB-017, schema 12). [template] is a `KitTemplate` name or null for a kit built by hand. [sizeCapBytes]
 * is the default cap each item is fitted under at export; null means no cap.
 */
@Entity(tableName = "kit")
data class KitEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "template") val template: String?,
    @ColumnInfo(name = "sizeCapBytes") val sizeCapBytes: Long?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
) {
    /** The name's sort key ([NameSortKey], schema 29, A14b-006), kept with the name the same way as `document.sortTitle`. */
    @ColumnInfo(name = "sortKey", defaultValue = "''")
    var sortKey: String = NameSortKey.of(name)
}

/**
 * One checklist line of a kit (FR-LIB-017, schema 12). A row goes with its kit. [documentId] is set null, not the row removed,
 * when the document is purged, so the line stays on the checklist as an empty one.
 */
@Entity(
    tableName = "kit_item",
    foreignKeys = [
        ForeignKey(
            entity = KitEntity::class,
            parentColumns = ["id"],
            childColumns = ["kitId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index(value = ["kitId"]), Index(value = ["documentId"])],
)
data class KitItemEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "kitId") val kitId: String,
    @ColumnInfo(name = "label") val label: String,
    @ColumnInfo(name = "templateKey") val templateKey: String?,
    @ColumnInfo(name = "documentId") val documentId: String?,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "capBytes") val capBytes: Long?,
)

/**
 * A pinned tile on Home (FR-UX-013, schema 12). [kind] is a `HomeTileKind` stored name. The target is not a foreign key: a folder,
 * kit or person can go away, and the Home screen simply does not draw a tile whose target is gone.
 */
@Entity(
    tableName = "home_tile",
    indices = [Index(value = ["kind", "targetId"], unique = true)],
)
data class HomeTileEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "targetId") val targetId: String,
    @ColumnInfo(name = "position") val position: Int,
)
