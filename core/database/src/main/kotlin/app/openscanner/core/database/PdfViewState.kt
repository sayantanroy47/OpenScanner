// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * How a PDF document was last laid out in the viewer (M3 3.1, FR-VWR-002: the view mode persists per document).
 *
 * One row per PDF document, written when the person changes the mode and read when the document opens. The row goes with its
 * document, so trashing and purging the document leaves nothing behind. [viewMode] is the `PdfViewMode` name; a name this
 * build does not know reads as the default, so a newer build's mode never breaks an older one.
 */
@Entity(
    tableName = "pdf_view_state",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PdfViewStateEntity(
    @PrimaryKey @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "viewMode") val viewMode: String,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
    /** Trim margins on for the document (FR-VWR-012). Added by schema 14; rows from before it read as off. */
    @ColumnInfo(name = "trimMargins", defaultValue = "0") val trimMargins: Boolean = false,
)

@Dao
interface PdfViewStateDao {
    @Query("SELECT * FROM pdf_view_state WHERE documentId = :documentId")
    fun observe(documentId: String): Flow<PdfViewStateEntity?>

    @Query("SELECT * FROM pdf_view_state WHERE documentId = :documentId")
    suspend fun get(documentId: String): PdfViewStateEntity?

    @Upsert
    suspend fun upsert(row: PdfViewStateEntity)
}
