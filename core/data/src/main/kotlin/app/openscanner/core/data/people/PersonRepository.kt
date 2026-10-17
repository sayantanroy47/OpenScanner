// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.people

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.toDomain
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.DocumentPersonEntity
import app.openscanner.core.database.PersonDao
import app.openscanner.core.database.PersonEntity
import app.openscanner.core.database.PersonRow
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Person
import app.openscanner.core.model.PersonDocument
import app.openscanner.core.model.PersonId
import app.openscanner.core.model.PersonKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * People, pets, vehicles and homes, and the documents assigned to them (FR-LIB-015).
 *
 * Only this class writes the `person` and `document_person` tables. An assignment may carry the date it expires, which is what the
 * entity's page reminds the person of when they open it: nothing is scheduled and nothing notifies.
 */
class PersonRepository(
    private val people: PersonDao,
    private val documents: DocumentDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** Every entity, by name, with the live documents assigned to each. */
    fun observeAll(): Flow<List<Person>> = people.observeAll().map { rows -> rows.map(PersonRow::toDomain) }

    /** The entities one document is assigned to. */
    fun observeOfDocument(document: DocumentId): Flow<List<Person>> =
        people.observeOfDocument(document.value).map { rows -> rows.map(PersonRow::toDomain) }

    /** The live documents assigned to one entity, the soonest expiry first. */
    fun observeDocuments(person: PersonId): Flow<List<PersonDocument>> =
        people.observeDocuments(person.value).map { rows ->
            rows.map { row ->
                PersonDocument(
                    document = row.document.toDomain(),
                    expiresAt = row.expiresAt?.let(Instant::fromEpochMilliseconds),
                )
            }
        }

    /** Creates an entity of [kind]. A blank or over-long name is refused. */
    suspend fun create(name: String, kind: PersonKind): OsResult<Person> = withContext(dispatchers.io) {
        val clean = PersonName.clean(name) ?: return@withContext OsResult.failure(OsError.Failed("error_person_name"))
        runCatching {
            val stamp = now()
            val row = PersonEntity(
                id = Ids.person().value,
                kind = kind.storedName,
                name = clean,
                createdAt = stamp,
                updatedAt = stamp,
            )
            people.insert(row)
            Person(
                id = PersonId(row.id),
                kind = kind,
                name = clean,
                documentCount = 0,
                createdAt = Instant.fromEpochMilliseconds(stamp),
                updatedAt = Instant.fromEpochMilliseconds(stamp),
            )
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_person_save", it)) })
    }

    /** Renames an entity. */
    suspend fun rename(id: PersonId, name: String): OsResult<Unit> = withContext(dispatchers.io) {
        val row = people.byId(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        val clean = PersonName.clean(name) ?: return@withContext OsResult.failure(OsError.Failed("error_person_name"))
        runCatching { people.update(row.copy(name = clean, updatedAt = now())) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_person_save", it)) })
    }

    /** Deletes an entity. Its assignments go with it; the documents themselves stay. The screen asks first. */
    suspend fun delete(id: PersonId): OsResult<Unit> = withContext(dispatchers.io) {
        if (people.byId(id.value) == null) return@withContext OsResult.failure(OsError.NotFound)
        runCatching { people.delete(id.value) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_person_delete", it)) })
    }

    /**
     * Assigns live documents to [person], each with [expiresAt] when given. A document already assigned keeps its place and its
     * date is set to [expiresAt] only when one is given.
     */
    suspend fun assign(
        documents: List<DocumentId>,
        person: PersonId,
        expiresAt: Instant? = null,
    ): OsResult<Unit> = withContext(dispatchers.io) {
        if (people.byId(person.value) == null) return@withContext OsResult.failure(OsError.NotFound)
        val live = documents.filter { id ->
            val row = this@PersonRepository.documents.byId(id.value)
            row != null && row.trashedAt == null
        }
        if (live.isEmpty()) return@withContext OsResult.failure(OsError.NotFound)
        runCatching {
            val stamp = now()
            people.assign(
                live.map { id ->
                    DocumentPersonEntity(
                        documentId = id.value,
                        personId = person.value,
                        expiresAt = expiresAt?.toEpochMilliseconds(),
                        createdAt = stamp,
                    )
                },
            )
            if (expiresAt != null) {
                live.forEach { id -> people.setExpiry(id.value, person.value, expiresAt.toEpochMilliseconds()) }
            }
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_person_assign", it)) })
    }

    /** Takes one document off an entity. */
    suspend fun unassign(document: DocumentId, person: PersonId): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching { people.unassign(document.value, person.value) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_person_assign", it)) })
    }

    /** Sets or clears the expiry date of one assignment. The assignment must exist. */
    suspend fun setExpiry(document: DocumentId, person: PersonId, expiresAt: Instant?): OsResult<Unit> =
        withContext(dispatchers.io) {
            if (people.assignment(document.value, person.value) == null) {
                return@withContext OsResult.failure(OsError.NotFound)
            }
            runCatching { people.setExpiry(document.value, person.value, expiresAt?.toEpochMilliseconds()) }
                .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_person_expiry", it)) })
        }
}

/** The rules an entity's name follows, kept apart so they can be tested without a database. */
object PersonName {
    /** A name longer than this is not a name; the limit keeps a tile's title on one line. */
    const val MAX_LENGTH: Int = 80

    /** The name with its ends trimmed, or null when it is blank or too long. */
    fun clean(name: String): String? {
        val trimmed = name.trim().replace(Regex("\\s+"), " ")
        return if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) null else trimmed
    }
}

private fun PersonRow.toDomain(): Person = Person(
    id = PersonId(id),
    kind = PersonKind.fromStored(kind),
    name = name,
    documentCount = documentCount,
    createdAt = Instant.fromEpochMilliseconds(createdAt),
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
)
