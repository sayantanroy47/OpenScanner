// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.privacy

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.EgressEntryDao
import app.openscanner.core.database.EgressEntryEntity
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressEntry
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPurpose
import kotlinx.coroutines.withContext

/**
 * The egress ledger, kept in the database (M1 1.9-02).
 *
 * It replaces the in-memory ledger so what the app did - or was refused - is still there after a restart and can be read
 * in Settings. It is capped at [MAX_ENTRIES]: a ledger that grows for ever becomes a log nobody can use, and the cap is
 * generous next to the handful of requests this app ever makes.
 */
class RoomEgressAuditLog(
    private val dao: EgressEntryDao,
    private val dispatchers: AppDispatchers,
) : EgressAuditLog {
    override suspend fun record(entry: EgressEntry) = withContext(dispatchers.io) {
        dao.insert(
            EgressEntryEntity(
                purpose = entry.purpose.name,
                destination = entry.destination,
                outcome = entry.outcome.name,
                bytesSent = entry.bytesSent,
                bytesReceived = entry.bytesReceived,
                at = entry.at,
                errorKey = entry.errorKey,
            ),
        )
        dao.trimTo(MAX_ENTRIES)
    }

    override suspend fun entries(limit: Int): List<EgressEntry> = withContext(dispatchers.io) {
        dao.recent(limit).map { row ->
            EgressEntry(
                // A purpose or outcome this build does not know (a newer version wrote it) must not hide the row.
                purpose = EgressPurpose.entries.firstOrNull { it.name == row.purpose } ?: EgressPurpose.MODEL_DOWNLOAD,
                destination = row.destination,
                outcome = EgressOutcome.entries.firstOrNull { it.name == row.outcome } ?: EgressOutcome.FAILED,
                bytesSent = row.bytesSent,
                bytesReceived = row.bytesReceived,
                at = row.at,
                errorKey = row.errorKey,
            )
        }
    }

    override suspend fun blockedCount(): Int = withContext(dispatchers.io) { dao.countOf(EgressOutcome.BLOCKED.name) }

    override suspend fun allowedCount(): Int = withContext(dispatchers.io) { dao.countOf(EgressOutcome.ALLOWED.name) }

    override suspend fun clear() = withContext(dispatchers.io) { dao.clear() }

    companion object {
        const val MAX_ENTRIES = 1_000
    }
}
