// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.rules

import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.database.AutomationDao
import app.openscanner.core.database.AutomationEntity
import app.openscanner.core.database.RuleLogDao
import app.openscanner.core.database.RuleLogEntity
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrashKinds
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleChange
import app.openscanner.core.model.RuleCodec
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashItemId
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.emptyTrash
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.time.Instant

/**
 * The repository over in-memory DAOs (R.7): automations keep their order, a row that will not decode is hidden, the log keeps one
 * entry per event, and Trash puts back an automation, and a rule or a recipe deleted before R.7, at its old place.
 */
class RuleRepositoryTest {
    private val automations = FakeAutomationDao()
    private val log = FakeRuleLogDao()
    private val repository = RuleRepository(automations, log, TestDispatchers(eager = true))

    private fun automation(id: String, name: String = "Automation $id") = Automation(
        id = AutomationId(id),
        name = name,
        trigger = AutomationTrigger.Scheduled(Cadence.WEEKLY),
        steps = listOf(AutomationStep.AddTags(listOf(TagId("t")))),
        updatedAt = 1L,
    )

    @Test
    fun `a saved automation is read back whole, with its trigger kind beside it`() = runBlocking {
        repository.save(automation("a", "Receipts"))

        assertThat(repository.automation(AutomationId("a"))).isEqualTo(automation("a", "Receipts"))
        assertThat(automations.all().single().triggerKind).isEqualTo("scheduled")
    }

    @Test
    fun `new automations go to the end, and saving again keeps the place`() = runBlocking {
        repository.save(automation("a"))
        repository.save(automation("b"))
        repository.save(automation("a", "Renamed"))

        assertThat(repository.automations().map { it.id.value }).containsExactly("a", "b").inOrder()
        assertThat(repository.automation(AutomationId("a"))!!.name).isEqualTo("Renamed")
    }

    @Test
    fun `reordering puts the listed automations first and keeps the rest after them`() = runBlocking {
        listOf("a", "b", "c", "d").forEach { repository.save(automation(it)) }

        repository.reorder(listOf(AutomationId("c"), AutomationId("a")))

        assertThat(repository.automations().map { it.id.value }).containsExactly("c", "a", "b", "d").inOrder()
    }

    @Test
    fun `a deleted automation is gone`() = runBlocking {
        repository.save(automation("a"))
        repository.save(automation("b"))

        repository.delete(AutomationId("a"))

        assertThat(repository.automations().map { it.id.value }).containsExactly("b").inOrder()
    }

    @Test
    fun `a row that cannot be decoded is hidden from the list, not an error`() = runBlocking {
        repository.save(automation("a"))
        automations.insert(AutomationEntity("broken", 9, true, "x", "manual", "{nope", 1, 1))

        assertThat(repository.automations().map { it.id.value }).containsExactly("a").inOrder()
    }

    @Test
    fun `the switch column is what the list wrote`() = runBlocking {
        repository.save(automation("a"))
        val row = automations.all().single()
        automations.insert(row.copy(enabled = false))

        assertThat(repository.automation(AutomationId("a"))!!.enabled).isFalse()
    }

    @Test
    fun `marking a run keeps the automation as it was and records the time`() = runBlocking {
        repository.save(automation("a"))

        repository.markRun(AutomationId("a"), at = 42L)

        val read = repository.automation(AutomationId("a"))!!
        assertThat(read.lastRunAt).isEqualTo(42L)
        assertThat(read.steps).isEqualTo(automation("a").steps)
    }

    @Test
    fun `the observed automations follow the table`() = runBlocking {
        repository.save(automation("a"))

        assertThat(repository.observeAutomations().first().map { it.id.value }).containsExactly("a").inOrder()
    }

    @Test
    fun `an appended entry comes back with its changes, and the same event is logged once`() = runBlocking {
        val first = repository.append(entry(documentId = "d1", eventKey = "finished:1"))
        val again = repository.append(entry(documentId = "d1", eventKey = "finished:1"))

        assertThat(first).isGreaterThan(0L)
        assertThat(again).isEqualTo(-1L)
        assertThat(repository.entry(first)!!.changes).isEqualTo(entry("d1", "x").changes)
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
    fun `the recent entries come newest first, and a status from a newer build is left out`() = runBlocking {
        repository.append(entry(documentId = "d1", eventKey = "a", at = 1))
        repository.append(entry(documentId = "d2", eventKey = "b", at = 2))
        repository.append(entry(documentId = "d3", eventKey = "c", at = 3))
        log.insert(
            RuleLogEntity(
                ruleId = "r",
                ruleName = "r",
                documentId = "d",
                documentTitle = "t",
                eventKey = "z",
                status = "FROM_THE_FUTURE",
                at = 9,
                changes = "[]",
                planned = "[]",
            ),
        )

        // The newest row is the unknown one: it is read and left out, so three rows give two entries.
        assertThat(repository.entries(3).map { it.documentId.value }).containsExactly("d3", "d2").inOrder()
    }

    @Test
    fun `an entry whose stored actions or changes do not read is left out, not shown or applied as empty`() = runBlocking {
        repository.append(entry(documentId = "d1", eventKey = "a", at = 1))
        log.insert(
            RuleLogEntity(
                ruleId = "r",
                ruleName = "r",
                documentId = "dx",
                documentTitle = "t",
                eventKey = "x",
                status = "HELD",
                at = 2,
                changes = "[]",
                planned = "[{\"kind\":\"from-the-future\"}]",
            ),
        )
        log.insert(
            RuleLogEntity(
                ruleId = "r",
                ruleName = "r",
                documentId = "dy",
                documentTitle = "t",
                eventKey = "y",
                status = "APPLIED",
                at = 3,
                changes = "not json",
                planned = "[]",
            ),
        )

        assertThat(repository.entries(10).map { it.documentId.value }).containsExactly("d1")
        Unit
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

    // --- Trash (Milestone R, Y1 + Y2; R.7) --------------------------------------------------------

    private val automationTrash = AutomationTrash(repository, now = { 50L })
    private val trash = emptyTrash(
        handlers = listOf(AutomationTrashKinds.AUTOMATION, TrashKinds.RULE, TrashKinds.RECIPE).map { kindName ->
            object : TrashKindHandler {
                override val kind: String = kindName
                override val labelRes: Int = 0

                override suspend fun putBack(item: TrashItem): Boolean = automationTrash.putBack(item)

                override suspend fun deleteForever(item: TrashItem) = Unit
            }
        }.toSet(),
    )

    @Test
    fun `a deleted automation goes to Trash at once and is put back at its old place in the order`() = runBlocking {
        repository.save(automation("a"))
        repository.save(automation("b", "Receipts to Money"))
        repository.save(automation("c"))
        val b = repository.automation(AutomationId("b"))!!

        val item = trash.deleteAutomation(repository, b, repository.indexOf(b.id))

        assertThat(item.kind).isEqualTo(AutomationTrashKinds.AUTOMATION)
        assertThat(item.title).isEqualTo("Receipts to Money")
        assertThat(repository.automations().map { it.id.value }).containsExactly("a", "c").inOrder()
        assertThat(trash.putBack(item.id)).isTrue()
        assertThat(repository.automations().map { it.id.value }).containsExactly("a", "b", "c").inOrder()
        assertThat(repository.automation(AutomationId("b"))).isEqualTo(b)
    }

    @Test
    fun `a rule deleted before R7 comes back as the automation it converts to, with its actions`() = runBlocking {
        repository.save(automation("a"))
        val rule = Rule(
            id = RuleId("old"),
            name = "Old rule",
            trigger = RuleTrigger.Imported,
            actions = listOf(RuleAction.SetPinned(true), RuleAction.AddTags(listOf(TagId("t")))),
        )
        // The payload a Trash row of R.2 holds: the rule's definition and its place.
        val payload = """{"index":0,"definition":${kotlinx.serialization.json.JsonPrimitive(RuleCodec.encodeRule(rule))}}"""

        val back = automationTrash.putBack(trashItem(TrashKinds.RULE, "old", payload))

        assertThat(back).isTrue()
        val automation = repository.automation(AutomationId("old"))!!
        assertThat(automation.trigger).isEqualTo(AutomationTrigger.Imported)
        assertThat(automation.steps).containsExactly(AutomationStep.SetPinned(true), AutomationStep.AddTags(listOf(TagId("t")))).inOrder()
        assertThat(repository.automations().first().id).isEqualTo(AutomationId("old"))
    }

    @Test
    fun `a recipe deleted before R7 comes back as I tap Run at the end of the list`() = runBlocking {
        repository.save(automation("a"))
        @Suppress("ktlint:standard:max-line-length")
        val recipeFile = """{"schema":"openscanner.recipe","schemaVersion":1,"name":"Archive","steps":[{"type":"compress","params":{"maxDpi":150}}]}"""

        assertThat(automationTrash.putBack(trashItem(TrashKinds.RECIPE, "rec", recipeFile))).isTrue()

        val automation = repository.automation(AutomationId("rec"))!!
        assertThat(automation.trigger).isEqualTo(AutomationTrigger.Manual)
        assertThat(automation.makesCopies).isTrue()
        assertThat(automation.createdAt).isEqualTo(50L)
        assertThat(repository.automations().map { it.id.value }).containsExactly("a", "rec").inOrder()
    }

    @Test
    fun `an automation already back is not put back twice, and an unreadable payload stays in Trash`() = runBlocking {
        repository.save(automation("a"))
        val a = repository.automation(AutomationId("a"))!!

        assertThat(automationTrash.putBack(trashItem(AutomationTrashKinds.AUTOMATION, "a", AutomationTrash.payload(a, 0)))).isTrue()
        assertThat(repository.automations()).hasSize(1)
        assertThat(automationTrash.putBack(trashItem(AutomationTrashKinds.AUTOMATION, "x", "not json"))).isFalse()
        assertThat(AutomationTrash.decode("not json")).isNull()
    }

    private fun trashItem(kind: String, owner: String, payload: String) = TrashItem(
        id = TrashItemId("x-$owner"),
        kind = kind,
        ownerRef = owner,
        title = owner,
        payload = payload,
        deletedAt = Instant.fromEpochMilliseconds(0),
    )
}

/** An in-memory automation table with the same primary key and ordering as the Room table. */
private class FakeAutomationDao : AutomationDao {
    private val rows = MutableStateFlow<Map<String, AutomationEntity>>(emptyMap())

    fun insert(row: AutomationEntity) {
        rows.value = rows.value + (row.id to row)
    }

    private fun ordered(map: Map<String, AutomationEntity>) = map.values.sortedWith(compareBy({ it.position }, { it.id }))

    override suspend fun all(): List<AutomationEntity> = ordered(rows.value)

    override fun observeAll(): Flow<List<AutomationEntity>> = rows.map { ordered(it) }

    override suspend fun byId(id: String): AutomationEntity? = rows.value[id]

    override suspend fun maxPosition(): Int = rows.value.values.maxOfOrNull { it.position } ?: -1

    override suspend fun upsert(automation: AutomationEntity) = insert(automation)

    override suspend fun setPosition(id: String, position: Int) {
        rows.value[id]?.let { rows.value = rows.value + (id to it.copy(position = position)) }
    }

    override suspend fun delete(id: String): Int {
        val present = rows.value.containsKey(id)
        rows.value = rows.value - id
        return if (present) 1 else 0
    }
}

/** An in-memory log table with the unique (automation, document, event) index: a duplicate insert is ignored and reports -1. */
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

    override suspend fun delete(id: Long) {
        rows.removeAll { it.id == id }
    }

    override suspend fun recent(limit: Int): List<RuleLogEntity> = rows.sortedByDescending { it.at }.take(limit)

    override fun observeRecent(limit: Int): Flow<List<RuleLogEntity>> = MutableStateFlow(rows.sortedByDescending { it.at }.take(limit))

    override suspend fun countFor(ruleId: String, documentId: String, eventKey: String): Int =
        rows.count { it.ruleId == ruleId && it.documentId == documentId && it.eventKey == eventKey }
}
