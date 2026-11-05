// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.tag

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.DocumentTagEntity
import app.openscanner.core.database.TagDao
import app.openscanner.core.database.TagEntity
import app.openscanner.core.database.TagRow
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.NameSortKey
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * What a tag change added and removed, so [TagRepository.undo] can take it back exactly (FR-LIB-004).
 *
 * A bulk "add tag" records only the pairs it created: a document that already carried the tag is not part of the undo, so
 * undoing never removes a tag the person put there before.
 */
class TagChange internal constructor(
    internal val added: List<DocumentTagEntity>,
    internal val removed: List<DocumentTagEntity>,
) {
    /** How many documents' tag sets changed. */
    val documentCount: Int get() = (added.map { it.documentId } + removed.map { it.documentId }).distinct().size
}

/** A deleted tag with its links, for [TagRepository.restoreRemoved]. */
class TagRemoval internal constructor(
    internal val tag: TagEntity,
    internal val links: List<DocumentTagEntity>,
) {
    val name: String get() = tag.name
}

/**
 * Tags and the documents that carry them (FR-LIB-002). Names are unique without regard to case: asking for "tax" when "Tax"
 * exists gives back the existing tag rather than a second one.
 */
class TagRepository(
    private val tags: TagDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    fun observeAll(): Flow<List<Tag>> = tags.observeAll().map { rows -> rows.map(TagRow::toDomain) }

    /** The tags one document carries, by name. */
    fun observeOf(document: DocumentId): Flow<List<Tag>> =
        tags.observeOfDocument(document.value).map { rows -> rows.map(TagRow::toDomain) }

    /** Creates a tag, or returns the one already called [name]. A blank name is refused. */
    suspend fun create(name: String): OsResult<Tag> = withContext(dispatchers.io) {
        val clean = name.trim()
        if (clean.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_tag_name_empty"))
        val existing = named(clean)
        if (existing != null) return@withContext OsResult.success(existing.toDomain(0))
        runCatching {
            val row = TagEntity(id = Ids.tag().value, name = clean, createdAt = now())
            tags.insert(row)
            row.toDomain(0)
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_tag_create", it)) })
    }

    suspend fun rename(id: TagId, name: String): OsResult<Unit> = withContext(dispatchers.io) {
        val clean = name.trim()
        if (clean.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_tag_name_empty"))
        if (tags.byId(id.value) == null) return@withContext OsResult.failure(OsError.NotFound)
        val clash = named(clean, except = id.value)
        if (clash != null) return@withContext OsResult.failure(OsError.Failed("error_tag_exists"))
        runCatching { tags.rename(id.value, clean, NameSortKey.of(clean)) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_tag_rename", it)) })
    }

    /**
     * The tag already called [name] to a person ("Tax" and "tax", "Café" and "CAFÉ" are one name; "año" and "ano" are two), other than
     * [except]. The sort key finds the candidates with the index of the column; [NameSortKey.sameName] decides among them.
     */
    private suspend fun named(name: String, except: String? = null): TagEntity? =
        tags.withSortKey(NameSortKey.of(name)).firstOrNull { it.id != except && NameSortKey.sameName(it.name, name) }

    /** Deletes a tag and its links. The returned [TagRemoval] is what [restoreRemoved] needs to take it back. */
    suspend fun remove(id: TagId): OsResult<TagRemoval> = withContext(dispatchers.io) {
        val tag = tags.byId(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        runCatching {
            val links = tags.linksOfTag(id.value)
            tags.delete(id.value)
            TagRemoval(tag, links)
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_tag_delete", it)) })
    }

    suspend fun restoreRemoved(removal: TagRemoval): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            tags.insert(removal.tag)
            if (removal.links.isNotEmpty()) tags.link(removal.links)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_tag_restore", it)) })
    }

    /** For each tag, how many of [documents] carry it: what the tag picker shows for a selection (checked, some, or none). */
    suspend fun countsOf(documents: List<DocumentId>): Map<TagId, Int> = withContext(dispatchers.io) {
        if (documents.isEmpty()) return@withContext emptyMap()
        tags.linksOf(documents.map { it.value }).groupingBy { TagId(it.tagId) }.eachCount()
    }

    /** Gives every document in [documents] every tag in [tags]. Pairs already present are left alone and not recorded. */
    suspend fun assign(ids: List<DocumentId>, tagIds: List<TagId>): OsResult<TagChange> = withContext(dispatchers.io) {
        if (ids.isEmpty() || tagIds.isEmpty()) return@withContext OsResult.success(TagChange(emptyList(), emptyList()))
        runCatching {
            val present = tags.linksOf(ids.map { it.value }).map { it.documentId to it.tagId }.toSet()
            val added = ids.flatMap { document ->
                tagIds.map { tag -> DocumentTagEntity(document.value, tag.value) }
            }.filter { (it.documentId to it.tagId) !in present }.distinct()
            if (added.isNotEmpty()) tags.link(added)
            TagChange(added, emptyList())
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_tag_assign", it)) })
    }

    /** Takes [tagIds] off every document in [documents]. The returned change records the links that were there. */
    suspend fun unassign(documents: List<DocumentId>, tagIds: List<TagId>): OsResult<TagChange> =
        withContext(dispatchers.io) {
            if (documents.isEmpty() || tagIds.isEmpty()) return@withContext OsResult.success(TagChange(emptyList(), emptyList()))
            runCatching {
                val wanted = tagIds.map { it.value }.toSet()
                val removed = tags.linksOf(documents.map { it.value }).filter { it.tagId in wanted }
                // One transaction: a failure part-way leaves every link in place, not some removed with no undo for them.
                tags.changeLinks(remove = removed, add = emptyList())
                TagChange(emptyList(), removed)
            }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_tag_unassign", it)) })
        }

    /** Takes back an [assign] or an [unassign]: the links it added are removed and the links it removed are put back. */
    suspend fun undo(change: TagChange): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            tags.changeLinks(remove = change.added, add = change.removed)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_tag_undo", it)) })
    }
}

private fun TagRow.toDomain(): Tag = Tag(id = TagId(id), name = name, documentCount = documentCount)

private fun TagEntity.toDomain(documentCount: Int): Tag =
    Tag(id = TagId(id), name = name, documentCount = documentCount)
