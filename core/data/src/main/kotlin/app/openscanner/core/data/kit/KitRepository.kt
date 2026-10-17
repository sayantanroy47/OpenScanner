// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.kit

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.KitDao
import app.openscanner.core.database.KitEntity
import app.openscanner.core.database.KitItemEntity
import app.openscanner.core.database.KitRow
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Kit
import app.openscanner.core.model.KitId
import app.openscanner.core.model.KitItem
import app.openscanner.core.model.KitItemId
import app.openscanner.core.model.KitTemplate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Application kits (FR-LIB-017): a named checklist of documents for one application (a visa, a loan), each line answered by one
 * document, and each fitted under its own size cap when the kit is exported.
 *
 * Only this class writes the `kit` and `kit_item` tables. A kit made from a template starts with the template's lines, empty; the
 * person fills them. Deleting a document leaves its line empty, not removed, because the checklist is what the application asks for.
 */
class KitRepository(
    private val kits: KitDao,
    private val documents: DocumentDao,
    private val dispatchers: AppDispatchers,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** Every kit, by name, with how many of its lines are filled. */
    fun observeKits(): Flow<List<Kit>> = kits.observeAll().map { rows -> rows.map(KitRow::toDomain) }

    /** One kit, or null when it is gone. */
    fun observeKit(id: KitId): Flow<Kit?> =
        kits.observeAll().map { rows -> rows.firstOrNull { it.id == id.value }?.toDomain() }

    /** The checklist lines of one kit, in order. */
    fun observeItems(id: KitId): Flow<List<KitItem>> =
        kits.observeItems(id.value).map { rows -> rows.map(KitItemEntity::toDomain) }

    /** The lines of one kit, in order, read once. */
    suspend fun items(id: KitId): List<KitItem> = withContext(dispatchers.io) {
        kits.items(id.value).map(KitItemEntity::toDomain)
    }

    /**
     * Creates a kit. A [template] starts it with that template's lines; without one the kit is empty and lines are added by hand.
     * [sizeCapBytes] is the default cap for every line; null means no cap.
     */
    suspend fun create(name: String, template: KitTemplate?, sizeCapBytes: Long?): OsResult<Kit> =
        withContext(dispatchers.io) {
            val clean = KitText.name(name) ?: return@withContext OsResult.failure(OsError.Failed("error_kit_name"))
            if (sizeCapBytes != null && sizeCapBytes <= 0L) return@withContext OsResult.failure(OsError.Failed("error_kit_cap"))
            runCatching {
                val stamp = now()
                val id = Ids.kit()
                kits.insert(
                    KitEntity(
                        id = id.value,
                        name = clean,
                        template = template?.name,
                        sizeCapBytes = sizeCapBytes,
                        createdAt = stamp,
                        updatedAt = stamp,
                    ),
                )
                val keys = template?.itemKeys.orEmpty()
                if (keys.isNotEmpty()) {
                    kits.insertItems(
                        keys.mapIndexed { index, key ->
                            KitItemEntity(
                                id = Ids.kitItem().value,
                                kitId = id.value,
                                label = key,
                                templateKey = key,
                                documentId = null,
                                position = index,
                                capBytes = null,
                            )
                        },
                    )
                }
                Kit(
                    id = id,
                    name = clean,
                    template = template,
                    sizeCapBytes = sizeCapBytes,
                    itemCount = keys.size,
                    filledCount = 0,
                    createdAt = Instant.fromEpochMilliseconds(stamp),
                    updatedAt = Instant.fromEpochMilliseconds(stamp),
                )
            }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_kit_save", it)) })
        }

    /** Renames a kit. */
    suspend fun rename(id: KitId, name: String): OsResult<Unit> = withContext(dispatchers.io) {
        val row = kits.byId(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        val clean = KitText.name(name) ?: return@withContext OsResult.failure(OsError.Failed("error_kit_name"))
        runCatching { kits.update(row.copy(name = clean, updatedAt = now())) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_kit_save", it)) })
    }

    /** Sets or clears the default size cap of a kit. */
    suspend fun setSizeCap(id: KitId, sizeCapBytes: Long?): OsResult<Unit> = withContext(dispatchers.io) {
        val row = kits.byId(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        if (sizeCapBytes != null && sizeCapBytes <= 0L) return@withContext OsResult.failure(OsError.Failed("error_kit_cap"))
        runCatching { kits.update(row.copy(sizeCapBytes = sizeCapBytes, updatedAt = now())) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_kit_save", it)) })
    }

    /** Deletes a kit and its checklist. The documents themselves are not touched. */
    suspend fun delete(id: KitId): OsResult<Unit> = withContext(dispatchers.io) {
        if (kits.byId(id.value) == null) return@withContext OsResult.failure(OsError.NotFound)
        runCatching { kits.delete(id.value) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_kit_delete", it)) })
    }

    /** Adds a line to the end of a kit's checklist. */
    suspend fun addItem(kit: KitId, label: String): OsResult<KitItem> = withContext(dispatchers.io) {
        if (kits.byId(kit.value) == null) return@withContext OsResult.failure(OsError.NotFound)
        val clean = KitText.name(label) ?: return@withContext OsResult.failure(OsError.Failed("error_kit_item_label"))
        runCatching {
            val position = kits.items(kit.value).size
            val row = KitItemEntity(
                id = Ids.kitItem().value,
                kitId = kit.value,
                label = clean,
                templateKey = null,
                documentId = null,
                position = position,
                capBytes = null,
            )
            kits.insertItems(listOf(row))
            row.toDomain()
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_kit_save", it)) })
    }

    /** Answers a line with a live document, or empties it with null. */
    suspend fun setItemDocument(item: KitItemId, document: DocumentId?): OsResult<Unit> = withContext(dispatchers.io) {
        if (kits.item(item.value) == null) return@withContext OsResult.failure(OsError.NotFound)
        if (document != null) {
            val row = documents.byId(document.value)
            if (row == null || row.trashedAt != null) return@withContext OsResult.failure(OsError.NotFound)
        }
        runCatching { kits.setItemDocument(item.value, document?.value) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_kit_save", it)) })
    }

    /** Sets the size cap of one line, or clears it so the kit's default applies. */
    suspend fun setItemCap(item: KitItemId, capBytes: Long?): OsResult<Unit> = withContext(dispatchers.io) {
        val row = kits.item(item.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        if (capBytes != null && capBytes <= 0L) return@withContext OsResult.failure(OsError.Failed("error_kit_cap"))
        runCatching { kits.updateItem(row.copy(capBytes = capBytes)) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_kit_save", it)) })
    }

    /** Removes one line from a kit's checklist. */
    suspend fun removeItem(item: KitItemId): OsResult<Unit> = withContext(dispatchers.io) {
        val row = kits.item(item.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        runCatching {
            kits.deleteItem(row.id)
            renumber(row.kitId)
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_kit_delete", it)) })
    }

    /** Moves a line one place up (delta -1) or down (delta 1). A move past either end does nothing. */
    suspend fun moveItem(item: KitItemId, delta: Int): OsResult<Unit> = withContext(dispatchers.io) {
        val row = kits.item(item.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        val ordered = kits.items(row.kitId).map { it.id }
        val moved = KitOrder.moved(ordered, row.id, delta) ?: return@withContext OsResult.success(Unit)
        runCatching {
            val byId = kits.items(row.kitId).associateBy { it.id }
            moved.forEachIndexed { index, id ->
                val current = byId.getValue(id)
                if (current.position != index) kits.updateItem(current.copy(position = index))
            }
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_kit_save", it)) })
    }

    /** Puts a kit's remaining lines back in 0..n-1 order after one was removed. */
    private suspend fun renumber(kitId: String) {
        kits.items(kitId).forEachIndexed { index, line ->
            if (line.position != index) kits.updateItem(line.copy(position = index))
        }
    }
}

/** The rules a kit's and its lines' names follow. */
object KitText {
    /** A name longer than this is not a name; it keeps a card's title on one line. */
    const val MAX_LENGTH: Int = 80

    /** The name with its ends trimmed, or null when it is blank or too long. */
    fun name(value: String): String? {
        val trimmed = value.trim().replace(Regex("\\s+"), " ")
        return if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) null else trimmed
    }
}

/** The order of a checklist, kept apart so the move can be tested without a database. */
object KitOrder {
    /**
     * The ids in the order they would sit after [id] moves by [delta] places, or null when the move is nothing (delta 0, or past
     * either end, or [id] is not listed).
     */
    fun moved(ids: List<String>, id: String, delta: Int): List<String>? {
        val from = ids.indexOf(id)
        if (from < 0 || delta == 0) return null
        val to = from + delta
        if (to !in ids.indices) return null
        return ids.toMutableList().also { list ->
            list.removeAt(from)
            list.add(to, id)
        }
    }
}

private fun KitRow.toDomain(): Kit = Kit(
    id = KitId(id),
    name = name,
    template = template?.let { runCatching { KitTemplate.valueOf(it) }.getOrNull() },
    sizeCapBytes = sizeCapBytes,
    itemCount = itemCount,
    filledCount = filledCount,
    createdAt = Instant.fromEpochMilliseconds(createdAt),
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
)

internal fun KitItemEntity.toDomain(): KitItem = KitItem(
    id = KitItemId(id),
    kitId = KitId(kitId),
    label = label,
    templateKey = templateKey,
    documentId = documentId?.let(::DocumentId),
    position = position,
    capBytes = capBytes,
)
