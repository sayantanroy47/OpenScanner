// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.rules

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.AutomationDao
import app.openscanner.core.database.AutomationEntity
import app.openscanner.core.database.RuleLogDao
import app.openscanner.core.database.RuleLogEntity
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationCodec
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.RuleCodec
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Where automations and their log are kept (Milestone R, R.7). It keeps the name it had when it held rules, because the log, the
 * inbox's held matches and the engine all reach it by that name; since R.7 it holds every automation, rules and recipes alike.
 * The engine depends on this interface, so its tests use an in-memory store and the app uses [RuleRepository].
 */
interface RuleStore {
    /** The automations in the order they run, as they change. A row this build cannot read is left out, not an error. */
    fun observeAutomations(): Flow<List<Automation>>

    suspend fun automations(): List<Automation>

    suspend fun automation(id: AutomationId): Automation?

    /** Adds [automation] at the end, or replaces the one with its id and keeps its place. */
    suspend fun save(automation: Automation)

    suspend fun delete(id: AutomationId)

    /** Puts [ids] first, in that order. Automations not listed keep their relative order after them. */
    suspend fun reorder(ids: List<AutomationId>)

    /** Records that a scheduled automation ran at [at]. */
    suspend fun markRun(id: AutomationId, at: Long)

    /** Records [entry] and returns its id, or -1 when the automation already logged this document for this event. */
    suspend fun append(entry: RuleLogEntry): Long

    /** Writes back a changed entry: its status, changes or undo time. */
    suspend fun updateEntry(entry: RuleLogEntry)

    /** Drops the entry with [id]: a run that started and changed nothing, so it leaves no line in the log. */
    suspend fun removeEntry(id: Long)

    suspend fun entry(id: Long): RuleLogEntry?

    /** The most recent entries, newest first. */
    suspend fun entries(limit: Int): List<RuleLogEntry>

    fun observeEntries(limit: Int): Flow<List<RuleLogEntry>>

    suspend fun hasEntry(ruleId: RuleId, documentId: DocumentId, eventKey: String): Boolean
}

/**
 * [RuleStore] over Room (R.7). Automations are JSON rows in `automation` (`AutomationCodec`); the log is `rule_log`, whose
 * `ruleId` is the automation's id (a converted rule kept its id, so its old log lines still belong to it).
 */
class RuleRepository(
    private val automationDao: AutomationDao,
    private val logDao: RuleLogDao,
    private val dispatchers: AppDispatchers,
) : RuleStore {
    override fun observeAutomations(): Flow<List<Automation>> =
        automationDao.observeAll().map { rows -> rows.mapNotNull { it.toDomain() } }

    override suspend fun automations(): List<Automation> = withContext(dispatchers.io) {
        automationDao.all().mapNotNull { it.toDomain() }
    }

    override suspend fun automation(id: AutomationId): Automation? = withContext(dispatchers.io) {
        automationDao.byId(id.value)?.toDomain()
    }

    override suspend fun save(automation: Automation) {
        withContext(dispatchers.io) {
            val existing = automationDao.byId(automation.id.value)
            val position = existing?.position ?: (automationDao.maxPosition() + 1)
            write(automation, position)
        }
    }

    override suspend fun delete(id: AutomationId) {
        withContext(dispatchers.io) { automationDao.delete(id.value) }
    }

    override suspend fun reorder(ids: List<AutomationId>) {
        withContext(dispatchers.io) { automationDao.placeFirst(ids.map { it.value }) }
    }

    override suspend fun markRun(id: AutomationId, at: Long) {
        withContext(dispatchers.io) {
            val row = automationDao.byId(id.value) ?: return@withContext
            val automation = row.toDomain() ?: return@withContext
            write(automation.copy(lastRunAt = at), row.position)
        }
    }

    override suspend fun append(entry: RuleLogEntry): Long = withContext(dispatchers.io) {
        logDao.insert(entry.toEntity())
    }

    override suspend fun updateEntry(entry: RuleLogEntry) {
        withContext(dispatchers.io) { logDao.update(entry.toEntity()) }
    }

    override suspend fun removeEntry(id: Long) {
        withContext(dispatchers.io) { logDao.delete(id) }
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

    private suspend fun write(automation: Automation, position: Int) {
        automationDao.upsert(
            AutomationEntity(
                id = automation.id.value,
                position = position,
                enabled = automation.enabled,
                name = automation.name,
                triggerKind = AutomationCodec.triggerKind(automation.trigger),
                definition = AutomationCodec.encode(automation),
                createdAt = automation.createdAt,
                updatedAt = automation.updatedAt,
            ),
        )
    }
}

/** The row's automation. The switch column is the one the list writes, so it wins over the copy inside the JSON. */
private fun AutomationEntity.toDomain(): Automation? = AutomationCodec.decode(definition)?.copy(enabled = enabled)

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

/**
 * A row with a status this build does not know (written by a newer one) is left out of the log, not shown wrongly. So is a row whose
 * stored changes or planned actions do not read (R14c-019): read as empty, its entry would show nothing to undo, and a held one would
 * apply as done with nothing done. Left out, the row stays as it is for the build that wrote it.
 */
private fun RuleLogEntity.toDomain(): RuleLogEntry? {
    val statusValue = runCatching { RuleLogStatus.valueOf(status) }.getOrNull() ?: return null
    val changeList = RuleCodec.decodeChangesOrNull(changes) ?: return null
    val plannedList = RuleCodec.decodeActionsOrNull(planned) ?: return null
    return RuleLogEntry(
        id = id,
        ruleId = RuleId(ruleId),
        ruleName = ruleName,
        documentId = DocumentId(documentId),
        documentTitle = documentTitle,
        eventKey = eventKey,
        status = statusValue,
        at = at,
        changes = changeList,
        planned = plannedList,
        undoneAt = undoneAt,
    )
}
