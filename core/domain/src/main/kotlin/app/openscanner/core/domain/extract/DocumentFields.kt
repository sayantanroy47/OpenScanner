// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.DocumentFieldsDao
import app.openscanner.core.database.DocumentFieldsEntity
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * What was read off a card or a passport (M1 1.14, FR-CAP-020, FR-CAP-021).
 *
 * Stored as JSON beside the document ([DocumentFieldsRepository]); a later milestone moves the fields into the document's
 * custom fields, and this is the shape they move from.
 */
@Serializable
sealed interface DocumentFields {
    /** The contact details on a business card. */
    @Serializable
    @SerialName("contact")
    data class Contact(val draft: ContactDraft) : DocumentFields

    /** The machine-readable zone of a passport or identity card. */
    @Serializable
    @SerialName("passport")
    data class Passport(val mrz: MrzData) : DocumentFields

    /** The value of the `kind` column: what the JSON holds, readable without parsing it. */
    val kind: String
        get() = when (this) {
            is Contact -> "contact"
            is Passport -> "passport"
        }
}

/** Keeps [DocumentFields] with their document. */
class DocumentFieldsRepository(
    private val dao: DocumentFieldsDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    fun observe(documentId: DocumentId): Flow<DocumentFields?> =
        dao.observe(documentId.value).map { row -> row?.let(::decode) }

    suspend fun get(documentId: DocumentId): DocumentFields? = withContext(dispatchers.io) {
        dao.get(documentId.value)?.let(::decode)
    }

    suspend fun save(documentId: DocumentId, fields: DocumentFields) = withContext(dispatchers.io) {
        val json = JSON.encodeToString(DocumentFields.serializer(), fields)
        dao.upsert(DocumentFieldsEntity(documentId.value, fields.kind, json, now()))
    }

    suspend fun clear(documentId: DocumentId) = withContext(dispatchers.io) { dao.delete(documentId.value) }

    /** A row this build cannot read (written by a newer one) is no fields, not a crash. */
    private fun decode(row: DocumentFieldsEntity): DocumentFields? =
        runCatching { JSON.decodeFromString(DocumentFields.serializer(), row.json) }.getOrNull()

    private companion object {
        val JSON = Json {
            ignoreUnknownKeys = true
            classDiscriminator = "type"
        }
    }
}

/**
 * Reads a document's fields from its recognised text and keeps them (M1 1.14-02, 1.14-03).
 *
 * It runs at the end of the document pipeline, after every page has been read, because it needs the text and the word
 * boxes OCR recorded. Only a business card and a passport are read; any other document is left alone, and a document
 * whose text yields nothing keeps whatever it had (a page read once is not forgotten because a later pass was worse).
 */
class DocumentFieldsStage(
    private val documents: DocumentRepository,
    private val ocr: OcrJob,
    private val fields: DocumentFieldsRepository,
) {
    /** The fields kept for [documentId], as they change. */
    fun observe(documentId: DocumentId): Flow<DocumentFields?> = fields.observe(documentId)

    /** Reads [documentId]'s fields. True when something was found and kept. */
    suspend fun run(documentId: DocumentId): Boolean {
        val document = documents.document(documentId) ?: return false
        val found = when (document.docType) {
            DocumentType.BUSINESS_CARD -> contact(documentId)
            DocumentType.PASSPORT -> passport(documentId)
            else -> null
        } ?: return false
        fields.save(documentId, found)
        return true
    }

    private suspend fun contact(documentId: DocumentId): DocumentFields? {
        val drafts = documents.pages(documentId)
            .mapNotNull { ocr.readRecorded(it) }
            .map { ContactExtractor.extract(it) }
            .filterNot { it.isEmpty }
        val merged = drafts.reduceOrNull { front, back -> front.mergedWith(back) } ?: return null
        return DocumentFields.Contact(merged)
    }

    private suspend fun passport(documentId: DocumentId): DocumentFields? {
        val zone = documents.pages(documentId)
            .mapNotNull { ocr.readRecorded(it) }
            .mapNotNull { MrzFinder.find(it) }
            .maxByOrNull { zone -> zone.checks.count { it.valid } } ?: return null
        return DocumentFields.Passport(zone)
    }
}
