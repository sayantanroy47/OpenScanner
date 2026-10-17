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
 * Where a PDF document was last read, and how it was coloured and kept awake (M3 3.2, FR-VWR-006, schema 16).
 *
 * One row per PDF document, written when the person leaves a place, changes the theme or the keep-awake switch, and read when the
 * document opens. The row goes with its document. [theme] is the `PdfReadingTheme` name; an unknown name reads as the default.
 */
@Entity(
    tableName = "pdf_reading_state",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class PdfReadingStateEntity(
    @PrimaryKey @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "theme") val theme: String,
    @ColumnInfo(name = "pageIndex") val pageIndex: Int,
    @ColumnInfo(name = "pageFraction") val pageFraction: Float,
    @ColumnInfo(name = "zoom") val zoom: Float,
    @ColumnInfo(name = "keepAwake") val keepAwake: Boolean,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

@Dao
interface PdfReadingStateDao {
    @Query("SELECT * FROM pdf_reading_state WHERE documentId = :documentId")
    suspend fun get(documentId: String): PdfReadingStateEntity?

    @Upsert
    suspend fun upsert(row: PdfReadingStateEntity)
}

/**
 * A PDF the app was asked to read from outside the library (M3 3.2, FR-VWR-008, schema 16): an address other apps share with
 * OpenScanner, not a document in the library. [readPersisted] is true when the grant was kept, so the address opens again.
 *
 * The rows are a recent list, kept apart from the documents: forgetting one touches nothing in the library.
 */
@Entity(tableName = "external_pdf")
data class ExternalPdfEntity(
    @PrimaryKey @ColumnInfo(name = "uri") val uri: String,
    @ColumnInfo(name = "displayName") val displayName: String,
    @ColumnInfo(name = "lastOpened") val lastOpened: Long,
    @ColumnInfo(name = "readPersisted") val readPersisted: Boolean,
)

@Dao
interface ExternalPdfDao {
    @Query("SELECT * FROM external_pdf ORDER BY lastOpened DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ExternalPdfEntity>>

    @Query("SELECT * FROM external_pdf WHERE uri = :uri")
    suspend fun get(uri: String): ExternalPdfEntity?

    @Upsert
    suspend fun upsert(row: ExternalPdfEntity)

    @Query("DELETE FROM external_pdf WHERE uri = :uri")
    suspend fun delete(uri: String)
}
