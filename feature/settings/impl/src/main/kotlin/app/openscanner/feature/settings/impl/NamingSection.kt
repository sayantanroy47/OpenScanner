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
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.TemplateTokenChips
import app.openscanner.core.ui.TemplateTokenChoice
import app.openscanner.core.ui.TemplateTokenField
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight

/**
 * Settings -> Library and naming, the naming block (FR-LIB-005, Milestone R R.13b).
 *
 * The person turns naming on or off and picks one of the patterns the app offers, and sees at once what it does to an example
 * document. The template itself is an expert control: it sits on the room's Advanced page, where its parts are labelled chips
 * ("Title", "Date") and never braces. A template with a problem stays in the field with the problem written under it, and is not
 * saved until it is right.
 */
class NamingSection : SettingsSection {
    override val id: String = "naming"

    /** After Text recognition (150), where the text a name is made from is read. */
    override val order: Int = 170
    override val searchKeywords: List<String> =
        listOf("naming", "name", "template", "rename", "title", "date", "issuer", "file name", "automatic")

    /** The Library and naming room (R.13): how a saved document is named. */
    override val group: SettingsGroup = SettingsGroup.LIBRARY

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_naming_title)

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "naming.enabled",
            title = stringResource(R.string.os_feature_settings_impl_naming_enabled),
            keywords = listOf("automatic", "auto", "name", "rename", "saved"),
        ),
        SettingEntry(
            id = "naming.preset",
            title = stringResource(R.string.os_feature_settings_impl_naming_presets),
            kind = SettingKind.CHOICE,
            keywords = listOf("pattern", "preset", "date", "issuer", "title", "format"),
        ),
        SettingEntry(
            id = "naming.template",
            title = stringResource(R.string.os_feature_settings_impl_naming_template),
            kind = SettingKind.CHOICE,
            keywords = listOf("template", "pattern", "date", "issuer", "title", "file name", "format", "counter"),
            advanced = true,
        ),
        SettingEntry(
            id = "naming.default",
            title = stringResource(R.string.os_feature_settings_impl_naming_use_default),
            kind = SettingKind.CHOICE,
            keywords = listOf("reset", "default", "template"),
            advanced = true,
        ),
    )

    /** What naming does now, from the same store the editor writes: off, the preset's words, or the person's own template. */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<NamingSettingsViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        val preset = state.preset
        return when {
            !state.enabled -> stringResource(R.string.os_feature_settings_impl_summary_naming_off)
            preset == null -> stringResource(R.string.os_feature_settings_impl_summary_naming_custom)
            else -> stringResource(
                R.string.os_feature_settings_impl_summary_naming_on,
                // Mid-sentence, so "Named by date, issuer" rather than "Named by Date, issuer".
                stringResource(presetLabel(preset)).replaceFirstChar { it.lowercase() },
            )
        }
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<NamingSettingsViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        NamingSettingsContent(
            state = state,
            onAction = viewModel::onAction,
            title = title(),
            modifier = modifier,
            highlightEntryId = highlightEntryId,
        )
    }

    /** The template editor and its tokens (R.13b, W2): expert controls, drawn on the Library room's Advanced page. */
    @Composable
    override fun AdvancedContent(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<NamingSettingsViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()
        NamingTemplateContent(
            state = state,
            onAction = viewModel::onAction,
            modifier = modifier,
            highlightEntryId = highlightEntryId,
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
    highlightEntryId: String? = null,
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
            modifier = Modifier.settingsRowHighlight("naming.enabled", highlightEntryId),
        )
        OsDivider()
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .settingsRowHighlight("naming.preset", highlightEntryId),
        ) {
            Text(
                text = stringResource(R.string.os_feature_settings_impl_naming_presets),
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
        }
    }
}

/**
 * The template editor (R.13b): the field, which shows each token as a labelled chip, the chips that add a token, and the way back to
 * the default. The stored template keeps its braces; the person never sees or types one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NamingTemplateContent(
    state: NamingSettingsState,
    onAction: (NamingSettingsAction) -> Unit,
    modifier: Modifier,
    highlightEntryId: String?,
) {
    val choices = namingTokenChoices()
    val problem = state.problems.firstOrNull()
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .settingsRowHighlight("naming.template", highlightEntryId),
    ) {
        TemplateTokenField(
            value = state.template,
            onValueChange = { onAction(NamingSettingsAction.EditTemplate(it)) },
            label = stringResource(R.string.os_feature_settings_impl_naming_field),
            choices = choices,
            isError = problem != null,
            supportingText = if (problem != null) {
                { Text(stringResource(problemText(problem), *problemArgs(problem))) }
            } else {
                null
            },
        )
        Text(
            text = stringResource(R.string.os_feature_settings_impl_naming_tokens_hint),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 12.dp),
        )
        TemplateTokenChips(
            choices = choices,
            onInsert = { token -> onAction(NamingSettingsAction.EditTemplate(state.template + token)) },
            modifier = Modifier.padding(top = 8.dp),
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_settings_impl_naming_use_default),
            onClick = { onAction(NamingSettingsAction.UseDefault) },
            modifier = Modifier.settingsRowHighlight("naming.default", highlightEntryId),
        )
    }
}

/** The naming tokens as chips, in the order the editor offers them (their labels are the words a person reads). */
@Composable
private fun namingTokenChoices(): List<TemplateTokenChoice> = NamingTemplate.TOKENS.map { name ->
    TemplateTokenChoice(name = name, label = stringResource(tokenLabelRes(name)))
}

@StringRes
private fun tokenLabelRes(name: String): Int = when (name) {
    "date" -> R.string.os_feature_settings_impl_token_date
    "issuer" -> R.string.os_feature_settings_impl_token_issuer
    "title" -> R.string.os_feature_settings_impl_token_title
    "firstline" -> R.string.os_feature_settings_impl_token_first_line
    "type" -> R.string.os_feature_settings_impl_token_type
    else -> R.string.os_feature_settings_impl_token_counter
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
