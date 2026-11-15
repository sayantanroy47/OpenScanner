// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.versions

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.VersionDao
import app.openscanner.core.database.VersionEntity
import kotlinx.coroutines.withContext

/** The version rows on the app database (schema 24: `version.kind` and `version.sizeBytes`). */
class RoomVersionStore(
    private val dao: VersionDao,
    private val dispatchers: AppDispatchers,
) : VersionStore {
    override suspend fun list(documentId: String): List<VersionRecord> = withContext(dispatchers.io) {
        dao.forDocument(documentId).map { it.toRecord() }
    }

    override suspend fun get(versionId: String): StoredVersion? = withContext(dispatchers.io) {
        dao.get(versionId)?.let { StoredVersion(it.toRecord(), it.path) }
    }

    override suspend fun insert(version: VersionRecord, path: String): Unit = withContext(dispatchers.io) {
        dao.insert(
            VersionEntity(
                id = version.id,
                documentId = version.documentId,
                path = path,
                reason = version.tool,
                createdAt = version.createdAt,
                sizeBytes = version.sizeBytes,
                kind = version.kind,
            ),
        )
    }

    override suspend fun delete(versionId: String): Unit = withContext(dispatchers.io) { dao.delete(versionId) }

    override suspend fun documentIds(): List<String> = withContext(dispatchers.io) {
        dao.documentIds()
    }

    override suspend fun totalBytes(): Long = withContext(dispatchers.io) { dao.totalBytes() }

    private fun VersionEntity.toRecord(): VersionRecord = VersionRecord(
        id = id,
        documentId = documentId,
        tool = reason,
        createdAt = createdAt,
        sizeBytes = sizeBytes,
        kind = kind,
    )
}
