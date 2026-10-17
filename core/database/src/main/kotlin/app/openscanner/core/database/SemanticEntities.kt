// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

/**
 * One chunk of a page's searchable text, with its embedding once a model has produced one (M6 6.4).
 *
 * A page's text is cut into overlapping chunks so a question can match a paragraph rather than a whole page. The chunk
 * is the unit a vector is made for, and the unit an answer cites.
 *
 * [embedding] is little-endian float32 over [dim] values and is null until an embedder writes it. [model] names the
 * embedder that wrote it, so a change of model leaves the old vectors visibly stale rather than silently mixed with new
 * ones: the vector search reads only rows whose [model] is the one in use. Chunks belong to their page and go with it.
 */
@Entity(
    tableName = "text_chunk",
    foreignKeys = [
        ForeignKey(
            entity = PageEntity::class,
            parentColumns = ["id"],
            childColumns = ["pageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["pageId", "chunkIndex"], unique = true),
        Index(value = ["documentId"]),
    ],
)
data class TextChunkEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "pageId") val pageId: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "chunkIndex") val chunkIndex: Int,
    @ColumnInfo(name = "text") val text: String,
    @ColumnInfo(name = "embedding") val embedding: ByteArray? = null,
    @ColumnInfo(name = "dim") val dim: Int = 0,
    @ColumnInfo(name = "model") val model: String? = null,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * A smart folder (FR-LIB-010): a search the person saved by its words, which is run again every time it is opened and
 * whenever the library changes. [queryText] is what was typed, so a folder is its query and not a list of documents.
 */
@Entity(
    tableName = "saved_search",
    indices = [Index(value = ["createdAt"])],
)
data class SavedSearchEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "queryText") val queryText: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)
