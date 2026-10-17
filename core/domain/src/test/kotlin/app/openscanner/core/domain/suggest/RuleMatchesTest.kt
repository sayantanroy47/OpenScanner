// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.suggest

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.testing.TemporaryFileStoreRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** A held rule match, as the inbox shows it: the mapping from the rule log, its id, and Apply and Dismiss through the rules engine. */
class RuleMatchesTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    /** A test stand-in for the rules engine: it records what it was asked, and answers for the entries it holds. */
    private class FakeHeld(private val held: Set<Long>) : HeldRuleActions {
        val applied = mutableListOf<Long>()
        val dismissed = mutableListOf<Long>()

        override suspend fun apply(entryId: Long): Boolean {
            if (entryId !in held) return false
            applied += entryId
            return true
        }

        override suspend fun dismiss(entryId: Long): Boolean {
            if (entryId !in held) return false
            dismissed += entryId
            return true
        }
    }

    private fun entry(id: Long, status: RuleLogStatus, rule: String = "File invoices") = RuleLogEntry(
        id = id,
        ruleId = RuleId("rule-$id"),
        ruleName = rule,
        documentId = DocumentId("doc-$id"),
        documentTitle = "Invoice $id",
        eventKey = "finished:$id",
        status = status,
        at = 1_000L + id,
    )

    // ------------------------------------------------------------------ the mapping

    @Test
    fun `only held entries become suggestions, and applied, dismissed and undone ones do not`() {
        val suggestions = RuleMatchSuggestions.from(
            listOf(
                entry(1, RuleLogStatus.HELD),
                entry(2, RuleLogStatus.APPLIED),
                entry(3, RuleLogStatus.DISMISSED),
                entry(4, RuleLogStatus.UNDONE),
                entry(5, RuleLogStatus.HELD),
            ),
        )
        assertThat(suggestions.map { it.targetId }).containsExactly("1", "5").inOrder()
    }

    @Test
    fun `a held match is a rule-kind suggestion, named by its rule, for its document, pending, and never more sure than the rule`() {
        val suggestion = RuleMatchSuggestions.from(listOf(entry(7, RuleLogStatus.HELD))).single()
        assertThat(suggestion.id).isEqualTo("rule:7")
        assertThat(suggestion.kind).isEqualTo(SuggestionKinds.RULE)
        assertThat(suggestion.value).isEqualTo("File invoices")
        assertThat(suggestion.documentId).isEqualTo(DocumentId("doc-7"))
        assertThat(suggestion.status).isEqualTo(SuggestionStatus.PENDING)
        assertThat(suggestion.reason).isEqualTo(Reason(Reason.RULE_HELD, "File invoices"))
        assertThat(suggestion.evidence).isNull()
        assertThat(suggestion.confidence).isLessThan(SuggestionPolicy.AUTO_APPLY)
        assertThat(suggestion.createdAt).isEqualTo(1_007L)
    }

    @Test
    fun `the id of a rule match and the entry it names are each other's inverse`() {
        assertThat(RuleMatchSuggestions.entryIdOf(RuleMatchSuggestions.idOf(42L))).isEqualTo(42L)
        assertThat(RuleMatchSuggestions.entryIdOf("doc-1")).isNull()
        assertThat(RuleMatchSuggestions.entryIdOf("rule:not-a-number")).isNull()
    }

    @Test
    fun `no held entries means no rule matches in the inbox`() {
        assertThat(RuleMatchSuggestions.from(emptyList())).isEmpty()
        assertThat(RuleMatchSuggestions.from(listOf(entry(1, RuleLogStatus.APPLIED)))).isEmpty()
    }

    // ------------------------------------------------------------------ Apply and Dismiss go to the rules engine

    @Test
    fun `apply on a rule match runs it through the rules engine, and is not a stored suggestion`() = runTest {
        val rules = FakeHeld(held = setOf(7L))
        val actions = SuggestionFixture(temp, rules).actions
        val result = actions.accept("rule:7")
        assertThat(result.isSuccess).isTrue()
        assertThat(rules.applied).containsExactly(7L)
    }

    @Test
    fun `apply on a rule match the engine no longer holds is refused`() = runTest {
        val rules = FakeHeld(held = setOf(7L))
        val actions = SuggestionFixture(temp, rules).actions
        assertThat(actions.accept("rule:8").isSuccess).isFalse()
        assertThat(rules.applied).isEmpty()
    }

    @Test
    fun `dismiss on a rule match drops it through the rules engine`() = runTest {
        val rules = FakeHeld(held = setOf(7L))
        val actions = SuggestionFixture(temp, rules).actions
        assertThat(actions.reject("rule:7").isSuccess).isTrue()
        assertThat(rules.dismissed).containsExactly(7L)
        assertThat(actions.reject("rule:8").isSuccess).isFalse()
    }

    @Test
    fun `a rule match with no rules engine in the build is refused, not run`() = runTest {
        val actions = SuggestionFixture(temp).actions
        assertThat(actions.accept("rule:7").isSuccess).isFalse()
        assertThat(actions.reject("rule:7").isSuccess).isFalse()
    }
}
