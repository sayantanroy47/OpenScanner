// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.files.FileStore
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.database.TrashItemDao
import app.openscanner.core.database.TrashItemEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import java.io.File

/**
 * The generic Trash's `trash_item` table in memory (Milestone R D3), for host tests of `TrashRepository` and the handlers
 * built on it. It keeps the rows, in the order the SQL promises (newest first, then id), so a test reads what a device would.
 */
class FakeTrashItemDao : TrashItemDao {
    private val rows = MutableStateFlow<Map<String, TrashItemEntity>>(emptyMap())

    /** Every row now, newest first: what a test asserts against. */
    val snapshot: List<TrashItemEntity> get() = ordered(rows.value.values)

    override fun observeAll(): Flow<List<TrashItemEntity>> = rows.map { ordered(it.values) }

    override suspend fun all(): List<TrashItemEntity> = snapshot

    override suspend fun byId(id: String): TrashItemEntity? = rows.value[id]

    override fun observeKind(kind: String): Flow<List<TrashItemEntity>> =
        rows.map { all -> ordered(all.values.filter { it.kind == kind }) }

    override suspend fun ofKind(kind: String): List<TrashItemEntity> = snapshot.filter { it.kind == kind }

    override suspend fun deletedBefore(cutoff: Long): List<TrashItemEntity> =
        rows.value.values.filter { it.deletedAt < cutoff }.sortedWith(compareBy({ it.deletedAt }, { it.id }))

    override fun observeTotalBytes(): Flow<Long> = rows.map { all -> all.values.sumOf { it.sizeBytes } }

    override fun observeKindCount(kind: String): Flow<Int> = rows.map { all -> all.values.count { it.kind == kind } }

    override fun observeCount(): Flow<Int> = rows.map { it.size }

    override suspend fun upsert(item: TrashItemEntity) {
        rows.update { it + (item.id to item) }
    }

    override suspend fun delete(id: String): Int {
        val present = id in rows.value
        rows.update { it - id }
        return if (present) 1 else 0
    }

    private fun ordered(values: Collection<TrashItemEntity>): List<TrashItemEntity> =
        values.sortedWith(compareByDescending<TrashItemEntity> { it.deletedAt }.thenBy { it.id })
}

/**
 * A real `TrashRepository` over [documents] and an in-memory `trash_item` table: what a view model test passes where the app
 * passes the graph's Trash. [handlers] are the kinds it can put back; none by default, which is what a test that only
 * deletes needs.
 */
fun trashOver(
    documents: DocumentRepository,
    items: FakeTrashItemDao = FakeTrashItemDao(),
    handlers: Set<TrashKindHandler> = emptySet(),
    dispatchers: AppDispatchers = TestDispatchers(eager = true),
    now: () -> Long = { 1_000L },
): TrashRepository = TrashRepository(items, documents, handlers, dispatchers, now)

/**
 * A Trash with nothing in it, over an empty document store and a throwaway folder: for a screen or view model test that
 * deletes something but is not about documents.
 */
fun emptyTrash(
    handlers: Set<TrashKindHandler> = emptySet(),
    items: FakeTrashItemDao = FakeTrashItemDao(),
    dispatchers: AppDispatchers = TestDispatchers(eager = true),
): TrashRepository {
    val store = FakeDocumentStore()
    val root = kotlin.io.path.createTempDirectory("trash").toFile().apply { deleteOnExit() }
    val files = FileStore(File(root, "files"), File(root, "cache"), dispatchers)
    val documents = DocumentRepository(store.documents, store.pages, store.versions, files, dispatchers)
    return trashOver(documents, items = items, handlers = handlers, dispatchers = dispatchers)
}
