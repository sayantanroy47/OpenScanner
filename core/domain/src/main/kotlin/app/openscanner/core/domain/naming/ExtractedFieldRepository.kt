// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.ExtractedFieldDao
import app.openscanner.core.database.ExtractedFieldEntity
import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * Keeps the values read from each document's text, with their pages, boxes and confidence (M1 2.3-02, 2.3-03).
 *
 * A document's values are replaced as a whole each time its text is read, so a page read again does not leave an old date
 * beside a new one, and a document whose text now gives nothing has no values rather than stale ones.
 */
class ExtractedFieldRepository(
    private val dao: ExtractedFieldDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The values kept for [documentId], as they change. */
    fun observe(documentId: DocumentId): Flow<List<ExtractedField>> =
        dao.observe(documentId.value).map { rows -> rows.mapNotNull(::toDomain) }

    suspend fun get(documentId: DocumentId): List<ExtractedField> = withContext(dispatchers.io) {
        dao.get(documentId.value).mapNotNull(::toDomain)
    }

    /** Replaces the values kept for [documentId] with [fields]. */
    suspend fun replace(documentId: DocumentId, fields: Collection<ExtractedField>) = withContext(dispatchers.io) {
        val stamp = now()
        dao.replaceFor(
            documentId.value,
            fields.map { field ->
                ExtractedFieldEntity(
                    documentId = documentId.value,
                    pageId = field.pageId,
                    field = field.field.name,
                    value = field.value,
                    literal = field.literal,
                    pageIndex = field.pageIndex,
                    boxLeft = field.box.left,
                    boxTop = field.box.top,
                    boxRight = field.box.right,
                    boxBottom = field.box.bottom,
                    confidence = field.confidence,
                    extractedAt = stamp,
                )
            },
        )
    }

    /**
     * Settles one field's value at [confidence]: the person accepted it or corrected it (M6 6.1-01). The row keeps its page and box,
     * so the details sheet still shows where the value came from.
     */
    suspend fun settle(documentId: DocumentId, field: MetadataField, value: String, confidence: Float) = withContext(dispatchers.io) {
        dao.setValue(documentId.value, field.name, value, confidence)
    }

    /** The current value and confidence of one field, or null when the document has none for it. */
    suspend fun valueOf(documentId: DocumentId, field: MetadataField): ExtractedField? = get(documentId).firstOrNull { it.field == field }

    /** A row this build cannot read (a field a newer build added) is no value, not a crash. */
    private fun toDomain(row: ExtractedFieldEntity): ExtractedField? {
        val field = MetadataField.entries.firstOrNull { it.name == row.field } ?: return null
        return ExtractedField(
            field = field,
            value = row.value,
            confidence = row.confidence,
            pageId = row.pageId,
            pageIndex = row.pageIndex,
            box = PageBox(row.boxLeft, row.boxTop, row.boxRight, row.boxBottom),
            literal = row.literal,
        )
    }
}
