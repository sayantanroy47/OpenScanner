// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.signature

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.SignatureAssetEntity
import app.openscanner.core.database.SignatureDao
import app.openscanner.core.database.SignaturePlacementEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.security.secrets.SecretStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.time.Clock

/** One signature in the library: what the list shows. Its picture is read separately, with [SignatureRepository.picture]. */
data class SignatureAssetRecord(
    val id: String,
    val kind: String,
    val label: String,
    val widthPx: Int,
    val heightPx: Int,
    val createdAt: Long,
)

/** A signature placed on a page of a document and not yet finalised. Positions are in points from the page's top-left corner. */
data class SignaturePlacementRecord(
    val id: String,
    val documentId: String,
    val pageIndex: Int,
    val centreX: Float,
    val centreY: Float,
    val widthPt: Float,
    val heightPt: Float,
    val rotationDegrees: Float,
    /** The library entry of a picture placement; null for a stamp. */
    val assetId: String?,
    /** The ink colour to recolour the picture to, or null to keep it as made. */
    val colourRgb: Int?,
    /** The text of a stamp (a date, for instance); null for a picture placement. */
    val stampText: String?,
)

/**
 * The signature library and the placements waiting for finalising (M3 3.4, FR-SIG-002 and FR-SIG-004).
 *
 * A library entry is two things. Its row says what it is and is listed from the database. Its picture is PNG bytes sealed in the
 * [SecretStore] under the entry's id, so the picture is never plain on disk and a copied row cannot be opened under another id
 * (the store binds each value to its name). Removing an entry removes both, and the database cascades the placements that used it.
 *
 * This is the only place the signature feature touches storage (ADR-0014).
 */
class SignatureRepository(
    private val dao: SignatureDao,
    private val secrets: SecretStore,
    private val dispatchers: AppDispatchers,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The library, newest first, as it changes. */
    fun observeLibrary(): Flow<List<SignatureAssetRecord>> = dao.observeAssets().map { rows -> rows.map(::assetOf) }

    /** Every entry in the library, newest first. */
    suspend fun library(): List<SignatureAssetRecord> = withContext(dispatchers.io) {
        dao.assets().map(::assetOf)
    }

    suspend fun asset(id: String): SignatureAssetRecord? = withContext(dispatchers.io) {
        dao.asset(id)?.let(::assetOf)
    }

    /**
     * Adds a picture to the library. [png] is the cleaned picture with its transparency; it is sealed before anything is written
     * to the database, so an entry never exists without its picture.
     */
    suspend fun addAsset(kind: String, label: String, png: ByteArray, widthPx: Int, heightPx: Int): SignatureAssetRecord {
        require(png.isNotEmpty()) { "A signature has a picture" }
        require(widthPx > 0 && heightPx > 0) { "A signature has a size" }
        return withContext(dispatchers.io) {
            val id = newId()
            secrets.put(pictureName(id), png)
            val row = SignatureAssetEntity(
                id = id,
                kind = kind,
                label = label,
                widthPx = widthPx,
                heightPx = heightPx,
                createdAt = now(),
            )
            try {
                dao.upsertAsset(row)
            } catch (failure: Throwable) {
                // No row, so no entry lists the picture: it must not stay sealed on disk with nothing pointing at it (R11c-012).
                // The removal runs even when the add was cancelled, then the failure or the cancel goes on.
                withContext(NonCancellable) { runCatching { secrets.remove(pictureName(id)) } }
                throw failure
            }
            assetOf(row)
        }
    }

    /** The PNG of a library entry, or null when there is none. Throws when the sealed value was changed on disk. */
    suspend fun picture(id: String): ByteArray? = secrets.get(pictureName(id))

    /** Removes an entry and its picture. The placements that used it go with it. */
    suspend fun removeAsset(id: String) {
        withContext(dispatchers.io) {
            dao.deleteAsset(id)
            secrets.remove(pictureName(id))
        }
    }

    /** Gives a library entry a new label (FR-SIG-002). The picture and the entry's id are unchanged. */
    suspend fun renameAsset(id: String, label: String) {
        withContext(dispatchers.io) { dao.renameAsset(id, label.trim()) }
    }

    /** The placements of a document that have not been finalised, in page order. */
    fun observePlacements(documentId: DocumentId): Flow<List<SignaturePlacementRecord>> =
        dao.observePlacements(documentId.value).map { rows -> rows.map(::placementOf) }

    /**
     * How many placements each library entry has, in every document, as it changes. Removing an entry takes all of them out, so its
     * confirmation counts them across the library, not in the one document (A12c-033).
     */
    fun observePlacementUses(): Flow<Map<String, Int>> =
        dao.observePlacedAssetIds().map { ids -> ids.groupingBy { it }.eachCount() }

    suspend fun placements(documentId: DocumentId): List<SignaturePlacementRecord> = withContext(dispatchers.io) {
        dao.placements(documentId.value).map(::placementOf)
    }

    suspend fun placement(id: String): SignaturePlacementRecord? = withContext(dispatchers.io) {
        dao.placement(id)?.let(::placementOf)
    }

    /** A new id for a placement that has not been saved yet. */
    fun newPlacementId(): String = newId()

    /** Saves a placement: a new one is added, and an existing one with the same id is moved or turned. */
    suspend fun savePlacement(record: SignaturePlacementRecord) {
        withContext(dispatchers.io) {
            dao.upsertPlacement(
                SignaturePlacementEntity(
                    id = record.id,
                    documentId = record.documentId,
                    pageIndex = record.pageIndex,
                    centreX = record.centreX,
                    centreY = record.centreY,
                    widthPt = record.widthPt,
                    heightPt = record.heightPt,
                    rotationDegrees = record.rotationDegrees,
                    assetId = record.assetId,
                    colourRgb = record.colourRgb,
                    stampText = record.stampText,
                    updatedAt = now(),
                ),
            )
        }
    }

    suspend fun removePlacement(id: String) {
        withContext(dispatchers.io) { dao.deletePlacement(id) }
    }

    /**
     * Drops every pending placement of a document, once they have been written into its file.
     *
     * The signatures are already in the file when this runs, so placements left pending would be written a second time by a retry
     * (R11c-003). The clear therefore runs even when the caller is cancelled (the person leaving the screen just after the write),
     * and a failed attempt is tried once more before the failure is passed on.
     */
    suspend fun clearPlacements(documentId: DocumentId) {
        withContext(NonCancellable + dispatchers.io) {
            try {
                dao.clearPlacements(documentId.value)
            } catch (first: Exception) {
                try {
                    dao.clearPlacements(documentId.value)
                } catch (second: Exception) {
                    second.addSuppressed(first)
                    throw second
                }
            }
        }
    }

    private fun assetOf(row: SignatureAssetEntity) = SignatureAssetRecord(
        id = row.id,
        kind = row.kind,
        label = row.label,
        widthPx = row.widthPx,
        heightPx = row.heightPx,
        createdAt = row.createdAt,
    )

    private fun placementOf(row: SignaturePlacementEntity) = SignaturePlacementRecord(
        id = row.id,
        documentId = row.documentId,
        pageIndex = row.pageIndex,
        centreX = row.centreX,
        centreY = row.centreY,
        widthPt = row.widthPt,
        heightPt = row.heightPt,
        rotationDegrees = row.rotationDegrees,
        assetId = row.assetId,
        colourRgb = row.colourRgb,
        stampText = row.stampText,
    )

    companion object {
        /** The name a library entry's picture is sealed under. */
        fun pictureName(id: String): String = "signature.asset.$id"
    }
}
