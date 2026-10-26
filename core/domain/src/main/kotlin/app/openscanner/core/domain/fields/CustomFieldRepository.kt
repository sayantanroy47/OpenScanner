// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.fields

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.CustomFieldDao
import app.openscanner.core.database.CustomFieldDefEntity
import app.openscanner.core.database.CustomFieldValueEntity
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.time.Clock

/** A custom typed field the person defined for one document type (FR-AI-007). [docType] is a `DocumentType` id. */
data class CustomFieldDef(
    val id: String,
    val docType: String,
    val name: String,
    val kind: FieldKind,
    val choices: List<String>,
    val sortOrder: Int,
)

/** Who put a field value on a document: the person, or the app from the text. */
enum class ValueSource { PERSON, AUTO }

/** The value of one custom field on one document. */
data class CustomFieldValue(
    val fieldId: String,
    val value: String,
    val source: ValueSource,
)

/**
 * The custom fields of each document type, and their values on each document (M6 6.1-05, FR-AI-007).
 *
 * A definition is a name, a kind and, for a choice field, its options. Its names are unique within its type, without regard to case,
 * so "Policy no" and "policy no" cannot be two fields. A value is always written through [CustomFieldRules.normalise], so a value
 * that does not parse as its kind is refused, and every stored value has the same canonical form.
 */
class CustomFieldRepository(
    private val dao: CustomFieldDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    fun observeDefs(docType: String): Flow<List<CustomFieldDef>> =
        dao.observeDefs(docType).map { rows -> rows.map(CustomFieldDefEntity::toDomain) }

    suspend fun defsFor(docType: String): List<CustomFieldDef> = withContext(dispatchers.io) {
        dao.defsFor(docType).map(CustomFieldDefEntity::toDomain)
    }

    suspend fun defById(id: String): CustomFieldDef? = withContext(dispatchers.io) {
        dao.defById(id)?.toDomain()
    }

    /**
     * Adds a field to [docType]. Null when the name is blank or too long, when another field of the type has the same name, or when a
     * choice field has fewer than two distinct options.
     *
     * The name check and the insert run under [defsLock]: the column has no unique index (a new one would need a migration), so two
     * adds of one name that overlapped could both pass the check otherwise.
     */
    suspend fun addDef(docType: String, name: String, kind: FieldKind, choices: List<String> = emptyList()): CustomFieldDef? =
        withContext(dispatchers.io) {
            val cleanName = name.trim()
            if (cleanName.isEmpty() || cleanName.length > MAX_NAME) return@withContext null
            val options = choices.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (kind == FieldKind.CHOICE && options.size < 2) return@withContext null
            defsLock.withLock {
                val existing = dao.defsFor(docType)
                if (existing.any { it.name.equals(cleanName, ignoreCase = true) }) return@withLock null
                val row = CustomFieldDefEntity(
                    id = newId(),
                    docType = docType,
                    name = cleanName,
                    kind = kind.name,
                    choices = if (kind == FieldKind.CHOICE) options.joinToString(SEPARATOR) else "",
                    sortOrder = existing.size,
                    createdAt = now(),
                )
                dao.insertDef(row)
                row.toDomain()
            }
        }

    private val defsLock = Mutex()

    /** Removes a field and every value of it, on every document. */
    suspend fun removeDef(id: String) = withContext(dispatchers.io) {
        dao.deleteDef(id)
    }

    fun observeValues(documentId: DocumentId): Flow<Map<String, CustomFieldValue>> =
        dao.observeValues(documentId.value).map { rows -> rows.associate { it.fieldId to it.toDomain() } }

    suspend fun valuesOf(documentId: DocumentId): Map<String, CustomFieldValue> = withContext(dispatchers.io) {
        dao.values(documentId.value).associate { it.fieldId to it.toDomain() }
    }

    /**
     * Stores [value] for field [fieldId] of [documentId], in its canonical form. False when the field does not exist or the value does not
     * parse as the field's kind; nothing is written then.
     */
    suspend fun setValue(documentId: DocumentId, fieldId: String, value: String, source: ValueSource): Boolean =
        withContext(dispatchers.io) {
            val def = dao.defById(fieldId)?.toDomain() ?: return@withContext false
            val canonical = CustomFieldRules.normalise(def.kind, value, def.choices) ?: return@withContext false
            dao.upsertValue(
                CustomFieldValueEntity(
                    documentId = documentId.value,
                    fieldId = fieldId,
                    value = canonical,
                    source = source.name,
                    updatedAt = now(),
                ),
            )
            true
        }

    suspend fun clearValue(documentId: DocumentId, fieldId: String) = withContext(dispatchers.io) {
        dao.deleteValue(documentId.value, fieldId)
    }

    companion object {
        const val MAX_NAME: Int = 60

        /** Choices are stored one per line-free separator: a record separator, which a person cannot type. */
        internal const val SEPARATOR: String = "\u001E"
    }
}

internal fun CustomFieldDefEntity.toDomain(): CustomFieldDef = CustomFieldDef(
    id = id,
    docType = docType,
    name = name,
    kind = runCatching { FieldKind.valueOf(kind) }.getOrDefault(FieldKind.TEXT),
    choices = choices.split(CustomFieldRepository.SEPARATOR).filter(String::isNotEmpty),
    sortOrder = sortOrder,
)

internal fun CustomFieldValueEntity.toDomain(): CustomFieldValue = CustomFieldValue(
    fieldId = fieldId,
    value = value,
    source = runCatching { ValueSource.valueOf(source) }.getOrDefault(ValueSource.PERSON),
)
