// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.domain.recipe.RecipeRunRow
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.CopyQueued
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The one log (R.7): the rule log and the copy runs as one list, newest first, and how often each automation ran. */
class AutomationLogTest {
    private fun entry(id: Long, automation: String, at: Long, status: RuleLogStatus = RuleLogStatus.APPLIED, run: String? = null) =
        RuleLogEntry(
            id = id,
            ruleId = RuleId(automation),
            ruleName = automation,
            documentId = DocumentId("d$id"),
            documentTitle = "Doc $id",
            eventKey = "e$id",
            status = status,
            at = at,
            changes = listOfNotNull(run?.let { CopyQueued(it) }),
        )

    private fun run(id: String, name: String, at: Long) = RecipeRunRow(id = id, recipeName = name, createdAt = at, finished = true)

    @Test
    fun `the two logs are one list, newest first, and a copy an automation queued is listed once`() {
        val queued = AutomationRunIds.next(AutomationId("a"))
        val lines = AutomationLog.merge(
            entries = listOf(entry(1, "a", at = 10, run = queued), entry(2, "b", at = 30)),
            runs = listOf(run(queued, "A", at = 11), run("old", "Office", at = 20)),
        )

        assertThat(lines.map { it.key }).containsExactly("entry:2", "run:old", "entry:1").inOrder()
    }

    @Test
    fun `an automation's count is its applied entries and its own runs, and a run from before R7 counts by name`() {
        val a = Automation(id = AutomationId("a"), name = "Office", trigger = AutomationTrigger.Manual)
        val b = Automation(id = AutomationId("b"), name = "Receipts")
        val stats = AutomationLog.statsOf(
            automations = listOf(a, b),
            entries = listOf(
                entry(1, "b", at = 5),
                entry(2, "b", at = 9),
                entry(3, "b", at = 12, status = RuleLogStatus.HELD),
            ),
            runs = listOf(
                run(AutomationRunIds.next(AutomationId("a")), "Office", at = 40),
                run("from-before-r7", "Office", at = 30),
                run(AutomationRunIds.next(AutomationId("other")), "Office", at = 50),
            ),
        )

        assertThat(stats.getValue(AutomationId("a"))).isEqualTo(AutomationStats(runs = 2, lastAt = 40))
        assertThat(stats.getValue(AutomationId("b"))).isEqualTo(AutomationStats(runs = 2, lastAt = 9))
    }

    @Test
    fun `a run id names its automation, and an old one names none`() {
        assertThat(AutomationRunIds.automationOf(AutomationId("r123").let(AutomationRunIds::next))).isEqualTo(AutomationId("r123"))
        assertThat(AutomationRunIds.automationOf("3f2a-uuid-style")).isNull()
    }
}
