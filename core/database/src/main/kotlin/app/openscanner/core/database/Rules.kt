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
import androidx.room3.Update
import kotlinx.coroutines.flow.Flow

/**
 * One automation rule (FR-WFL-001, schema 15).
 *
 * The whole rule is one JSON document in [definition], because a rule is read and written whole and its conditions are a tree;
 * the columns beside it are what the list needs to show and order by. [position] is the order rules run in.
 */
@Entity(
    tableName = "automation_rule",
    indices = [Index(value = ["position"])],
)
data class AutomationRuleEntity(
    @PrimaryKey @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "enabled") val enabled: Boolean,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "definition") val definition: String,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * One line of the rule log (FR-WFL-001): a rule that fired on a document.
 *
 * The unique index on ([ruleId], [documentId], [eventKey]) is the rule's idempotency at the storage layer: an event that arrives
 * twice for the same rule and document is recorded once, so it acts once. [changes] and [planned] are JSON lists.
 */
@Entity(
    tableName = "rule_log",
    indices = [
        Index(value = ["ruleId", "documentId", "eventKey"], unique = true),
        Index(value = ["at"]),
    ],
)
data class RuleLogEntity(
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") val id: Long = 0,
    @ColumnInfo(name = "ruleId") val ruleId: String,
    @ColumnInfo(name = "ruleName") val ruleName: String,
    @ColumnInfo(name = "documentId") val documentId: String,
    @ColumnInfo(name = "documentTitle") val documentTitle: String,
    @ColumnInfo(name = "eventKey") val eventKey: String,
    /** `RuleLogStatus.name`. */
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "at") val at: Long,
    @ColumnInfo(name = "changes") val changes: String,
    @ColumnInfo(name = "planned") val planned: String,
    @ColumnInfo(name = "undoneAt") val undoneAt: Long? = null,
)

@Dao
interface AutomationRuleDao {
    @Query("SELECT * FROM automation_rule ORDER BY position, id")
    suspend fun all(): List<AutomationRuleEntity>

    @Query("SELECT * FROM automation_rule ORDER BY position, id")
    fun observeAll(): Flow<List<AutomationRuleEntity>>

    @Query("SELECT * FROM automation_rule WHERE id = :id")
    suspend fun byId(id: String): AutomationRuleEntity?

    @Query("SELECT COALESCE(MAX(position), -1) FROM automation_rule")
    suspend fun maxPosition(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: AutomationRuleEntity)

    @Query("UPDATE automation_rule SET position = :position WHERE id = :id")
    suspend fun setPosition(id: String, position: Int)

    @Query("DELETE FROM automation_rule WHERE id = :id")
    suspend fun delete(id: String): Int
}

@Dao
interface RuleLogDao {
    /** Inserts the entry, or nothing when the rule already logged this document for this event; then the result is -1. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(entry: RuleLogEntity): Long

    @Update
    suspend fun update(entry: RuleLogEntity)

    /** Drops an entry, for a run that started and then changed nothing. */
    @Query("DELETE FROM rule_log WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM rule_log WHERE id = :id")
    suspend fun byId(id: Long): RuleLogEntity?

    @Query("SELECT * FROM rule_log ORDER BY at DESC, id DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<RuleLogEntity>

    @Query("SELECT * FROM rule_log ORDER BY at DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<RuleLogEntity>>

    @Query("SELECT COUNT(*) FROM rule_log WHERE ruleId = :ruleId AND documentId = :documentId AND eventKey = :eventKey")
    suspend fun countFor(ruleId: String, documentId: String, eventKey: String): Int
}
