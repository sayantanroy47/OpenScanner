// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.database

import androidx.room3.ColumnInfo
import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * One automation (Milestone R, R.7, schema 28): a rule or a recipe, in the one shape `Automation` in `core:model`.
 *
 * The whole automation is one JSON document in [definition] (`AutomationCodec`), because it is read and written whole and its
 * conditions are a tree; the columns beside it are what the list orders and filters by. [position] is the order automations run
 * in; [triggerKind] is the trigger's kind (`scanned`, `imported`, `finished`, `scheduled`, `manual`), so the engines can read
 * only the automations their trigger fires.
 *
 * The rule table (`automation_rule`) and the recipe table (`recipe`) this replaces stay for one release, unread (D10), so a
 * downgrade finds them as they were.
 */
@Entity(
    tableName = "automation",
    indices = [Index(value = ["position"])],
)
data class AutomationEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "enabled") val enabled: Boolean,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "triggerKind") val triggerKind: String,
    @ColumnInfo(name = "definition") val definition: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/** The automations (R.7). The log stays in `rule_log` (one line per automation, document and event) and `recipe_run`. */
@Dao
interface AutomationDao {
    @Query("SELECT * FROM automation ORDER BY position, id")
    suspend fun all(): List<AutomationEntity>

    @Query("SELECT * FROM automation ORDER BY position, id")
    fun observeAll(): Flow<List<AutomationEntity>>

    @Query("SELECT * FROM automation WHERE id = :id")
    suspend fun byId(id: String): AutomationEntity?

    @Query("SELECT COALESCE(MAX(position), -1) FROM automation")
    suspend fun maxPosition(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(automation: AutomationEntity)

    @Query("UPDATE automation SET position = :position WHERE id = :id")
    suspend fun setPosition(id: String, position: Int)

    /**
     * Puts [ids] first, in that order, and the other automations after them in their current order, in one transaction (R14b). A
     * death half-way through would otherwise leave two automations at one position, and the order they run in would be arbitrary.
     */
    @Transaction
    suspend fun placeFirst(ids: List<String>) {
        ids.forEachIndexed { index, id -> setPosition(id, index) }
        val rest = all().map { it.id }.filterNot { it in ids }
        rest.forEachIndexed { index, id -> setPosition(id, ids.size + index) }
    }

    @Query("DELETE FROM automation WHERE id = :id")
    suspend fun delete(id: String): Int
}
