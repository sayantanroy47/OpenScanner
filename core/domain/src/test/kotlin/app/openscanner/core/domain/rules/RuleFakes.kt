// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationConversion
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * An in-memory [RuleStore] with the same rules a Room store keeps: order by position, one entry per automation, document and
 * event. The rule-shaped helpers ([save] of a [Rule], [rule]) convert as the R.7 migration does, so the engine tests written for
 * rules still say what they test.
 */
class FakeRuleStore : RuleStore {
    private val automationsFlow = MutableStateFlow<List<Automation>>(emptyList())
    private val log = mutableListOf<RuleLogEntry>()
    private var nextId = 1L

    val entriesSnapshot: List<RuleLogEntry> get() = log.toList()

    override fun observeAutomations(): Flow<List<Automation>> = automationsFlow

    override suspend fun automations(): List<Automation> = automationsFlow.value

    override suspend fun automation(id: AutomationId): Automation? = automationsFlow.value.firstOrNull { it.id == id }

    override suspend fun save(automation: Automation) {
        val current = automationsFlow.value
        automationsFlow.value = if (current.any { it.id == automation.id }) {
            current.map { if (it.id == automation.id) automation else it }
        } else {
            current + automation
        }
    }

    /** Saves [rule] as the automation it converts to. */
    suspend fun save(rule: Rule) = save(AutomationConversion.fromRule(rule))

    /** The automation a rule with [id] became. */
    suspend fun rule(id: RuleId): Automation? = automation(AutomationId(id.value))

    override suspend fun delete(id: AutomationId) {
        automationsFlow.value = automationsFlow.value.filterNot { it.id == id }
    }

    override suspend fun reorder(ids: List<AutomationId>) {
        val byId = automationsFlow.value.associateBy { it.id }
        val listed = ids.mapNotNull { byId[it] }
        automationsFlow.value = listed + automationsFlow.value.filterNot { automation -> listed.any { it.id == automation.id } }
    }

    override suspend fun markRun(id: AutomationId, at: Long) {
        automationsFlow.value = automationsFlow.value.map { if (it.id == id) it.copy(lastRunAt = at) else it }
    }

    override suspend fun append(entry: RuleLogEntry): Long {
        val duplicate = log.any { it.ruleId == entry.ruleId && it.documentId == entry.documentId && it.eventKey == entry.eventKey }
        if (duplicate) return -1
        val id = nextId++
        log += entry.copy(id = id)
        return id
    }

    override suspend fun updateEntry(entry: RuleLogEntry) {
        val index = log.indexOfFirst { it.id == entry.id }
        if (index >= 0) log[index] = entry
    }

    override suspend fun removeEntry(id: Long) {
        log.removeAll { it.id == id }
    }

    override suspend fun entry(id: Long): RuleLogEntry? = log.firstOrNull { it.id == id }

    override suspend fun entries(limit: Int): List<RuleLogEntry> = log.asReversed().take(limit)

    override fun observeEntries(limit: Int): Flow<List<RuleLogEntry>> = MutableStateFlow(log.asReversed().take(limit))

    override suspend fun hasEntry(ruleId: RuleId, documentId: DocumentId, eventKey: String): Boolean =
        log.any { it.ruleId == ruleId && it.documentId == documentId && it.eventKey == eventKey }
}

/**
 * In-memory documents. A document is its [DocumentFacts]; writes replace the facts, as the repository's rows would.
 * [trashed] documents are hidden from the rules, as they are from the library.
 */
class FakeRuleDocuments(
    val docs: MutableMap<DocumentId, DocumentFacts> = mutableMapOf(),
    var folderIds: Set<FolderId> = emptySet(),
) : RuleDocuments {
    val trashed: MutableSet<DocumentId> = mutableSetOf()
    val writes: MutableList<String> = mutableListOf()

    /** The tags that exist, as [liveTags] reports them: a test takes one away to make it deleted. Null means every tag exists. */
    var existingTags: Set<TagId>? = null

    override suspend fun liveTags(): Set<TagId>? = existingTags

    override suspend fun facts(id: DocumentId): DocumentFacts? = docs[id]?.takeUnless { id in trashed }

    override suspend fun liveDocuments(): List<DocumentId> = docs.keys.filterNot { it in trashed }

    override suspend fun titlesExcept(id: DocumentId): List<String> = docs.filterKeys { it != id }.values.map { it.title }

    override suspend fun folders(): Set<FolderId> = folderIds

    override suspend fun setFolder(id: DocumentId, folder: FolderId?) {
        writes += "folder:$id"
        update(id) { it.copy(folder = folder) }
    }

    override suspend fun setPinned(id: DocumentId, pinned: Boolean) {
        writes += "pin:$id"
        update(id) { it.copy(pinned = pinned) }
    }

    override suspend fun setColor(id: DocumentId, color: DocumentColor?) {
        writes += "color:$id"
        update(id) { it.copy(color = color) }
    }

    override suspend fun rename(id: DocumentId, title: String): Boolean {
        val current = docs[id] ?: return false
        if (current.title == title) return true
        if (current.titleLocked) return false
        writes += "rename:$id"
        update(id) { it.copy(title = title) }
        return true
    }

    override suspend fun addTags(id: DocumentId, tags: List<TagId>) {
        writes += "addTags:$id"
        update(id) { it.copy(tags = it.tags + tags) }
    }

    override suspend fun removeTags(id: DocumentId, tags: List<TagId>) {
        writes += "removeTags:$id"
        update(id) { it.copy(tags = it.tags - tags.toSet()) }
    }

    private fun update(id: DocumentId, change: (DocumentFacts) -> DocumentFacts) {
        docs[id] = change(docs.getValue(id))
    }
}

/** Records every send. A destination is sendable only when it is in [offered]. */
class FakeRuleSender(var offered: Set<String> = setOf("drive", "folder")) : RuleSender {
    val sent: MutableList<Pair<DocumentId, String>> = mutableListOf()
    private var nextJob = 100L

    override suspend fun offered(): Set<String> = offered

    override suspend fun send(documentId: DocumentId, destinationId: String): Long? {
        if (destinationId !in offered) return null
        sent += documentId to destinationId
        return nextJob++
    }
}

/** A clock that does not move, so two events in one test share a key when they are meant to. */
class FixedClock(var now: Long = 1_000L) {
    fun read(): Long = now
}

object Facts {
    val TAX: TagId = TagId("t-tax")
    val EXPENSES: FolderId = FolderId("f-expenses")
    val OTHER: FolderId = FolderId("f-other")

    fun doc(
        id: String = "d1",
        title: String = "Scan 1",
        titleLocked: Boolean = false,
        docType: DocumentType = DocumentType.RECEIPT,
        typeConfidence: Float? = 0.97f,
        sourceMode: SourceMode = SourceMode.RECEIPT,
        folder: FolderId? = null,
        tags: Set<TagId> = emptySet(),
        pinned: Boolean = false,
        color: DocumentColor? = null,
        pageCount: Int = 1,
        text: String = "CROMA\nTotal 1299.00 EUR",
        fields: Map<String, ExtractedValue> = mapOf(
            "DATE" to ExtractedValue("2026-10-05", 0.9f),
            "ISSUER" to ExtractedValue("Croma", 0.9f),
        ),
    ): DocumentFacts = DocumentFacts(
        documentId = DocumentId(id),
        title = title,
        titleLocked = titleLocked,
        docType = docType,
        typeConfidence = typeConfidence,
        sourceMode = sourceMode,
        folder = folder,
        tags = tags,
        pinned = pinned,
        color = color,
        pageCount = pageCount,
        text = text,
        firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim(),
        fields = fields,
    )
}

/** The dry run of a rule, as the automation it converts to (R.7). */
suspend fun RuleEngine.dryRun(rule: Rule, documentIds: List<DocumentId>): DryRunReport =
    dryRun(AutomationConversion.fromRule(rule), documentIds)

/** The money steps in memory: [totals] are the documents a total is read from; filing records the entry, and Undo removes it. */
class FakeAutomationMoney(var totals: Set<DocumentId> = emptySet()) : AutomationMoney {
    val read: MutableList<DocumentId> = mutableListOf()
    val filed: MutableMap<String, Pair<DocumentId, ExpenseCategoryId?>> = mutableMapOf()
    private var next = 1

    override suspend fun readTotals(documentId: DocumentId): Boolean {
        read += documentId
        return documentId in totals
    }

    override suspend fun addToExpenses(documentId: DocumentId, category: ExpenseCategoryId?): ExpenseOutcome {
        if (filed.values.any { it.first == documentId }) return ExpenseOutcome.AlreadyFiled
        if (documentId !in totals) return ExpenseOutcome.NoTotal
        val id = "e${next++}"
        filed[id] = documentId to category
        return ExpenseOutcome.Added(id)
    }

    override suspend fun removeExpense(expenseId: String): Boolean = filed.remove(expenseId) != null
}

/** Copies in memory: [pdfs] are the documents that have a PDF file; each queued copy is recorded with its run id. */
class FakeAutomationCopies(var pdfs: Set<DocumentId> = emptySet()) : AutomationCopies {
    val queued: MutableList<Pair<AutomationId, DocumentId>> = mutableListOf()

    override suspend fun canCopy(documentId: DocumentId): Boolean = documentId in pdfs

    override suspend fun queueCopy(automation: Automation, documentId: DocumentId): String? {
        if (documentId !in pdfs) return null
        queued += automation.id to documentId
        return "run-${queued.size}"
    }
}
