// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.home

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.HomeTileDao
import app.openscanner.core.database.HomeTileEntity
import app.openscanner.core.model.HomeTile
import app.openscanner.core.model.HomeTileKind
import app.openscanner.core.model.Ids
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * The tiles pinned to Home (FR-UX-013): folders, kits, people and the IDs & Cards shelf, in the order the person put them.
 *
 * Only this class writes the `home_tile` table. A tile names its target without a foreign key, so a folder or kit that goes
 * away leaves a tile that [HomeOrder.visible] simply does not draw; nothing has to remember to clean up after it.
 */
class HomeTileRepository(
    private val tiles: HomeTileDao,
    private val dispatchers: AppDispatchers,
) {
    /** Every pinned tile in the order it sits on Home. */
    fun observeTiles(): Flow<List<HomeTile>> = tiles.observeAll().map { rows -> rows.mapNotNull(HomeTileEntity::toDomain) }

    /** Whether something is already pinned, for the "Pin to Home" or "Unpin" label. */
    suspend fun isPinned(kind: HomeTileKind, targetId: String): Boolean = withContext(dispatchers.io) {
        tiles.find(kind.storedName, targetId) != null
    }

    /** Pins a target to the end of Home. Pinning something already pinned changes nothing. */
    suspend fun pin(kind: HomeTileKind, targetId: String): OsResult<Unit> = withContext(dispatchers.io) {
        if (targetId.isBlank()) return@withContext OsResult.failure(OsError.NotFound)
        if (tiles.find(kind.storedName, targetId) != null) return@withContext OsResult.success(Unit)
        runCatching {
            tiles.insert(
                HomeTileEntity(
                    id = Ids.homeTile(),
                    kind = kind.storedName,
                    targetId = targetId,
                    position = tiles.maxPosition() + 1,
                ),
            )
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_home_pin", it)) })
    }

    /** Takes a target off Home. Tiles after it move up so the positions stay in order. */
    suspend fun unpin(kind: HomeTileKind, targetId: String): OsResult<Unit> = withContext(dispatchers.io) {
        runCatching {
            tiles.delete(kind.storedName, targetId)
            renumber()
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_home_unpin", it)) })
    }

    /**
     * Pins a target back at [position], the Undo of [unpin] (Milestone R, Y1): the tiles from there on move along one place.
     * Pinning something already pinned changes nothing.
     */
    suspend fun pinAt(kind: HomeTileKind, targetId: String, position: Int): OsResult<Unit> = withContext(dispatchers.io) {
        if (targetId.isBlank()) return@withContext OsResult.failure(OsError.NotFound)
        if (tiles.find(kind.storedName, targetId) != null) return@withContext OsResult.success(Unit)
        runCatching {
            val rows = tiles.all()
            val at = position.coerceIn(0, rows.size)
            rows.drop(at).asReversed().forEach { row -> tiles.update(row.copy(position = row.position + 1)) }
            tiles.insert(HomeTileEntity(id = Ids.homeTile(), kind = kind.storedName, targetId = targetId, position = at))
            renumber()
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_home_pin", it)) })
    }

    /** Moves one tile one place up (delta -1) or down (delta 1). A move past either end does nothing. */
    suspend fun move(tileId: String, delta: Int): OsResult<Unit> = withContext(dispatchers.io) {
        val rows = tiles.all()
        val moved = HomeOrder.moved(rows.map { it.id }, tileId, delta) ?: return@withContext OsResult.success(Unit)
        runCatching {
            val byId = rows.associateBy { it.id }
            moved.forEachIndexed { index, id ->
                val row = byId.getValue(id)
                if (row.position != index) tiles.update(row.copy(position = index))
            }
        }.fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_home_move", it)) })
    }

    private suspend fun renumber() {
        tiles.all().forEachIndexed { index, row ->
            if (row.position != index) tiles.update(row.copy(position = index))
        }
    }
}

/** The order of Home's tiles, kept apart so it can be tested without a database. */
object HomeOrder {
    /**
     * The ids in the order they would sit after the tile [id] moves by [delta], or null when the move is nothing (delta 0, past either
     * end, or [id] is not listed).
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

    /**
     * The tiles Home should draw: those whose target is one of [live] (the folder, kit or person still exists), in their order.
     * [live] holds `kind to targetId` pairs. The shelf is always live.
     */
    fun visible(tiles: List<HomeTile>, live: Set<Pair<HomeTileKind, String>>): List<HomeTile> = tiles
        .filter { tile -> tile.kind == HomeTileKind.SHELF || (tile.kind to tile.targetId) in live }
        .sortedBy { it.position }
}

private fun HomeTileEntity.toDomain(): HomeTile? {
    val kind = HomeTileKind.fromStored(kind) ?: return null
    return HomeTile(id = id, kind = kind, targetId = targetId, position = position)
}
