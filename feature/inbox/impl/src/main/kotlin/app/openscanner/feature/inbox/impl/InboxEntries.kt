// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.inbox.impl

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.InboxRoute
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osScreenViewModel
import kotlinx.coroutines.flow.Flow

/**
 * What the inbox needs from the app: its repositories and use cases, the way to find a page's picture, and the count the Settings
 * row shows. The app builds it once and hands it over, because a feature does not reach into the container itself (ADR-0014).
 */
class InboxDependencies(
    val suggestions: SuggestionRepository,
    val actions: SuggestionActions,
    val correspondents: CorrespondentRepository,
    val fields: CustomFieldRepository,
    /** The picture a page's source crop is cut from, or null when the page has none. */
    val pageImage: suspend (pageId: String) -> PageImage?,
    /** How many suggestions are waiting, for the Settings row. */
    val pendingCount: Flow<Int>,
)

/** The inbox destination (M6 6.1). Installed by hand beside the contributed installers, as the return screen is. */
class InboxEntries(
    private val navigator: AppNavigator,
    private val dependencies: InboxDependencies,
) : EntryInstaller {
    override val order: Int = 45

    override fun EntryProviderScope<NavKey>.install() {
        entry<InboxRoute> {
            // Built through the helper, not inline, so the ViewModel survives recomposition (the same reason SearchEntries gives).
            val viewModel = osScreenViewModel(key = "inbox") {
                InboxViewModel(
                    suggestions = dependencies.suggestions,
                    actions = dependencies.actions,
                    correspondents = dependencies.correspondents,
                    fields = dependencies.fields,
                )
            }
            InboxScreen(
                viewModel = viewModel,
                title = stringResource(R.string.os_feature_inbox_impl_title),
                subtitle = stringResource(R.string.os_feature_inbox_impl_subtitle),
                onBack = { navigator.back() },
                pageImage = dependencies.pageImage,
            )
        }
    }
}

/**
 * The Settings row that opens the inbox, with how many suggestions are waiting (M6 6.1-01). Settings lists it among its sections, so
 * the inbox is reachable without a new destination in the dock.
 */
class InboxSettingsSection(
    private val pendingCount: Flow<Int>,
    private val onOpen: () -> Unit,
) : SettingsSection {
    override val id: String = "suggestions"

    /** After Naming (170), so the AI sections sit together. */
    override val order: Int = 175
    override val searchKeywords: List<String> =
        listOf("suggestions", "inbox", "review", "history", "undo", "correspondent", "custom field", "waiting")

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_inbox_impl_settings_title)

    @Composable
    override fun Content(modifier: Modifier) {
        val waiting by pendingCount.collectAsStateWithLifecycle(initialValue = 0)
        OsSettingsSectionFrame(
            title = title(),
            modifier = modifier,
            subtitle = stringResource(R.string.os_feature_inbox_impl_settings_subtitle),
            art = null,
        ) {
            OsListRow(
                title = stringResource(R.string.os_feature_inbox_impl_settings_open),
                subtitle = stringResource(R.string.os_feature_inbox_impl_settings_waiting, waiting),
                onClick = onOpen,
            )
        }
    }
}
