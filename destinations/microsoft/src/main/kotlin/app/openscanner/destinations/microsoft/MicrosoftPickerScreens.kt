// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.microsoft

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel

/**
 * Settings → Destinations → SharePoint → Choose library (FR-SND-009): search for a site, open it, and pick one of its
 * document libraries.
 * The choice is kept at once, and the screen goes back.
 */
@Composable
fun SharePointLibraryScreen(onBack: () -> Unit) {
    val viewModel = osViewModel<SharePointLibraryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) {
        if (state.done) onBack()
    }
    OsScreen(
        title = stringResource(R.string.os_destinations_microsoft_library_title),
        subtitle = stringResource(R.string.os_destinations_microsoft_library_subtitle),
    ) { modifier ->
        Column(
            modifier = modifier.fillMaxWidth().padding(horizontal = OsSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
        ) {
            state.current?.let { current ->
                Text(
                    text = stringResource(R.string.os_destinations_microsoft_picker_chosen, current.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }
            OsTextField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                label = stringResource(R.string.os_destinations_microsoft_library_search_hint),
                singleLine = true,
            )
            OsPrimaryButton(
                text = stringResource(R.string.os_destinations_microsoft_library_search),
                onClick = viewModel::search,
                enabled = !state.loading && state.query.isNotBlank(),
            )
            if (state.loading) {
                Text(
                    text = stringResource(R.string.os_destinations_microsoft_picker_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }
            state.message?.let { message ->
                Text(
                    text = stringResource(pickerMessageRes(message)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }

            val site = state.site
            if (site == null) {
                state.sites.forEach { found ->
                    OsListRow(title = found.name, onClick = { viewModel.openSite(found) })
                }
            } else {
                OsTextButton(
                    text = stringResource(R.string.os_destinations_microsoft_library_back_to_sites),
                    onClick = viewModel::showSites,
                )
                Text(
                    text = stringResource(R.string.os_destinations_microsoft_library_libraries, site.name),
                    style = MaterialTheme.typography.titleSmall,
                    color = OsTheme.colors.ink,
                )
                state.libraries.forEach { library ->
                    OsListRow(title = library.name, onClick = { viewModel.choose(library) })
                }
            }
        }
    }
}

/**
 * Settings → Destinations → OneNote → Choose section (FR-SND-014): one of the person's sections, or the OpenScanner
 * notebook's Scans
 * section, which the destination creates when it first needs it.
 */
@Composable
fun OneNoteSectionScreen(onBack: () -> Unit) {
    val viewModel = osViewModel<OneNoteSectionViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) {
        if (state.done) onBack()
    }
    OsScreen(
        title = stringResource(R.string.os_destinations_microsoft_section_title),
        subtitle = stringResource(R.string.os_destinations_microsoft_section_subtitle),
    ) { modifier ->
        Column(
            modifier = modifier.fillMaxWidth().padding(horizontal = OsSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
        ) {
            if (state.loading) {
                Text(
                    text = stringResource(R.string.os_destinations_microsoft_picker_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }
            state.message?.let { message ->
                Text(
                    text = stringResource(pickerMessageRes(message)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }
            OsListRow(
                title = stringResource(R.string.os_destinations_microsoft_section_default),
                subtitle = stringResource(R.string.os_destinations_microsoft_section_default_subtitle),
                onClick = viewModel::useDefault,
            )
            state.sections.forEach { section ->
                OsListRow(title = section.name, onClick = { viewModel.choose(section) })
            }
        }
    }
}

private fun pickerMessageRes(message: PickerMessage): Int = when (message) {
    PickerMessage.SIGN_IN -> R.string.os_destinations_microsoft_picker_sign_in
    PickerMessage.BLOCKED -> R.string.os_destinations_microsoft_picker_blocked
    PickerMessage.FAILED -> R.string.os_destinations_microsoft_picker_failed
    PickerMessage.NO_SITES -> R.string.os_destinations_microsoft_library_none_found
    PickerMessage.NO_LIBRARIES -> R.string.os_destinations_microsoft_library_no_libraries
    PickerMessage.NO_SECTIONS -> R.string.os_destinations_microsoft_section_none
}
