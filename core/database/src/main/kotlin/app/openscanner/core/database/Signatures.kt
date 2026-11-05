// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * One signature, initials or stamp in the library (M3 3.4, FR-SIG-002).
 *
 * The row holds what the library lists: a kind, a label and the picture's size. The picture itself is never in the database. It is
 * sealed in the secret store under the row's id, so at rest it is only ever ciphertext. [kind] is the `SignatureKind` name; a name
 * this build does not know reads as a signature.
 */
@Entity(tableName = "signature_asset")
data class SignatureAssetEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "label") val label: String,
    @ColumnInfo(name = "widthPx") val widthPx: Int,
    @ColumnInfo(name = "heightPx") val heightPx: Int,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

/**
 * A signature placed on a page of a PDF and not yet finalised (M3 3.4, FR-SIG-004).
 *
 * The position is the centre of the unrotated rectangle, in points from the top-left corner of the page, and [rotationDegrees] turns
 * it about that centre. The row goes with its document and with its asset: trashing and purging the document, or deleting the
 * signature, leaves nothing behind. Finalising the document removes its rows once the picture is in the file.
 */
@Entity(
    tableName = "signature_placement",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SignatureAssetEntity::class,
            parentColumns = ["id"],
            childColumns = ["assetId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["documentId"]),
        Index(value = ["assetId"]),
    ],
)
data class SignaturePlacementEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "pageIndex") val pageIndex: Int,
    @ColumnInfo(name = "centreX") val centreX: Float,
    @ColumnInfo(name = "centreY") val centreY: Float,
    @ColumnInfo(name = "widthPt") val widthPt: Float,
    @ColumnInfo(name = "heightPt") val heightPt: Float,
    @ColumnInfo(name = "rotationDegrees") val rotationDegrees: Float,
    /** The library entry of a picture placement; null for a stamp. */
    @ColumnInfo(name = "assetId") val assetId: String?,
    /** The ink colour (0xRRGGBB) to recolour the picture to, or null to keep it as made (FR-SIG-003). */
    @ColumnInfo(name = "colourRgb") val colourRgb: Int?,
    /** The text of a stamp (such as a date); null for a picture placement. */
    @ColumnInfo(name = "stampText") val stampText: String?,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

@Dao
interface SignatureDao {
    @Query("SELECT * FROM signature_asset ORDER BY createdAt DESC, id")
    fun observeAssets(): Flow<List<SignatureAssetEntity>>

    @Query("SELECT * FROM signature_asset ORDER BY createdAt DESC, id")
    suspend fun assets(): List<SignatureAssetEntity>

    @Query("SELECT * FROM signature_asset WHERE id = :id")
    suspend fun asset(id: String): SignatureAssetEntity?

    @Upsert
    suspend fun upsertAsset(row: SignatureAssetEntity)

    @Query("UPDATE signature_asset SET label = :label WHERE id = :id")
    suspend fun renameAsset(id: String, label: String)

    @Query("DELETE FROM signature_asset WHERE id = :id")
    suspend fun deleteAsset(id: String)

    @Query("SELECT * FROM signature_placement WHERE documentId = :documentId ORDER BY pageIndex, id")
    fun observePlacements(documentId: String): Flow<List<SignaturePlacementEntity>>

    /** The library entry each placement, in every document, uses: one row per placement, for the uses count (A12c-033). */
    @Query("SELECT assetId FROM signature_placement WHERE assetId IS NOT NULL")
    fun observePlacedAssetIds(): Flow<List<String>>

    @Query("SELECT * FROM signature_placement WHERE documentId = :documentId ORDER BY pageIndex, id")
    suspend fun placements(documentId: String): List<SignaturePlacementEntity>

    @Query("SELECT * FROM signature_placement WHERE id = :id")
    suspend fun placement(id: String): SignaturePlacementEntity?

    @Upsert
    suspend fun upsertPlacement(row: SignaturePlacementEntity)

    @Query("DELETE FROM signature_placement WHERE id = :id")
    suspend fun deletePlacement(id: String)

    @Query("DELETE FROM signature_placement WHERE documentId = :documentId")
    suspend fun clearPlacements(documentId: String)
}
