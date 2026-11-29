// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.inbox.impl

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.domain.correspondent.CorrespondentRepository
import app.openscanner.core.domain.fields.CustomFieldRepository
import app.openscanner.core.domain.suggest.RuleMatchSuggestions
import app.openscanner.core.domain.suggest.SuggestionActions
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.model.PageId
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.InboxRoute
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osScreenViewModel
import app.openscanner.core.ui.settingsRowHighlight
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/** How many of the newest rule-log entries the inbox reads for held matches. A held match older than these is not listed. */
private const val HELD_LOOKBACK: Int = 200

/**
 * The inbox destination (M6 6.1). Contributed to the app's graph like the other feature destinations; its dependencies are the
 * suggestion layer's repositories and use cases, which the app graph provides from the container.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class InboxEntries(
    private val navigator: AppNavigator,
    private val suggestions: SuggestionRepository,
    private val actions: SuggestionActions,
    private val correspondents: CorrespondentRepository,
    private val fields: CustomFieldRepository,
    private val documents: DocumentRepository,
    private val rules: RuleStore,
    private val folders: FolderRepository,
    private val tags: TagRepository,
) : EntryInstaller {
    override val order: Int = 45

    override fun EntryProviderScope<NavKey>.install() {
        entry<InboxRoute> {
            // Built through the helper, not inline, so the ViewModel survives recomposition (the same reason SearchEntries gives).
            val viewModel = osScreenViewModel(key = "inbox") {
                InboxViewModel(
                    suggestions = suggestions,
                    actions = actions,
                    correspondents = correspondents,
                    fields = fields,
                    // The rules' held matches wait in the inbox beside the suggestions (M6 6.5 integration).
                    heldMatches = rules.observeEntries(HELD_LOOKBACK).map { RuleMatchSuggestions.from(it) },
                    // A history row names a folder or a tag rather than showing its id (A9e-021).
                    folderAndTagNames = combine(folders.observeAll(), tags.observeAll()) { folderList, tagList ->
                        folderList.associate { it.id.value to it.name } + tagList.associate { it.id.value to it.name }
                    },
                )
            }
            InboxScreen(
                viewModel = viewModel,
                title = stringResource(R.string.os_feature_inbox_impl_title),
                subtitle = stringResource(R.string.os_feature_inbox_impl_subtitle),
                onBack = { navigator.back() },
                pageImage = { pageId ->
                    documents.page(PageId(pageId))?.let { page ->
                        PageImage(path = page.renderPath ?: page.originalPath, width = page.width, height = page.height)
                    }
                },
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

    /** The Library and naming room (R.13): the suggestions waiting for a tap, and the way into the review inbox. */
    override val group: SettingsGroup = SettingsGroup.LIBRARY

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_inbox_impl_settings_title)

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "suggestions.open",
            title = stringResource(R.string.os_feature_inbox_impl_settings_open),
            kind = SettingKind.LINK,
            keywords = listOf("suggestions", "inbox", "review", "history", "undo", "correspondent", "custom field", "ai"),
        ),
    )

    /** How many suggestions are waiting now, read from the same store the inbox reads. */
    @Composable
    override fun summary(): String? {
        val waiting by pendingCount.collectAsStateWithLifecycle(initialValue = 0)
        return pluralStringResource(R.plurals.os_feature_inbox_impl_settings_waiting, waiting, waiting)
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val waiting by pendingCount.collectAsStateWithLifecycle(initialValue = 0)
        OsSettingsSectionFrame(
            title = title(),
            modifier = modifier,
            subtitle = stringResource(R.string.os_feature_inbox_impl_settings_subtitle),
            art = null,
        ) {
            OsListRow(
                title = stringResource(R.string.os_feature_inbox_impl_settings_open),
                subtitle = pluralStringResource(R.plurals.os_feature_inbox_impl_settings_waiting, waiting, waiting),
                onClick = onOpen,
                modifier = Modifier.settingsRowHighlight("suggestions.open", highlightEntryId),
            )
        }
    }
}
