// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.AutomationEditRoute
import app.openscanner.core.navigation.AutomationLogRoute
import app.openscanner.core.navigation.AutomationOtherAppsRoute
import app.openscanner.core.navigation.AutomationsRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.RecipeEditRoute
import app.openscanner.core.navigation.RecipesRoute
import app.openscanner.core.navigation.RuleEditRoute
import app.openscanner.core.navigation.RuleLogRoute
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey

/**
 * The Automations link in Settings (Milestone R, R.7; D13: Settings keeps a link row to Automations). Rules, recipes and the other
 * apps' key now live in Automations, under Tools; this row is how Settings still reaches them. R.13 moves it into "Library and
 * naming"; until then it keeps the Rules section's place and id, so Settings search still finds it.
 */
class RulesSection : SettingsSection {
    override val id: String = "rules"

    override val order: Int = 177

    override val searchKeywords: List<String> = listOf(
        "automations", "automation", "rules", "recipes", "file", "filing", "tag", "share", "undo", "log", "receipt",
        "schedule", "Tasker", "MacroDroid", "Automate", "key",
    )

    /** The Library and naming room (R.13): a link row to Automations, which own the rules, recipes and the log. */
    override val group: SettingsGroup = SettingsGroup.LIBRARY

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_rules_impl_automations_title)

    /** The one row here leads to Automations (R.7 moved the rules and recipes there; search reaches them through it). */
    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "automations.open",
            title = stringResource(R.string.os_feature_rules_impl_automations_title),
            kind = SettingKind.LINK,
            keywords = listOf("rules", "recipes", "file", "filing", "tag", "share", "log", "receipt", "schedule", "undo"),
        ),
    )

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<AutomationsLinkViewModel>()
        OsSettingsSectionFrame(title = title(), modifier = modifier) {
            OsListRow(
                title = stringResource(R.string.os_feature_rules_impl_automations_title),
                subtitle = stringResource(R.string.os_feature_rules_impl_settings_link),
                leading = OsIcons.Sliders,
                onClick = viewModel::open,
                modifier = Modifier.settingsRowHighlight("automations.open", highlightEntryId),
            )
        }
    }
}

/** Opens Automations from the Settings row. */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class AutomationsLinkViewModel(private val navigator: AppNavigator) : ViewModel() {
    fun open() {
        navigator.goTo(AutomationsRoute())
    }
}

/**
 * The automation destinations (R.7): the list, the sentence builder and the one log. The routes of before R.7 answer here too, so
 * every link that opened Rules, the rule editor, the rule log, Recipes or the recipe editor (the Library's "Run on…", a document's
 * Share sheet, a shortcut) opens its part of Automations.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class RulesEntries(
    private val navigator: AppNavigator,
) : EntryInstaller {
    override val order: Int = 215

    override fun EntryProviderScope<NavKey>.install() {
        entry<AutomationsRoute> { route ->
            AutomationsDestination(documentIds = route.documentIds, onBack = { navigator.back() })
        }
        entry<RecipesRoute> { route ->
            AutomationsDestination(documentIds = route.documentIds, onBack = { navigator.back() })
        }
        entry<AutomationEditRoute> { route ->
            AutomationEditorDestination(
                automationId = route.automationId,
                runByHand = route.runByHand,
                onBack = { navigator.back() },
                onOtherApps = { navigator.goTo(AutomationOtherAppsRoute) },
            )
        }
        entry<RuleEditRoute> { route ->
            AutomationEditorDestination(
                automationId = route.ruleId,
                runByHand = false,
                onBack = { navigator.back() },
                onOtherApps = { navigator.goTo(AutomationOtherAppsRoute) },
            )
        }
        entry<RecipeEditRoute> { route ->
            AutomationEditorDestination(
                automationId = route.recipeId,
                runByHand = true,
                onBack = { navigator.back() },
                onOtherApps = { navigator.goTo(AutomationOtherAppsRoute) },
            )
        }
        entry<AutomationLogRoute> { AutomationLogDestination(onBack = { navigator.back() }) }
        entry<RuleLogRoute> { AutomationLogDestination(onBack = { navigator.back() }) }
    }
}
