// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.database.SuggestionEntity
import app.openscanner.core.domain.extract.PageBox
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The inbox and the history as storage: ids, replacing the pending set, the record of rejections, and the history's undo marks. */
class SuggestionRepositoryTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val world by lazy { SuggestionFixture(temp) }
    private val doc = DocumentId("doc-under-test")

    private fun proposal(kind: String, value: String, confidence: Float = 0.7f, target: String? = null) = Proposal(
        kind = kind,
        value = value,
        confidence = confidence,
        reason = Reason(Reason.DATE_UNLABELLED, value),
        targetId = target,
    )

    @Test
    fun `a pending suggestion takes its id from the document, kind and value, and starts pending`() = runTest {
        val row = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.DATE, "2026-03-14"))
        assertThat(row.id).isEqualTo(suggestionId(doc.value, SuggestionKinds.DATE, "2026-03-14"))
        assertThat(row.status).isEqualTo(SuggestionStatus.PENDING)
        assertThat(row.createdAt).isEqualTo(2_000L)
    }

    @Test
    fun `the pending list holds the most confident suggestions first`() = runTest {
        val low = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.DATE, "2026-03-14", confidence = 0.55f))
        val high = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.TITLE, "Invoice", confidence = 0.75f))
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(low, high))
        assertThat(world.suggestions.observePending().first().map { it.id }).containsExactly(high.id, low.id).inOrder()
    }

    @Test
    fun `the evidence and the reason survive being stored and read back`() = runTest {
        val box = PageBox(0.1f, 0.2f, 0.6f, 0.3f)
        val source = proposal(SuggestionKinds.DATE, "2026-03-14").copy(evidence = Evidence("page-1", 2, box))
        val row = world.suggestions.pendingFrom(doc, source)
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(row))
        val read = world.suggestions.get(row.id)!!
        assertThat(read.evidence).isEqualTo(Evidence("page-1", 2, box))
        assertThat(read.reason).isEqualTo(Reason(Reason.DATE_UNLABELLED, "2026-03-14"))
    }

    @Test
    fun `a suggestion with no evidence has none to show, and is still kept`() = runTest {
        val row = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.FOLDER, "Tax", target = "f-1"))
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(row))
        val read = world.suggestions.get(row.id)!!
        assertThat(read.evidence).isNull()
        assertThat(read.targetId).isEqualTo("f-1")
    }

    @Test
    fun `replacing the pending set of a kind leaves the other kinds and the resolved rows alone`() = runTest {
        val name = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.NAME, "2026-03-14 Acme"))
        val date = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.DATE, "2026-03-14"))
        world.suggestions.replacePendingExcept(doc, kind = SuggestionKinds.NAME, proposals = listOf(name))
        world.suggestions.replacePending(doc, SuggestionKinds.NAME, listOf(name))
        world.suggestions.replacePendingExcept(doc, kind = SuggestionKinds.NAME, proposals = listOf(date))
        val pending = world.suggestions.observePending().first().map { it.kind }
        assertThat(pending).containsExactly(SuggestionKinds.NAME, SuggestionKinds.DATE)
    }

    @Test
    fun `a rejected suggestion is not offered again when the same proposal is stored again`() = runTest {
        val row = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.DATE, "2026-03-14"))
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(row))
        world.suggestions.resolve(row.id, SuggestionStatus.REJECTED, "2026-03-14")
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(row))
        assertThat(world.suggestions.observePending().first()).isEmpty()
        assertThat(world.suggestions.get(row.id)?.status).isEqualTo(SuggestionStatus.REJECTED)
    }

    @Test
    fun `a rejected suggestion that is reopened is pending again under the same id, and offered once more`() = runTest {
        val row = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.DATE, "2026-03-14"))
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(row))
        world.suggestions.resolve(row.id, SuggestionStatus.REJECTED, "2026-03-14")
        world.suggestions.reopen(row.id)
        assertThat(world.suggestions.get(row.id)?.status).isEqualTo(SuggestionStatus.PENDING)
        assertThat(world.suggestions.observePending().first().map { it.id }).containsExactly(row.id)
    }

    @Test
    fun `reopening a suggestion writes nothing while the organisation has AI turned off`() = runTest {
        val row = world.suggestions.pendingFrom(doc, proposal(SuggestionKinds.DATE, "2026-03-14"))
        world.suggestions.replacePendingExcept(doc, kind = "NOTHING", proposals = listOf(row))
        world.suggestions.resolve(row.id, SuggestionStatus.REJECTED, "2026-03-14")
        val store = world.suggestStore
        SuggestionRepository(store.suggestions, store.history, world.dispatchers, aiAllowed = { false }).reopen(row.id)
        assertThat(world.suggestions.get(row.id)?.status).isEqualTo(SuggestionStatus.REJECTED)
    }

    @Test
    fun `a stored status this build does not know is read as pending, not dropped`() = runTest {
        world.suggestStore.suggestions.insertAll(
            listOf(
                SuggestionEntity(
                    id = "future",
                    documentId = doc.value,
                    kind = SuggestionKinds.DATE,
                    value = "2026-03-14",
                    targetId = null,
                    confidence = 0.6f,
                    reason = Reason.DATE_UNLABELLED,
                    pageId = null,
                    pageIndex = null,
                    boxLeft = null,
                    boxTop = null,
                    boxRight = null,
                    boxBottom = null,
                    status = "FROM_A_NEWER_BUILD",
                    createdAt = 1L,
                    resolvedAt = null,
                ),
            ),
        )
        assertThat(world.suggestions.get("future")?.status).isEqualTo(SuggestionStatus.PENDING)
    }

    @Test
    fun `every recorded change is in the history, and an undone one is marked and kept`() = runTest {
        val first = world.suggestions.recordChange(doc, SuggestionKinds.NAME, ChangeSource.AUTO, "Scan", "Invoice", suggestionId = null)
        val second = world.suggestions.recordChange(doc, SuggestionKinds.FOLDER, ChangeSource.ACCEPTED, "", "f-1", suggestionId = "s")
        assertThat(world.suggestions.observeHistory().first().map { it.id }).containsExactly(first, second)
        world.suggestions.markUndone(first)
        val undone = world.suggestions.change(first)!!
        assertThat(undone.isUndone).isTrue()
        assertThat(undone.oldValue).isEqualTo("Scan")
        assertThat(world.suggestions.change(second)?.isUndone).isFalse()
    }

    @Test
    fun `the history remembers where each change came from`() = runTest {
        val id = world.suggestions.recordChange(doc, SuggestionKinds.TITLE, ChangeSource.ACCEPTED, "a", "b", suggestionId = "s-1")
        val change = world.suggestions.change(id)!!
        assertThat(change.source).isEqualTo(ChangeSource.ACCEPTED)
        assertThat(change.suggestionId).isEqualTo("s-1")
        assertThat(change.documentId).isEqualTo(doc)
    }
}
