// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import androidx.compose.ui.Modifier
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Rule
import app.openscanner.core.model.RuleAction
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.RuleTrigger
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule as JUnitRule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The rules screens in the matrix (FR-WFL-001): the list in Settings with and without rules, the editor on a new rule and on a
 * draft with a problem, and the log with a held match. Each screen is drawn from its stateless content, so no store is needed.
 *
 * Baselines are not recorded in the phase's build; the orchestrator's pass records them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RulesScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SettingsScreenshotTest` for why it cannot be the fixture itself. */
    @get:JUnitRule
    val rule: TestRule get() = screenshot.rule

    private val receipts = Rule(
        id = RuleId("r-receipts"),
        name = "Receipts",
        trigger = RuleTrigger.Captured(SourceMode.RECEIPT),
        condition = RuleCondition.SourceModeIs(SourceMode.RECEIPT),
        actions = listOf(RuleAction.Rename("Receipt {issuer} {date:yyyy-MM-dd}"), RuleAction.AddTags(listOf(TagId("t-tax")))),
    )

    private val paused = receipts.copy(id = RuleId("r-paused"), name = "Old scans", enabled = false, trigger = RuleTrigger.Finished)

    @Test
    fun rulesListEmpty() {
        screenshot.setContent {
            RulesListContent(
                title = "Rules",
                rules = emptyList(),
                onEnabled = { _, _ -> },
                onMove = { _, _ -> },
                onEdit = {},
                onDelete = {},
                onNew = {},
                onLog = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("rules_list_empty")
    }

    @Test
    fun rulesListWithRules() {
        screenshot.setContent {
            RulesListContent(
                title = "Rules",
                rules = listOf(receipts, paused),
                onEnabled = { _, _ -> },
                onMove = { _, _ -> },
                onEdit = {},
                onDelete = {},
                onNew = {},
                onLog = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("rules_list")
    }

    @Test
    fun ruleEditorNewRule() {
        screenshot.setContent {
            RuleEditorScreen(
                ruleId = null,
                state = RuleEditorState(loaded = true),
                onAction = {},
                onBack = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("rule_editor_new")
    }

    @Test
    fun ruleEditorShowsProblems() {
        screenshot.setContent {
            RuleEditorScreen(
                ruleId = "r-receipts",
                state = RuleEditorState(
                    loaded = true,
                    draft = RuleDraft.of(receipts).copy(actions = listOf(RuleAction.AddTags(emptyList()))),
                    showProblems = true,
                ),
                onAction = {},
                onBack = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("rule_editor_problems")
    }

    @Test
    fun ruleLogWithAHeldMatch() {
        val held = RuleLogEntry(
            id = 1,
            ruleId = RuleId("r-receipts"),
            ruleName = "Receipts",
            documentId = DocumentId("d1"),
            documentTitle = "Scan 3",
            eventKey = "finished:1",
            status = RuleLogStatus.HELD,
            at = 1_700_000_000_000L,
            planned = receipts.actions,
        )
        screenshot.setContent {
            RuleLogScreen(
                entries = listOf(held),
                onUndo = {},
                onApply = {},
                onDismiss = {},
                onBack = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("rule_log_held")
    }

    @Test
    fun ruleLogEmpty() {
        screenshot.setContent {
            RuleLogScreen(
                entries = emptyList(),
                onUndo = {},
                onApply = {},
                onDismiss = {},
                onBack = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("rule_log_empty")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
