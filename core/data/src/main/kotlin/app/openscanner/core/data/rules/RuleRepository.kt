// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.rules

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.AutomationRuleDao
import app.openscanner.core.database.AutomationRuleEntity
import app.openscanner.core.database.RuleLogDao
import app.openscanner.core.database.RuleLogEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleCodec
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Where rules and their log are kept. The engine depends on this interface, so its tests use an in-memory store and the app
 * uses [RuleRepository].
 */
interface RuleStore {
    /** The rules in the order they run, as they change. A row this build cannot read is left out, not an error. */
    fun observeRules(): Flow<List<Rule>>

    suspend fun rules(): List<Rule>

    suspend fun rule(id: RuleId): Rule?

    /** Adds [rule] at the end, or replaces the rule with its id and keeps its place. */
    suspend fun save(rule: Rule)

    suspend fun delete(id: RuleId)

    /** Puts [ids] first, in that order. Rules not listed keep their relative order after them. */
    suspend fun reorder(ids: List<RuleId>)

    /** Records that a scheduled rule ran at [at]. */
    suspend fun markRun(id: RuleId, at: Long)

    /** Records [entry] and returns its id, or -1 when the rule already logged this document for this event. */
    suspend fun append(entry: RuleLogEntry): Long

    /** Writes back a changed entry: its status, changes or undo time. */
    suspend fun updateEntry(entry: RuleLogEntry)

    suspend fun entry(id: Long): RuleLogEntry?

    /** The most recent entries, newest first. */
    suspend fun entries(limit: Int): List<RuleLogEntry>

    fun observeEntries(limit: Int): Flow<List<RuleLogEntry>>

    suspend fun hasEntry(ruleId: RuleId, documentId: DocumentId, eventKey: String): Boolean
}

/** [RuleStore] over Room (FR-WFL-001). Rules are JSON rows in `automation_rule`; the log is `rule_log`. */
class RuleRepository(
    private val ruleDao: AutomationRuleDao,
    private val logDao: RuleLogDao,
    private val dispatchers: AppDispatchers,
) : RuleStore {
    override fun observeRules(): Flow<List<Rule>> =
        ruleDao.observeAll().map { rows -> rows.mapNotNull { RuleCodec.decodeRule(it.definition) } }

    override suspend fun rules(): List<Rule> = withContext(dispatchers.io) {
        ruleDao.all().mapNotNull { RuleCodec.decodeRule(it.definition) }
    }

    override suspend fun rule(id: RuleId): Rule? = withContext(dispatchers.io) {
        ruleDao.byId(id.value)?.let { RuleCodec.decodeRule(it.definition) }
    }

    override suspend fun save(rule: Rule) {
        withContext(dispatchers.io) {
            val existing = ruleDao.byId(rule.id.value)
            val position = existing?.position ?: (ruleDao.maxPosition() + 1)
            write(rule, position)
        }
    }

    override suspend fun delete(id: RuleId) {
        withContext(dispatchers.io) { ruleDao.delete(id.value) }
    }

    override suspend fun reorder(ids: List<RuleId>) {
        withContext(dispatchers.io) {
            val listed = ids.map { it.value }
            listed.forEachIndexed { index, id -> ruleDao.setPosition(id, index) }
            val rest = ruleDao.all().map { it.id }.filterNot { it in listed }
            rest.forEachIndexed { index, id -> ruleDao.setPosition(id, listed.size + index) }
        }
    }

    override suspend fun markRun(id: RuleId, at: Long) {
        withContext(dispatchers.io) {
            val row = ruleDao.byId(id.value) ?: return@withContext
            val rule = RuleCodec.decodeRule(row.definition) ?: return@withContext
            write(rule.copy(lastRunAt = at), row.position)
        }
    }

    override suspend fun append(entry: RuleLogEntry): Long = withContext(dispatchers.io) {
        logDao.insert(entry.toEntity())
    }

    override suspend fun updateEntry(entry: RuleLogEntry) {
        withContext(dispatchers.io) { logDao.update(entry.toEntity()) }
    }

    override suspend fun entry(id: Long): RuleLogEntry? = withContext(dispatchers.io) {
        logDao.byId(id)?.toDomain()
    }

    override suspend fun entries(limit: Int): List<RuleLogEntry> = withContext(dispatchers.io) {
        logDao.recent(limit).mapNotNull { it.toDomain() }
    }

    override fun observeEntries(limit: Int): Flow<List<RuleLogEntry>> =
        logDao.observeRecent(limit).map { rows -> rows.mapNotNull { it.toDomain() } }

    override suspend fun hasEntry(ruleId: RuleId, documentId: DocumentId, eventKey: String): Boolean =
        withContext(dispatchers.io) { logDao.countFor(ruleId.value, documentId.value, eventKey) > 0 }

    private suspend fun write(rule: Rule, position: Int) {
        ruleDao.upsert(
            AutomationRuleEntity(
                id = rule.id.value,
                position = position,
                enabled = rule.enabled,
                name = rule.name,
                definition = RuleCodec.encodeRule(rule),
                updatedAt = rule.updatedAt,
            ),
        )
    }
}

private fun RuleLogEntry.toEntity(): RuleLogEntity = RuleLogEntity(
    id = id,
    ruleId = ruleId.value,
    ruleName = ruleName,
    documentId = documentId.value,
    documentTitle = documentTitle,
    eventKey = eventKey,
    status = status.name,
    at = at,
    changes = RuleCodec.encodeChanges(changes),
    planned = RuleCodec.encodeActions(planned),
    undoneAt = undoneAt,
)

/** A row with a status this build does not know (written by a newer one) is left out of the log, not shown wrongly. */
private fun RuleLogEntity.toDomain(): RuleLogEntry? {
    val statusValue = runCatching { RuleLogStatus.valueOf(status) }.getOrNull() ?: return null
    return RuleLogEntry(
        id = id,
        ruleId = RuleId(ruleId),
        ruleName = ruleName,
        documentId = DocumentId(documentId),
        documentTitle = documentTitle,
        eventKey = eventKey,
        status = statusValue,
        at = at,
        changes = RuleCodec.decodeChanges(changes),
        planned = RuleCodec.decodeActions(planned),
        undoneAt = undoneAt,
    )
}
