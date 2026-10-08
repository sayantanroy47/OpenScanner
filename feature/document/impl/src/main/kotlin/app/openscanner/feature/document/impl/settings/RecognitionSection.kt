// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.PackState
import app.openscanner.core.security.Script
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.document.impl.R

/**
 * Settings → Text recognition (M1 task 1.2-07, FR-OCR-001, FR-OCR-005).
 *
 * Contributed by `feature:document:impl`, which owns the recognised-text panel these settings govern.
 *
 * ## The board's "From your phone: English" is a real state, not a placeholder
 *
 * The board's row reads *"From your phone: English"* with a count of 1, and that is the app **following the
 * device locale** rather than having chosen English. [RecognitionSettings] stores that as an *empty* list, which
 * is why it is an empty list rather than a pre-filled one: a pre-filled `["en"]` would freeze the phone's
 * language at the moment the section was first opened, and a user who later switched their phone to German
 * would keep recognising English with no indication why.
 *
 * So the section renders the device's own language when the list is empty, and says that is what it is doing.
 *
 * ## What this does not draw
 *
 * **"Add a language" is not wired yet.** The board's button opens a sheet of scripts (Cyrillic, Greek, Arabic,
 * Devanagari, Chinese, Japanese, Korean) and installing one is a *download* through the egress ledger
 * (FR-OCR-005, ARD 14) — a flow with consent, checksums, progress and failure, which is `LanguagePackManager`
 * and 1.8's work rather than a settings row. What is here is the row that **reports** the state honestly: each
 * installed pack is listed with its script, and a chosen-but-missing language says "not installed" rather than
 * pretending. The install flow arrives with the recogniser that needs it.
 */
class RecognitionSection : SettingsSection {
    override val id: String = "recognition"

    /** After Scanning (100): the board puts it third, after Appearance and Scanning. */
    override val order: Int = 150

    override val searchKeywords: List<String> = listOf(
        "text", "recognition", "ocr", "language", "languages", "script", "cyrillic", "arabic", "read",
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_document_impl_recognition_title)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = osViewModel<RecognitionViewModel>(key = "recognition")
        val state by viewModel.state.collectAsStateWithLifecycle()

        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_document_impl_recognition_title)) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_document_impl_recognition_enabled_title),
                    subtitle = stringResource(R.string.os_feature_document_impl_recognition_enabled_subtitle),
                    checked = state.settings.enabled,
                    onCheckedChange = { viewModel.onAction(RecognitionAction.SetEnabled(it)) },
                )
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_document_impl_languages_label)) {
                val chosen = state.activeTags
                if (chosen.isEmpty()) {
                    // Following the device, said out loud — including *which* language it resolved to, because
                    // "your phone's language" is not something a user can check without leaving the app.
                    OsListRow(
                        title = stringResource(R.string.os_feature_document_impl_languages_from_phone),
                        subtitle = deviceLanguageLabel(),
                        trailing = {
                            Text(
                                text = "1",
                                color = OsTheme.colors.inkFaint,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                    )
                } else {
                    chosen.forEach { tag ->
                        val status = state.packs.firstOrNull { it.pack.languageTag == tag }
                        OsListRow(
                            title = tag,
                            subtitle = when (status?.state) {
                                PackState.INSTALLED -> scriptLabel(status.pack.script)

                                PackState.DOWNLOADING -> stringResource(
                                    R.string.os_feature_document_impl_language_downloading,
                                )

                                PackState.FAILED -> stringResource(R.string.os_feature_document_impl_language_failed)

                                PackState.UNSUPPORTED -> stringResource(
                                    R.string.os_feature_document_impl_language_unsupported,
                                )

                                // Chosen but not on the device. **Said plainly rather than shown as ready**:
                                // a language the recogniser cannot load produces no text, and a user who was
                                // told it was set would have no way to find out why.
                                else -> stringResource(R.string.os_feature_document_impl_language_missing)
                            },
                        )
                    }
                }
                OsDivider()
                OsListRow(
                    title = stringResource(R.string.os_feature_document_impl_add_language),
                    subtitle = stringResource(R.string.os_feature_document_impl_add_language_subtitle),
                    onClick = null,
                )
            }
        }
    }
}

/**
 * The device's OCR language, named by the platform rather than hard-coded.
 *
 * `Locale.getDefault().displayLanguage` is resolved by Android in the user's own locale, so a German phone
 * says "Englisch" and the app carries no language-name table. That is the reason
 * [app.openscanner.core.security.LanguagePack] stores a `displayNameKey` instead of a display name.
 */
@Composable
private fun deviceLanguageLabel(): String {
    val locale = LocalConfiguration.current.locales[0]
    return locale.displayLanguage
}

/** The script's name, for a pack that is installed. */
@Composable
private fun scriptLabel(script: Script): String = when (script) {
    Script.LATIN -> stringResource(R.string.os_feature_document_impl_script_latin)
    Script.CYRILLIC -> stringResource(R.string.os_feature_document_impl_script_cyrillic)
    Script.GREEK -> stringResource(R.string.os_feature_document_impl_script_greek)
    Script.ARABIC -> stringResource(R.string.os_feature_document_impl_script_arabic)
    Script.HEBREW -> stringResource(R.string.os_feature_document_impl_script_hebrew)
    Script.DEVANAGARI -> stringResource(R.string.os_feature_document_impl_script_devanagari)
    Script.CJK_SIMPLIFIED -> stringResource(R.string.os_feature_document_impl_script_cjk_simplified)
    Script.CJK_TRADITIONAL -> stringResource(R.string.os_feature_document_impl_script_cjk_traditional)
    Script.JAPANESE -> stringResource(R.string.os_feature_document_impl_script_japanese)
    Script.KOREAN -> stringResource(R.string.os_feature_document_impl_script_korean)
    Script.THAI -> stringResource(R.string.os_feature_document_impl_script_thai)
}
