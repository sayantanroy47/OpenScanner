// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.RuleEditRoute
import app.openscanner.core.navigation.RuleLogRoute
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The Rules section in Settings (FR-WFL-001): the rules in the order they run, with on/off, reorder and edit, and the way to the
 * rule log. It sits after Naming, because a rule may use the names and fields that section makes.
 */
class RulesSection : SettingsSection {
    override val id: String = "rules"

    // After the review inbox (175): the rules file what the inbox would otherwise ask about. Two sections on one order swapped places.
    override val order: Int = 177

    override val searchKeywords: List<String> =
        listOf("rules", "automation", "file", "filing", "tag", "send", "undo", "log", "receipt", "schedule")

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_rules_impl_section_title)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = osViewModel<RulesListViewModel>()
        val rules by viewModel.rules.collectAsStateWithLifecycle()
        RulesListContent(
            title = title(),
            rules = rules,
            onEnabled = viewModel::setEnabled,
            onMove = viewModel::move,
            onEdit = { viewModel.openRule(it.id) },
            onDelete = viewModel::delete,
            onNew = viewModel::openNew,
            onLog = viewModel::openLog,
            modifier = modifier,
        )
    }
}

/** The rule screens' destinations: the editor for one rule or a new one, and the log (ADR-0014). */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class RulesEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 215

    override fun EntryProviderScope<NavKey>.install() {
        entry<RuleEditRoute> { route ->
            RuleEditorDestination(ruleId = route.ruleId, onBack = { navigator.back() })
        }
        entry<RuleLogRoute> {
            RuleLogDestination(onBack = { navigator.back() })
        }
    }
}

/** The editor, bound to its view model. The draft is opened once for [ruleId]; recomposition never reopens it. */
@Composable
private fun RuleEditorDestination(ruleId: String?, onBack: () -> Unit) {
    val viewModel = osViewModel<RuleEditorViewModel>()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(ruleId) { viewModel.start(ruleId) }
    if (!state.loaded) {
        Text(text = stringResource(R.string.os_feature_rules_impl_editor_loading))
        return
    }
    CompositionLocalProvider(LocalProfileNames provides state.profileNames) {
        RuleEditorScreen(
            ruleId = ruleId,
            state = state,
            onAction = viewModel::onAction,
            onBack = onBack,
        )
    }
}

/** The log, bound to its view model. */
@Composable
private fun RuleLogDestination(onBack: () -> Unit) {
    val viewModel = osViewModel<RuleLogViewModel>()
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val profileNames by viewModel.profileNames.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalProfileNames provides profileNames) {
        RuleLogScreen(
            entries = entries,
            onUndo = { viewModel.undo(it) },
            onApply = viewModel::apply,
            onDismiss = viewModel::dismiss,
            onBack = onBack,
        )
    }
}
