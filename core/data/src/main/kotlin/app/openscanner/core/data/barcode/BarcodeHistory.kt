// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.barcode

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.BarcodeScanDao
import app.openscanner.core.database.BarcodeScanEntity
import app.openscanner.core.model.BarcodeScan
import app.openscanner.core.model.Ids
import app.openscanner.core.security.secrets.SealedText
import app.openscanner.core.security.secrets.SecretTamperedException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * The log of what the barcode mode read (M1 1.7-09).
 *
 * Three decisions are worth stating. The same code read again straight after is **one entry with a newer time**, not a
 * second row, because a person holding a phone at a code for two seconds has not scanned it twice. The log is **capped**
 * ([MAX_ENTRIES]) so it cannot grow for ever, and the person can delete one entry or **clear it**: a scanned Wi-Fi
 * password or boarding pass is exactly the kind of thing a person wants to be able to make the app forget.
 *
 * The text is **sealed** in the table (FR-SEC-005): a Wi-Fi password in a QR code is a credential, so the database file holds
 * ciphertext bound to each row's id. A row whose text does not open is left out of the list rather than shown as garbage.
 */
class BarcodeHistory(
    private val scans: BarcodeScanDao,
    private val dispatchers: AppDispatchers,
    private val sealer: SealedText,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The newest entries first, as the history screen lists them. */
    fun observe(limit: Int = MAX_ENTRIES): Flow<List<BarcodeScan>> =
        scans.observeRecent(limit).map { rows ->
            withContext(dispatchers.io) { rows.mapNotNull { it.toDomainOrNull() } }
        }

    /** Notes that [text] was read as a [symbology]. */
    suspend fun record(text: String, symbology: String) = withContext(dispatchers.io) {
        if (text.isEmpty()) return@withContext
        val latest = scans.latest()
        val time = now()
        val repeated = latest != null && latest.symbology == symbology && time - latest.scannedAt < REPEAT_MILLIS &&
            latest.plainTextOrNull() == text
        if (latest != null && repeated) {
            scans.upsert(latest.copy(scannedAt = time))
        } else {
            val id = Ids.barcodeScan()
            scans.upsert(BarcodeScanEntity(id, sealer.seal(text, id), symbology, time))
            scans.trimTo(MAX_ENTRIES)
        }
    }

    /**
     * Seals the text of every row that is still plain, which is the rows written before sealing existed. Returns how many
     * were sealed. Running it again finds nothing to do, so it is safe at every launch (FR-SEC-005).
     */
    suspend fun sealPlainRows(): Int = withContext(dispatchers.io) {
        var sealed = 0
        // A row counts as sealed only when it opens under its own id: a plain barcode that happens to begin with the
        // sealed prefix is still plain, and is sealed here rather than left in the clear.
        scans.all().filterNot { sealer.isSealed(it.text, it.id) }.forEach { row ->
            scans.upsert(row.copy(text = sealer.seal(row.text, row.id)))
            sealed++
        }
        sealed
    }

    suspend fun delete(id: String) = withContext(dispatchers.io) { scans.delete(id) }

    /**
     * The rows [ids] (every row when null) as a Trash payload (Milestone R D3), written before they are deleted. The text
     * stays **sealed** under its row's id, so a scanned network key is not written into Trash in the clear (FR-SEC-005).
     * Null when none of them exists.
     */
    suspend fun trashPayload(ids: List<String>?): String? = withContext(dispatchers.io) {
        val rows = scans.all().filter { ids == null || it.id in ids }.sortedByDescending { it.scannedAt }
        if (rows.isEmpty()) {
            null
        } else {
            trashJson.encodeToString(
                ListSerializer(TrashedScan.serializer()),
                rows.map { TrashedScan(it.id, it.text, it.symbology, it.scannedAt) },
            )
        }
    }

    /** How many entries a Trash payload holds, for its row's name. */
    fun trashCount(payload: String): Int = decode(payload)?.size ?: 0

    /** Puts the rows of a Trash payload back, as they were. False when the payload cannot be read. */
    suspend fun putBack(payload: String): Boolean = withContext(dispatchers.io) {
        val rows = decode(payload) ?: return@withContext false
        rows.forEach { scans.upsert(BarcodeScanEntity(it.id, it.text, it.symbology, it.scannedAt)) }
        true
    }

    private fun decode(payload: String): List<TrashedScan>? =
        runCatching { trashJson.decodeFromString(ListSerializer(TrashedScan.serializer()), payload) }.getOrNull()

    /** One history row as Trash keeps it: its text still sealed. */
    @Serializable
    private data class TrashedScan(val id: String, val text: String, val symbology: String, val scannedAt: Long)

    suspend fun clear() = withContext(dispatchers.io) { scans.clear() }

    suspend fun count(): Int = withContext(dispatchers.io) { scans.count() }

    private fun BarcodeScanEntity.toDomainOrNull(): BarcodeScan? =
        plainTextOrNull()?.let { BarcodeScan(id, it, symbology, scannedAt) }

    /** The text of this row, or null when it does not open under its id. */
    private fun BarcodeScanEntity.plainTextOrNull(): String? = try {
        sealer.open(text, id)
    } catch (_: SecretTamperedException) {
        null
    }

    companion object {
        const val MAX_ENTRIES = 500

        /** A code read again within this long of the last read is the same scan. */
        const val REPEAT_MILLIS = 30_000L

        private val trashJson = Json { ignoreUnknownKeys = true }
    }
}
