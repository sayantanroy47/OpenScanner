// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import androidx.compose.ui.Modifier
import app.openscanner.core.domain.rules.AutomationLogLine
import app.openscanner.core.domain.rules.AutomationStats
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationId
import app.openscanner.core.model.AutomationStep
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.RuleCondition
import app.openscanner.core.model.RuleId
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import kotlinx.serialization.json.JsonObject
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule as JUnitRule

/**
 * The automation screens in the matrix (R.7): the list loading, empty and with sentences, the sentence builder on a new automation
 * and with problems, and the one log with a held match. Each is drawn from its stateless content, so no store is needed.
 *
 * Baselines are not recorded in the phase's build; the orchestrator's pass records them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutomationsScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `SettingsScreenshotTest` for why it cannot be the fixture itself. */
    @get:JUnitRule
    val rule: TestRule get() = screenshot.rule

    private val receipts = Automation(
        id = AutomationId("a-receipts"),
        name = "Receipts",
        trigger = AutomationTrigger.Scanned(SourceMode.RECEIPT),
        conditions = RuleCondition.Group(items = listOf(RuleCondition.TextContains(terms = "Lidl, Aldi"))),
        steps = listOf(AutomationStep.ReadTotals, AutomationStep.AddToExpenses(null), AutomationStep.AddTags(listOf(TagId("t")))),
    )

    private val smaller = Automation(
        id = AutomationId("a-smaller"),
        name = "Smaller",
        trigger = AutomationTrigger.Manual,
        steps = listOf(AutomationStep.FileStep("compress", JsonObject(emptyMap())), AutomationStep.SendTo("drive")),
    )

    private fun list(state: AutomationsUiState, documentIds: List<String> = emptyList()) {
        screenshot.setContent {
            AutomationsContent(
                state = state,
                documentIds = documentIds,
                onBack = {},
                onEnabled = { _, _ -> },
                onRun = {},
                onOpen = {},
                onMove = { _, _ -> },
                onShareFile = {},
                onDelete = {},
                onNew = {},
                onLog = {},
                onOtherApps = {},
                onOtherAppsEnabled = {},
                onImport = {},
                onDismissProblems = {},
                onOpenTrash = {},
                modifier = Modifier,
            )
        }
    }

    @Test
    fun automationsLoading() {
        list(AutomationsUiState(loading = true))
        screenshot.capture("automations_loading")
    }

    @Test
    fun automationsEmpty() {
        list(AutomationsUiState(loading = false))
        screenshot.capture("automations_empty")
    }

    @Test
    fun automationsAsSentences() {
        list(
            AutomationsUiState(
                loading = false,
                rows = listOf(
                    AutomationRow(receipts, AutomationStats(runs = 14, lastAt = 1_760_950_320_000L)),
                    AutomationRow(smaller, AutomationStats(runs = 0, lastAt = null)),
                ),
                otherAppsOn = true,
                inTrash = 1,
            ),
            documentIds = listOf("d1", "d2", "d3"),
        )
        screenshot.capture("automations_list")
    }

    @Test
    fun editorNewAutomation() {
        screenshot.setContent {
            AutomationEditorContent(
                isNew = true,
                state = AutomationEditorState(loaded = true),
                parametersOf = { emptyList() },
                onAction = {},
                onDelete = {},
                onBack = {},
                onOtherApps = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("automation_editor_new")
    }

    @Test
    fun editorWithProblems() {
        screenshot.setContent {
            AutomationEditorContent(
                isNew = false,
                state = AutomationEditorState(
                    loaded = true,
                    draft = AutomationDraft.of(receipts).copy(steps = listOf(AutomationStep.AddTags(emptyList()))),
                    showProblems = true,
                ),
                parametersOf = { emptyList() },
                onAction = {},
                onDelete = {},
                onBack = {},
                onOtherApps = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("automation_editor_problems")
    }

    @Test
    fun logWithAHeldMatch() {
        val held = RuleLogEntry(
            id = 1,
            ruleId = RuleId("a-receipts"),
            ruleName = "Receipts",
            documentId = DocumentId("d1"),
            documentTitle = "Scan 3",
            eventKey = "finished:1",
            status = RuleLogStatus.HELD,
            at = 1_700_000_000_000L,
        )
        screenshot.setContent {
            AutomationLogContent(
                state = AutomationLogState(loading = false, lines = listOf(AutomationLogLine.Changed(held))),
                onUndo = {},
                onApply = {},
                onDismiss = {},
                onOpenRun = {},
                onBack = {},
                modifier = Modifier,
            )
        }
        screenshot.capture("automation_log_held")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
