// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.database.AiChangeDao
import app.openscanner.core.database.AiChangeEntity
import app.openscanner.core.database.ClassifierDao
import app.openscanner.core.database.ClassifierExampleEntity
import app.openscanner.core.database.CorrespondentDao
import app.openscanner.core.database.CorrespondentEntity
import app.openscanner.core.database.CorrespondentRow
import app.openscanner.core.database.CustomFieldDao
import app.openscanner.core.database.CustomFieldDefEntity
import app.openscanner.core.database.CustomFieldValueEntity
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.IssuerValueRow
import app.openscanner.core.database.LogoRow
import app.openscanner.core.database.SuggestionDao
import app.openscanner.core.database.SuggestionEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * In-memory stand-ins for the five suggestion-era DAOs (test code only, ADR-0014 section 2.1 rule 5). They keep the semantics the
 * real queries have that the code relies on: an insert that IGNOREs an existing id, a REPLACE that keeps one row per key, a
 * case-sensitive match on the correspondent key, and pending-only queries. Anything the product does not call returns empty.
 *
 * [issuers] stands in for the `extracted_field` rows of every document, which the correspondent queries read; the test supplies
 * them from the extracted-field repository so both sides agree.
 */
class FakeSuggestStore(
    private val issuers: suspend () -> List<IssuerValueRow> = { emptyList() },
) {
    private val revision = MutableStateFlow(0)

    private fun changed() {
        revision.value = revision.value + 1
    }

    private val suggestionRows = LinkedHashMap<String, SuggestionEntity>()
    private val historyRows = LinkedHashMap<String, AiChangeEntity>()
    private val exampleRows = LinkedHashMap<Pair<String, String>, ClassifierExampleEntity>()
    private val correspondentRows = LinkedHashMap<String, CorrespondentEntity>()
    private val documentCorrespondent = HashMap<String, String?>()
    private val defRows = LinkedHashMap<String, CustomFieldDefEntity>()
    private val valueRows = LinkedHashMap<Pair<String, String>, CustomFieldValueEntity>()

    /** The rows currently held, for assertions. */
    val suggestionsNow: List<SuggestionEntity> get() = suggestionRows.values.toList()
    val historyNow: List<AiChangeEntity> get() = historyRows.values.toList()
    val examplesNow: List<ClassifierExampleEntity> get() = exampleRows.values.toList()
    val correspondentsNow: List<CorrespondentEntity> get() = correspondentRows.values.toList()

    val suggestions: SuggestionDao = object : SuggestionDao {
        override fun observePending(): Flow<List<SuggestionEntity>> = revision.map {
            suggestionRows.values.filter { it.status == "PENDING" }.sortedWith(
                compareByDescending<SuggestionEntity> { it.confidence }.thenByDescending { it.createdAt }.thenBy { it.id },
            )
        }

        override fun observePendingCount(): Flow<Int> = revision.map { suggestionRows.values.count { it.status == "PENDING" } }

        override suspend fun byId(id: String): SuggestionEntity? = suggestionRows[id]

        override suspend fun forDocument(documentId: String): List<SuggestionEntity> =
            suggestionRows.values.filter { it.documentId == documentId }.sortedBy { it.createdAt }

        override suspend fun insertAll(rows: List<SuggestionEntity>) {
            rows.forEach { row -> suggestionRows.putIfAbsent(row.id, row) }
            changed()
        }

        override suspend fun deletePendingOfKind(documentId: String, kind: String) {
            suggestionRows.values.removeAll { it.documentId == documentId && it.status == "PENDING" && it.kind == kind }
            changed()
        }

        override suspend fun deletePendingOtherThan(documentId: String, kind: String) {
            suggestionRows.values.removeAll { it.documentId == documentId && it.status == "PENDING" && it.kind != kind }
            changed()
        }

        override suspend fun resolve(id: String, status: String, value: String, resolvedAt: Long) {
            val row = suggestionRows[id] ?: return
            suggestionRows[id] = row.copy(status = status, value = value, resolvedAt = resolvedAt)
            changed()
        }
    }

    val history: AiChangeDao = object : AiChangeDao {
        override fun observeRecent(limit: Int): Flow<List<AiChangeEntity>> = revision.map {
            historyRows.values.sortedWith(compareByDescending<AiChangeEntity> { it.createdAt }.thenByDescending { it.id }).take(limit)
        }

        override suspend fun byId(id: String): AiChangeEntity? = historyRows[id]

        // Newest first, as the DAO's ORDER BY createdAt DESC gives: rows are kept in the order they were written, so reversed.
        override suspend fun forDocument(documentId: String): List<AiChangeEntity> =
            historyRows.values.filter { it.documentId == documentId }.asReversed()

        override suspend fun insert(row: AiChangeEntity) {
            check(!historyRows.containsKey(row.id)) { "duplicate change id ${row.id}" }
            historyRows[row.id] = row
            changed()
        }

        override suspend fun markUndone(id: String, undoneAt: Long) {
            val row = historyRows[id] ?: return
            historyRows[id] = row.copy(undoneAt = undoneAt)
            changed()
        }
    }

    val classifier: ClassifierDao = object : ClassifierDao {
        override suspend fun examples(labelKind: String): List<ClassifierExampleEntity> =
            exampleRows.values.filter { it.labelKind == labelKind }.sortedWith(compareBy({ it.learnedAt }, { it.documentId }))

        override suspend fun forDocument(documentId: String): List<ClassifierExampleEntity> =
            exampleRows.values.filter { it.documentId == documentId }

        override suspend fun upsert(row: ClassifierExampleEntity) {
            exampleRows[row.documentId to row.labelKind] = row
        }

        override suspend fun count(labelKind: String): Int = exampleRows.values.count { it.labelKind == labelKind }

        override suspend fun forget(documentId: String, labelKind: String) {
            exampleRows.remove(documentId to labelKind)
        }
    }

    val correspondents: CorrespondentDao = object : CorrespondentDao {
        override fun observeAll(): Flow<List<CorrespondentRow>> = revision.map {
            correspondentRows.values.sortedBy { it.name.lowercase() }.map { row ->
                CorrespondentRow(
                    id = row.id,
                    name = row.name,
                    taxId = row.taxId,
                    iban = row.iban,
                    documentCount = documentCorrespondent.values.count { it == row.id },
                )
            }
        }

        override suspend fun byId(id: String): CorrespondentEntity? = correspondentRows[id]

        override suspend fun byKey(matchKey: String): CorrespondentEntity? =
            correspondentRows.values.firstOrNull { it.matchKey == matchKey }

        override suspend fun insert(row: CorrespondentEntity) {
            check(correspondentRows.values.none { it.matchKey == row.matchKey }) { "duplicate key ${row.matchKey}" }
            correspondentRows[row.id] = row
            changed()
        }

        override suspend fun setIdentifiers(id: String, taxId: String?, iban: String?) {
            val row = correspondentRows[id] ?: return
            correspondentRows[id] = row.copy(taxId = taxId, iban = iban)
            changed()
        }

        override suspend fun byIdentifier(iban: String?, taxId: String?): CorrespondentEntity? =
            correspondentRows.values.firstOrNull { row ->
                (iban != null && row.iban == iban) || (taxId != null && row.taxId == taxId)
            }

        override suspend fun clearDocuments(correspondentId: String) {
            documentCorrespondent.replaceAll { _, value -> if (value == correspondentId) null else value }
        }

        override suspend fun delete(id: String) {
            correspondentRows.remove(id)
            changed()
        }

        override fun observeDocuments(correspondentId: String): Flow<List<DocumentEntity>> = flowOf(emptyList())

        override suspend fun setForDocument(documentId: String, correspondentId: String?) {
            documentCorrespondent[documentId] = correspondentId
            changed()
        }

        override suspend fun correspondentOf(documentId: String): String? = documentCorrespondent[documentId]

        override suspend fun withLogos(): List<LogoRow> =
            correspondentRows.values.mapNotNull { row -> row.logoHash?.let { LogoRow(row.id, row.name, it) } }

        override suspend fun setLogo(id: String, logoHash: Long) {
            val row = correspondentRows[id] ?: return
            correspondentRows[id] = row.copy(logoHash = logoHash)
            changed()
        }

        override suspend fun issuerValues(): List<IssuerValueRow> = issuers()
    }

    val customFields: CustomFieldDao = object : CustomFieldDao {
        override fun observeDefs(docType: String): Flow<List<CustomFieldDefEntity>> = revision.map { defsOf(docType) }

        override suspend fun defsFor(docType: String): List<CustomFieldDefEntity> = defsOf(docType)

        override suspend fun defById(id: String): CustomFieldDefEntity? = defRows[id]

        override suspend fun insertDef(row: CustomFieldDefEntity) {
            defRows[row.id] = row
            changed()
        }

        // deleteDef is the interface's transactional default (values, then the definition), so the shipped order is what runs here.
        override suspend fun deleteDefRow(id: String) {
            defRows.remove(id)
            changed()
        }

        override suspend fun deleteValuesOfField(fieldId: String) {
            valueRows.keys.removeAll { it.second == fieldId }
            changed()
        }

        override fun observeValues(documentId: String): Flow<List<CustomFieldValueEntity>> = revision.map {
            valueRows.values.filter { it.documentId == documentId }
        }

        override suspend fun values(documentId: String): List<CustomFieldValueEntity> =
            valueRows.values.filter { it.documentId == documentId }

        override suspend fun upsertValue(row: CustomFieldValueEntity) {
            valueRows[row.documentId to row.fieldId] = row
            changed()
        }

        override suspend fun deleteValue(documentId: String, fieldId: String) {
            valueRows.remove(documentId to fieldId)
            changed()
        }
    }

    private fun defsOf(docType: String): List<CustomFieldDefEntity> =
        defRows.values.filter { it.docType == docType }.sortedWith(compareBy({ it.sortOrder }, { it.name.lowercase() }))
}
