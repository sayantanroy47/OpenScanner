// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.barcode

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.BarcodeScanDao
import app.openscanner.core.database.BarcodeScanEntity
import app.openscanner.core.model.BarcodeScan
import app.openscanner.core.model.Ids
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * The log of what the barcode mode read (M1 1.7-09).
 *
 * Three decisions are worth stating. The same code read again straight after is **one entry with a newer time**, not a
 * second row, because a person holding a phone at a code for two seconds has not scanned it twice. The log is **capped**
 * ([MAX_ENTRIES]) so it cannot grow for ever, and the person can delete one entry or **clear it**: a scanned Wi-Fi
 * password or boarding pass is exactly the kind of thing a person wants to be able to make the app forget.
 */
class BarcodeHistory(
    private val scans: BarcodeScanDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The newest entries first, as the history screen lists them. */
    fun observe(limit: Int = MAX_ENTRIES): Flow<List<BarcodeScan>> =
        scans.observeRecent(limit).map { rows -> rows.map { it.toDomain() } }

    /** Notes that [text] was read as a [symbology]. */
    suspend fun record(text: String, symbology: String) = withContext(dispatchers.io) {
        if (text.isEmpty()) return@withContext
        val latest = scans.latest()
        val time = now()
        val repeated = latest != null && latest.text == text && latest.symbology == symbology &&
            time - latest.scannedAt < REPEAT_MILLIS
        if (latest != null && repeated) {
            scans.upsert(latest.copy(scannedAt = time))
        } else {
            scans.upsert(BarcodeScanEntity(Ids.barcodeScan(), text, symbology, time))
            scans.trimTo(MAX_ENTRIES)
        }
    }

    suspend fun delete(id: String) = withContext(dispatchers.io) { scans.delete(id) }

    suspend fun clear() = withContext(dispatchers.io) { scans.clear() }

    suspend fun count(): Int = withContext(dispatchers.io) { scans.count() }

    private fun BarcodeScanEntity.toDomain() = BarcodeScan(id, text, symbology, scannedAt)

    companion object {
        const val MAX_ENTRIES = 500

        /** A code read again within this long of the last read is the same scan. */
        const val REPEAT_MILLIS = 30_000L
    }
}
