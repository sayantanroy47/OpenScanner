// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.database.HomeTileDao
import app.openscanner.core.database.HomeTileEntity
import app.openscanner.core.database.KitDao
import app.openscanner.core.database.KitEntity
import app.openscanner.core.database.KitItemEntity
import app.openscanner.core.database.KitRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * The `kit`, `kit_item` and `home_tile` tables, in memory, for tests of the kit and Home code above the DAOs.
 *
 * Every write bumps a counter the `observe…` flows depend on, which stands in for Room's invalidation tracker. The kit row's
 * counts are computed from the lines: a line is filled when it names a document, which the fake does not check for trash.
 */
class FakeKitStore {
    private val kitRows = LinkedHashMap<String, KitEntity>()
    private val itemRows = LinkedHashMap<String, KitItemEntity>()
    private val tileRows = LinkedHashMap<String, HomeTileEntity>()
    private val changes = MutableStateFlow(0)

    /** The `kit` and `kit_item` tables. */
    val kits: KitDao = FakeKitDao()

    /** The `home_tile` table. */
    val homeTiles: HomeTileDao = FakeHomeTileDao()

    /** Puts a kit row in without going through the repository. */
    fun seedKit(kit: KitEntity): FakeKitStore = apply {
        kitRows[kit.id] = kit
        publish()
    }

    /** Puts a checklist line in without going through the repository. */
    fun seedItem(item: KitItemEntity): FakeKitStore = apply {
        itemRows[item.id] = item
        publish()
    }

    /** The lines of one kit, in checklist order, as they are stored now. */
    fun itemsOf(kitId: String): List<KitItemEntity> =
        itemRows.values.filter { it.kitId == kitId }.sortedWith(compareBy<KitItemEntity>({ it.position }, { it.id }))

    /** The kit row with [id], or null. */
    fun kitRow(id: String): KitEntity? = kitRows[id]

    /** The home tile rows, in insertion order. */
    fun tileRows(): List<HomeTileEntity> = tileRows.values.toList()

    private fun publish() {
        changes.value = changes.value + 1
    }

    private fun rowsOf(): List<KitRow> = kitRows.values
        .sortedWith(compareBy<KitEntity>({ it.name.lowercase() }, { it.id }))
        .map { kit ->
            val lines = itemsOf(kit.id)
            KitRow(
                id = kit.id,
                name = kit.name,
                template = kit.template,
                sizeCapBytes = kit.sizeCapBytes,
                createdAt = kit.createdAt,
                updatedAt = kit.updatedAt,
                itemCount = lines.size,
                filledCount = lines.count { it.documentId != null },
            )
        }

    private inner class FakeKitDao : KitDao {
        override fun observeAll(): Flow<List<KitRow>> = changes.map { rowsOf() }

        override suspend fun byId(id: String): KitEntity? = kitRows[id]

        override fun observeEntity(id: String): Flow<KitEntity?> = changes.map { kitRows[id] }

        override fun observeItems(kitId: String): Flow<List<KitItemEntity>> = changes.map { itemsOf(kitId) }

        override suspend fun items(kitId: String): List<KitItemEntity> = itemsOf(kitId)

        override suspend fun item(id: String): KitItemEntity? = itemRows[id]

        override suspend fun insert(kit: KitEntity) {
            kitRows[kit.id] = kit
            publish()
        }

        override suspend fun update(kit: KitEntity) {
            kitRows[kit.id] = kit
            publish()
        }

        override suspend fun delete(id: String) {
            kitRows.remove(id)
            itemRows.values.removeAll { it.kitId == id }
            publish()
        }

        override suspend fun insertItems(items: List<KitItemEntity>) {
            items.forEach { itemRows[it.id] = it }
            publish()
        }

        override suspend fun updateItem(item: KitItemEntity) {
            itemRows[item.id] = item
            publish()
        }

        override suspend fun deleteItem(id: String) {
            itemRows.remove(id)
            publish()
        }

        override suspend fun setItemDocument(id: String, documentId: String?) {
            itemRows[id]?.let { itemRows[id] = it.copy(documentId = documentId) }
            publish()
        }

        override suspend fun rename(id: String, name: String, sortKey: String, now: Long): Int {
            val row = kitRows[id] ?: return 0
            kitRows[id] = row.copy(name = name, updatedAt = now).apply { this.sortKey = sortKey }
            publish()
            return 1
        }

        override suspend fun setSizeCap(id: String, sizeCapBytes: Long?, now: Long): Int {
            val row = kitRows[id] ?: return 0
            kitRows[id] = row.copy(sizeCapBytes = sizeCapBytes, updatedAt = now).apply { this.sortKey = row.sortKey }
            publish()
            return 1
        }
    }

    private inner class FakeHomeTileDao : HomeTileDao {
        override fun observeAll(): Flow<List<HomeTileEntity>> = changes.map { tileRows.values.sortedBy { it.position } }

        override suspend fun all(): List<HomeTileEntity> = tileRows.values.sortedBy { it.position }

        override suspend fun find(kind: String, targetId: String): HomeTileEntity? =
            tileRows.values.firstOrNull { it.kind == kind && it.targetId == targetId }

        override suspend fun insert(tile: HomeTileEntity) {
            tileRows[tile.id] = tile
            publish()
        }

        override suspend fun update(tile: HomeTileEntity) {
            tileRows[tile.id] = tile
            publish()
        }

        override suspend fun delete(kind: String, targetId: String) {
            tileRows.values.removeAll { it.kind == kind && it.targetId == targetId }
            publish()
        }

        override suspend fun maxPosition(): Int = tileRows.values.maxOfOrNull { it.position } ?: -1

        override suspend fun shiftFrom(position: Int) {
            tileRows.replaceAll { _, tile -> if (tile.position >= position) tile.copy(position = tile.position + 1) else tile }
            publish()
        }

        override suspend fun closeGapAfter(position: Int) {
            tileRows.replaceAll { _, tile -> if (tile.position > position) tile.copy(position = tile.position - 1) else tile }
            publish()
        }
    }
}
