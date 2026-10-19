// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.naming.NamingTemplate
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel

/**
 * Settings -> Naming (M1 2.3-01, FR-AI-003): how a saved document is named.
 *
 * The person turns naming on or off, picks one of the templates the app offers or writes their own, and sees at once what
 * it does to an example document. The tokens are one tap each. A template with a problem stays in the field with the
 * problem written under it, and is not saved until it is right.
 */
class NamingSection : SettingsSection {
    override val id: String = "naming"

    /** After Text recognition (150), where the text a name is made from is read. */
    override val order: Int = 170
    override val searchKeywords: List<String> =
        listOf("naming", "name", "template", "rename", "title", "date", "issuer", "file name", "automatic")

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_naming_title)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = osViewModel<NamingSettingsViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        NamingSettingsContent(
            state = state,
            onAction = viewModel::onAction,
            title = title(),
            modifier = modifier,
        )
    }
}

/** The section as drawn: a stateless screen over [NamingSettingsState], so a screenshot can show any state. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NamingSettingsContent(
    state: NamingSettingsState,
    onAction: (NamingSettingsAction) -> Unit,
    title: String,
    modifier: Modifier = Modifier,
) {
    OsSettingsSectionFrame(
        title = title,
        modifier = modifier,
        subtitle = stringResource(R.string.os_feature_settings_impl_naming_subtitle),
        art = PaperCutArt.TEXT,
    ) {
        OsSwitchRow(
            title = stringResource(R.string.os_feature_settings_impl_naming_enabled),
            checked = state.enabled,
            onCheckedChange = { onAction(NamingSettingsAction.SetEnabled(it)) },
            subtitle = stringResource(R.string.os_feature_settings_impl_naming_enabled_subtitle),
        )
        OsDivider()
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = stringResource(R.string.os_feature_settings_impl_naming_template),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                NamingPreset.entries.forEach { preset ->
                    OsChip(
                        text = stringResource(presetLabel(preset)),
                        selected = state.preset == preset,
                        onClick = { onAction(NamingSettingsAction.PickPreset(preset)) },
                    )
                }
            }
            val problem = state.problems.firstOrNull()
            OutlinedTextField(
                value = state.template,
                onValueChange = { onAction(NamingSettingsAction.EditTemplate(it)) },
                singleLine = true,
                isError = problem != null,
                label = { Text(stringResource(R.string.os_feature_settings_impl_naming_field)) },
                supportingText = {
                    if (problem != null) Text(stringResource(problemText(problem), *problemArgs(problem)))
                },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 12.dp),
            ) {
                NamingTemplate.TOKENS.forEach { token ->
                    OsChip(
                        text = "{$token}",
                        onClick = { onAction(NamingSettingsAction.EditTemplate(state.template + "{$token}")) },
                    )
                }
            }
            Text(
                text = stringResource(R.string.os_feature_settings_impl_naming_example),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(top = 16.dp),
            )
            Text(
                text = state.preview ?: stringResource(R.string.os_feature_settings_impl_naming_preview_none),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 4.dp),
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_settings_impl_naming_use_default),
                onClick = { onAction(NamingSettingsAction.UseDefault) },
            )
        }
    }
}

@StringRes
private fun presetLabel(preset: NamingPreset): Int = when (preset) {
    NamingPreset.DATE_ISSUER -> R.string.os_feature_settings_impl_naming_preset_date_issuer
    NamingPreset.ISSUER_DATE -> R.string.os_feature_settings_impl_naming_preset_issuer_date
    NamingPreset.DATE_TITLE -> R.string.os_feature_settings_impl_naming_preset_date_title
    NamingPreset.DATE_ISSUER_NUMBER -> R.string.os_feature_settings_impl_naming_preset_date_issuer_number
}

@StringRes
private fun problemText(problem: NamingTemplate.Problem): Int = when (problem) {
    NamingTemplate.Problem.Empty -> R.string.os_feature_settings_impl_naming_error_empty
    NamingTemplate.Problem.Unbalanced -> R.string.os_feature_settings_impl_naming_error_unbalanced
    is NamingTemplate.Problem.UnknownToken -> R.string.os_feature_settings_impl_naming_error_unknown
    is NamingTemplate.Problem.BadDatePattern -> R.string.os_feature_settings_impl_naming_error_date
    is NamingTemplate.Problem.BadCounterWidth -> R.string.os_feature_settings_impl_naming_error_counter
}

private fun problemArgs(problem: NamingTemplate.Problem): Array<Any> = when (problem) {
    is NamingTemplate.Problem.UnknownToken -> arrayOf<Any>(problem.name.ifEmpty { "{}" })
    is NamingTemplate.Problem.BadDatePattern -> arrayOf<Any>(problem.pattern)
    is NamingTemplate.Problem.BadCounterWidth -> arrayOf<Any>(problem.width)
    NamingTemplate.Problem.Empty, NamingTemplate.Problem.Unbalanced -> arrayOf<Any>()
}
