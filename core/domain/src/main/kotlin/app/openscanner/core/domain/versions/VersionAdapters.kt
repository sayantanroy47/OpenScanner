// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.versions

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.VersionDao
import app.openscanner.core.database.VersionEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.VersionId
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
import kotlinx.coroutines.withContext
import java.io.File

/** The version rows on the app database. */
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
            ),
        )
    }

    override suspend fun delete(versionId: String): Unit = withContext(dispatchers.io) { dao.delete(versionId) }

    private fun VersionEntity.toRecord(): VersionRecord = VersionRecord(
        id = id,
        documentId = documentId,
        tool = reason,
        createdAt = createdAt,
        sizeBytes = sizeBytes,
    )
}

/** The version files of PDF documents, through the document repository, and the editor that reads a page count. */
class RepositoryVersionFiles(
    private val repository: DocumentRepository,
    private val editor: PdfEditor,
    private val dispatchers: AppDispatchers,
) : VersionFiles {
    override fun versionFile(documentId: String, versionId: String): File =
        repository.pdfVersionFile(DocumentId(documentId), VersionId(versionId))

    override fun currentFile(documentId: String): File? = repository.pdfOriginalFile(DocumentId(documentId)).takeIf { it.isFile }

    override fun workFile(documentId: String): File = repository.pdfWorkFile(DocumentId(documentId))

    override suspend fun copy(documentId: String, target: File): Boolean {
        target.parentFile?.mkdirs()
        return repository.copyPdfOriginal(DocumentId(documentId), target)
    }

    override suspend fun adopt(documentId: String, source: File, pageCount: Int): Boolean =
        repository.replacePdfFile(DocumentId(documentId), source, pageCount).isSuccess

    override suspend fun pageCount(file: File): Int? = withContext(dispatchers.io) {
        when (val opened = editor.inspect(file.absolutePath, null)) {
            is PdfOpenResult.Opened -> opened.info.pageCount
            else -> null
        }
    }

    override suspend fun remove(path: String) {
        repository.removeVersionFile(path)
    }
}
