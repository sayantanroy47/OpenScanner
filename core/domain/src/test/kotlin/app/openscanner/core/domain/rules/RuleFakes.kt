// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** An in-memory [RuleStore] with the same rules a Room store keeps: order by position, one entry per rule, document and event. */
class FakeRuleStore : RuleStore {
    private val rulesFlow = MutableStateFlow<List<Rule>>(emptyList())
    private val log = mutableListOf<RuleLogEntry>()
    private var nextId = 1L

    val entriesSnapshot: List<RuleLogEntry> get() = log.toList()

    override fun observeRules(): Flow<List<Rule>> = rulesFlow

    override suspend fun rules(): List<Rule> = rulesFlow.value

    override suspend fun rule(id: RuleId): Rule? = rulesFlow.value.firstOrNull { it.id == id }

    override suspend fun save(rule: Rule) {
        val current = rulesFlow.value
        rulesFlow.value = if (current.any { it.id == rule.id }) {
            current.map { if (it.id == rule.id) rule else it }
        } else {
            current + rule
        }
    }

    override suspend fun delete(id: RuleId) {
        rulesFlow.value = rulesFlow.value.filterNot { it.id == id }
    }

    override suspend fun reorder(ids: List<RuleId>) {
        val byId = rulesFlow.value.associateBy { it.id }
        val listed = ids.mapNotNull { byId[it] }
        rulesFlow.value = listed + rulesFlow.value.filterNot { rule -> listed.any { it.id == rule.id } }
    }

    override suspend fun markRun(id: RuleId, at: Long) {
        rulesFlow.value = rulesFlow.value.map { if (it.id == id) it.copy(lastRunAt = at) else it }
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
