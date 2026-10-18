// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.rules

import app.openscanner.core.database.AutomationRuleDao
import app.openscanner.core.database.AutomationRuleEntity
import app.openscanner.core.database.RuleLogDao
import app.openscanner.core.database.RuleLogEntity
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleChange
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Test

/** The repository over in-memory DAOs: rules keep their order, a row that will not decode is hidden, and the log keeps one entry per event. */
class RuleRepositoryTest {
    private val rules = FakeAutomationRuleDao()
    private val log = FakeRuleLogDao()
    private val repository = RuleRepository(rules, log, TestDispatchers(eager = true))

    private fun rule(id: String, name: String = "Rule $id") = Rule(
        id = RuleId(id),
        name = name,
        trigger = RuleTrigger.Scheduled(Cadence.WEEKLY),
        actions = listOf(RuleAction.AddTags(listOf(app.openscanner.core.model.TagId("t")))),
        updatedAt = 1L,
    )

    @Test
    fun `a saved rule is read back whole`() = runBlocking {
        repository.save(rule("a", "Receipts"))

        val read = repository.rule(RuleId("a"))

        assertThat(read).isEqualTo(rule("a", "Receipts"))
    }

    @Test
    fun `new rules go to the end, and saving again keeps the place`() = runBlocking {
        repository.save(rule("a"))
        repository.save(rule("b"))
        repository.save(rule("a", "Renamed"))

        assertThat(repository.rules().map { it.id.value }).containsExactly("a", "b").inOrder()
        assertThat(repository.rule(RuleId("a"))!!.name).isEqualTo("Renamed")
    }

    @Test
    fun `reordering puts the listed rules first and keeps the rest after them`() = runBlocking {
        listOf("a", "b", "c", "d").forEach { repository.save(rule(it)) }

        repository.reorder(listOf(RuleId("c"), RuleId("a")))

        assertThat(repository.rules().map { it.id.value }).containsExactly("c", "a", "b", "d").inOrder()
    }

    @Test
    fun `a deleted rule is gone`() = runBlocking {
        repository.save(rule("a"))
        repository.save(rule("b"))

        repository.delete(RuleId("a"))

        assertThat(repository.rules().map { it.id.value }).containsExactly("b").inOrder()
    }

    @Test
    fun `a row that cannot be decoded is hidden from the list, not an error`() = runBlocking {
        repository.save(rule("a"))
        rules.insert(AutomationRuleEntity("broken", position = 9, enabled = true, name = "x", definition = "{nope", updatedAt = 1))

        assertThat(repository.rules().map { it.id.value }).containsExactly("a").inOrder()
    }

    @Test
    fun `marking a run keeps the rule as it was and records the time`() = runBlocking {
        repository.save(rule("a"))

        repository.markRun(RuleId("a"), at = 42L)

        val read = repository.rule(RuleId("a"))!!
        assertThat(read.lastRunAt).isEqualTo(42L)
        assertThat(read.actions).isEqualTo(rule("a").actions)
    }

    @Test
    fun `the observed rules follow the table`() = runBlocking {
        repository.save(rule("a"))
        val observed = repository.observeRules()

        assertThat(observed.first().map { it.id.value }).containsExactly("a").inOrder()
    }

    @Test
    fun `an appended entry comes back with its changes and planned actions`() = runBlocking {
        val entry = entry(documentId = "d1", eventKey = "finished:1")

        val id = repository.append(entry)

        val read = repository.entry(id)!!
        assertThat(read.changes).isEqualTo(entry.changes)
        assertThat(read.status).isEqualTo(RuleLogStatus.APPLIED)
        assertThat(read.documentId).isEqualTo(DocumentId("d1"))
    }

    @Test
    fun `the same rule, document and event is logged once`() = runBlocking {
        val first = repository.append(entry(documentId = "d1", eventKey = "finished:1"))
        val again = repository.append(entry(documentId = "d1", eventKey = "finished:1"))

        assertThat(first).isGreaterThan(0L)
        assertThat(again).isEqualTo(-1L)
        assertThat(repository.hasEntry(RuleId("r"), DocumentId("d1"), "finished:1")).isTrue()
        assertThat(repository.hasEntry(RuleId("r"), DocumentId("d2"), "finished:1")).isFalse()
    }

    @Test
    fun `an entry updated to undone keeps its changes and records the time`() = runBlocking {
        val id = repository.append(entry(documentId = "d1", eventKey = "e"))
        val applied = repository.entry(id)!!

        repository.updateEntry(applied.copy(status = RuleLogStatus.UNDONE, undoneAt = 99L))

        val read = repository.entry(id)!!
        assertThat(read.status).isEqualTo(RuleLogStatus.UNDONE)
        assertThat(read.undoneAt).isEqualTo(99L)
        assertThat(read.changes).isEqualTo(applied.changes)
    }

    @Test
    fun `the recent entries come newest first, up to the limit`() = runBlocking {
        repository.append(entry(documentId = "d1", eventKey = "a", at = 1))
        repository.append(entry(documentId = "d2", eventKey = "b", at = 2))
        repository.append(entry(documentId = "d3", eventKey = "c", at = 3))

        assertThat(repository.entries(2).map { it.documentId.value }).containsExactly("d3", "d2").inOrder()
    }

    @Test
    fun `an entry with a status this build does not know is left out of the log`() = runBlocking {
        log.insert(RuleLogEntity(ruleId = "r", ruleName = "r", documentId = "d", documentTitle = "t", eventKey = "e", status = "FROM_THE_FUTURE", at = 1, changes = "[]", planned = "[]"))

        assertThat(repository.entries(10)).isEmpty()
    }

    private fun entry(documentId: String, eventKey: String, at: Long = 0) = RuleLogEntry(
        id = 0,
        ruleId = RuleId("r"),
        ruleName = "Receipts",
        documentId = DocumentId(documentId),
        documentTitle = "Scan",
        eventKey = eventKey,
        status = RuleLogStatus.APPLIED,
        at = at,
        changes = listOf(RuleChange.TitleSet("Scan", "Croma"), RuleChange.Sent("drive", 3L)),
        planned = emptyList(),
    )
}

/** An in-memory rule table with the same primary key and ordering as the Room table. */
private class FakeAutomationRuleDao : AutomationRuleDao {
    private val rows = MutableStateFlow<Map<String, AutomationRuleEntity>>(emptyMap())

    fun insert(row: AutomationRuleEntity) {
        rows.value = rows.value + (row.id to row)
    }

    private fun ordered(map: Map<String, AutomationRuleEntity>) = map.values.sortedWith(compareBy({ it.position }, { it.id }))

    override suspend fun all(): List<AutomationRuleEntity> = ordered(rows.value)

    override fun observeAll(): Flow<List<AutomationRuleEntity>> = rows.map { ordered(it) }

    override suspend fun byId(id: String): AutomationRuleEntity? = rows.value[id]

    override suspend fun maxPosition(): Int = rows.value.values.maxOfOrNull { it.position } ?: -1

    override suspend fun upsert(rule: AutomationRuleEntity) = insert(rule)

    override suspend fun setPosition(id: String, position: Int) {
        rows.value[id]?.let { rows.value = rows.value + (id to it.copy(position = position)) }
    }

    override suspend fun delete(id: String): Int {
        val present = rows.value.containsKey(id)
        rows.value = rows.value - id
        return if (present) 1 else 0
    }
}

/** An in-memory log table with the unique (rule, document, event) index: a duplicate insert is ignored and reports -1. */
private class FakeRuleLogDao : RuleLogDao {
    private val rows = mutableListOf<RuleLogEntity>()
    private var nextId = 1L

    override suspend fun insert(entry: RuleLogEntity): Long {
        if (rows.any { it.ruleId == entry.ruleId && it.documentId == entry.documentId && it.eventKey == entry.eventKey }) return -1
        val id = nextId++
        rows += entry.copy(id = id)
        return id
    }

    override suspend fun update(entry: RuleLogEntity) {
        val index = rows.indexOfFirst { it.id == entry.id }
        if (index >= 0) rows[index] = entry
    }

    override suspend fun byId(id: Long): RuleLogEntity? = rows.firstOrNull { it.id == id }

    override suspend fun recent(limit: Int): List<RuleLogEntity> = rows.sortedByDescending { it.at }.take(limit)

    override fun observeRecent(limit: Int): Flow<List<RuleLogEntity>> = MutableStateFlow(rows.sortedByDescending { it.at }.take(limit))

    override suspend fun countFor(ruleId: String, documentId: String, eventKey: String): Int =
        rows.count { it.ruleId == ruleId && it.documentId == documentId && it.eventKey == eventKey }
}
