// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.settings

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.datastore.recognition.RecognitionSettings
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.EgressPermissions
import app.openscanner.core.security.LanguagePack
import app.openscanner.core.security.LanguagePackStatus
import app.openscanner.core.security.PackSideloader
import app.openscanner.core.security.PackState
import app.openscanner.core.security.Script
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.rememberPendingDelete
import app.openscanner.core.ui.settingsRowHighlight
import app.openscanner.feature.document.impl.R
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Settings → Text recognition, and the Languages inside it (M1 tasks 1.2-07, 1.9-07; FR-OCR-001, FR-OCR-005).
 *
 * Contributed by `feature:document:impl`, which owns the recognised-text panel these settings govern.
 *
 * ## The board's "From your phone: English" is a real state, not a placeholder
 *
 * [RecognitionSettings] stores "follow the phone" as an *empty* list, which is why it is an empty list rather than a
 * pre-filled one: a pre-filled `["en"]` would freeze the phone's language at the moment the section was first opened. So
 * the section renders the device's own language when the list is empty, and says that is what it is doing.
 *
 * ## The packs
 *
 * Latin is part of the app. Every other script is a download, listed with what it costs and where it stands - not
 * installed, downloading, ready - and installed, cancelled or removed from here. A download is explained before it starts
 * (see [RecognitionViewModel]). Whether a download may use mobile data is a row here that leads to the Network page (R.13b);
 * installing from files, which needs no connection at all, is an expert row on the Advanced page.
 *
 * [onOpenNetwork] opens the Network page, where the mobile data consent is set.
 */
class RecognitionSection(
    /** Opens the Network page, where the mobile data consent for language packs is set. */
    private val onOpenNetwork: () -> Unit = {},
) : SettingsSection {
    override val id: String = "recognition"

    /** After Scanning (100): the board puts it third, after Appearance and Scanning. */
    override val order: Int = 150

    override val searchKeywords: List<String> = listOf(
        "text", "recognition", "ocr", "language", "languages", "script", "cyrillic", "arabic", "read", "download",
        "pack", "offline",
    )

    /** The Scanning and text room (R.13): text recognition, and the languages it reads. */
    override val group: SettingsGroup = SettingsGroup.SCANNING

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_document_impl_recognition_title)

    @Composable
    override fun entries(): List<SettingEntry> = listOf(
        SettingEntry(
            id = "recognition.enabled",
            title = stringResource(R.string.os_feature_document_impl_recognition_enabled_title),
            keywords = listOf("ocr", "text", "searchable", "read", "recognition"),
        ),
        SettingEntry(
            id = "recognition.backfill",
            title = stringResource(R.string.os_feature_document_impl_backfill_title),
            keywords = listOf("older", "background", "pages", "read"),
        ),
        SettingEntry(
            id = "recognition.backfill_charging",
            title = stringResource(R.string.os_feature_document_impl_backfill_charging_title),
            keywords = listOf("charging", "battery", "older", "pages"),
        ),
        SettingEntry(
            id = "recognition.languages",
            title = stringResource(R.string.os_feature_document_impl_languages_label),
            kind = SettingKind.CHOICE,
            keywords = listOf("language", "languages", "script", "hindi", "arabic", "cyrillic", "english"),
        ),
        SettingEntry(
            id = "recognition.packs",
            title = stringResource(R.string.os_feature_document_impl_packs_title),
            kind = SettingKind.LINK,
            keywords = listOf("language pack", "download", "remove", "model", "ocr", "script"),
        ),
        SettingEntry(
            id = "document.network",
            title = stringResource(R.string.os_feature_document_impl_network_row),
            kind = SettingKind.LINK,
            keywords = listOf("mobile data", "cellular", "network", "wifi", "wi-fi", "download"),
        ),
        SettingEntry(
            id = "document.install_files",
            title = stringResource(R.string.os_feature_document_impl_packs_sideload_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("offline", "no connection", "file", "install"),
            advanced = true,
        ),
        SettingEntry(
            id = "document.install_folder",
            title = stringResource(R.string.os_feature_document_impl_packs_sideload_folder_title),
            kind = SettingKind.CHOICE,
            keywords = listOf("offline", "no connection", "folder", "install", "copied"),
            advanced = true,
        ),
    )

    /** Whether text recognition runs at all, read from the same store the switch writes. */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<RecognitionViewModel>(key = "recognition")
        val state by viewModel.state.collectAsStateWithLifecycle()
        return stringResource(
            if (state.settings.enabled) {
                R.string.os_feature_document_impl_summary_recognition_on
            } else {
                R.string.os_feature_document_impl_summary_recognition_off
            },
        )
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<RecognitionViewModel>(key = "recognition")
        val state by viewModel.state.collectAsStateWithLifecycle()
        // A removed pack goes when the undo window closes (Y1, D4); Undo keeps it. It is not put in Trash: downloading it again
        // is how a person gets one back, from this same list.
        val removal = rememberPendingDelete()
        val removalScope = rememberCoroutineScope()
        val removedMessage = stringResource(R.string.os_feature_document_impl_pack_removed)
        val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
        val context = LocalContext.current
        // A download shows its progress in the shade (1.9-05); the permission for that is asked when one starts, and a no only
        // means the download runs without the notice.
        val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        fun askForNotice() {
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
            val permission = android.Manifest.permission.POST_NOTIFICATIONS
            val granted =
                context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!granted) notifications.launch(permission)
        }

        // A search result or a "Languages" action opens this page on the reading languages (DT5-A4-01). The card is brought into view
        // after two frames, once it has been laid out: a request made before that finds nothing to scroll to, and the card stayed below
        // the fold.
        val languagesRequester = remember { BringIntoViewRequester() }
        LaunchedEffect(highlightEntryId) {
            if (highlightEntryId == LANGUAGES_HIGHLIGHT) {
                withFrameNanos { }
                withFrameNanos { }
                languagesRequester.bringIntoView()
            }
        }

        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(
                title = stringResource(R.string.os_feature_document_impl_recognition_title),
                art = PaperCutArt.TEXT,
            ) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_document_impl_recognition_enabled_title),
                    subtitle = stringResource(R.string.os_feature_document_impl_recognition_enabled_subtitle),
                    checked = state.settings.enabled,
                    onCheckedChange = { viewModel.onAction(RecognitionAction.SetEnabled(it)) },
                    modifier = Modifier.settingsRowHighlight("recognition.enabled", highlightEntryId),
                )
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_document_impl_backfill_title),
                    subtitle = if (state.backfill.running && state.backfill.total > 0) {
                        stringResource(
                            R.string.os_feature_document_impl_backfill_progress,
                            state.backfill.done,
                            state.backfill.total,
                        )
                    } else {
                        stringResource(R.string.os_feature_document_impl_backfill_subtitle)
                    },
                    checked = state.settings.backfill,
                    onCheckedChange = { viewModel.onAction(RecognitionAction.SetBackfill(it)) },
                    modifier = Modifier.settingsRowHighlight("recognition.backfill", highlightEntryId),
                )
                if (state.settings.backfill) {
                    OsSwitchRow(
                        title = stringResource(R.string.os_feature_document_impl_backfill_charging_title),
                        subtitle = stringResource(R.string.os_feature_document_impl_backfill_charging_subtitle),
                        checked = state.settings.backfillWhileCharging,
                        onCheckedChange = { viewModel.onAction(RecognitionAction.SetBackfillWhileCharging(it)) },
                        modifier = Modifier.settingsRowHighlight("recognition.backfill_charging", highlightEntryId),
                    )
                }
            }

            OsSettingsSectionFrame(
                title = stringResource(R.string.os_feature_document_impl_languages_label),
                modifier = Modifier.bringIntoViewRequester(languagesRequester),
            ) {
                val chosen = state.activeTags
                if (chosen.isEmpty()) {
                    // Following the device, said out loud - including *which* language it resolved to, because "your
                    // phone's language" is not something a person can check without leaving the app.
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
                        modifier = Modifier.settingsRowHighlight("recognition.languages", highlightEntryId),
                    )
                } else {
                    chosen.forEach { tag ->
                        val status = state.packFor(tag)
                        OsListRow(
                            title = languageNameOf(tag),
                            trailing = {
                                OsTextButton(
                                    text = stringResource(R.string.os_feature_document_impl_language_remove),
                                    onClick = { viewModel.onAction(RecognitionAction.RemoveLanguage(tag)) },
                                )
                            },
                            subtitle = when (status?.state) {
                                PackState.INSTALLED -> scriptLabel(status.pack.script)

                                PackState.DOWNLOADING -> stringResource(
                                    R.string.os_feature_document_impl_language_downloading,
                                )

                                PackState.FAILED -> stringResource(R.string.os_feature_document_impl_language_failed)

                                PackState.UNSUPPORTED -> stringResource(
                                    R.string.os_feature_document_impl_language_unsupported,
                                )

                                // Chosen but not on the device, or no model reads it at all. **Said plainly rather than
                                // shown as ready**: a language the recogniser cannot load produces no text, and a person
                                // who was told it was set would have no way to find out why.
                                else -> stringResource(R.string.os_feature_document_impl_language_missing)
                            },
                            modifier = Modifier.settingsRowHighlight("recognition.languages", highlightEntryId),
                        )
                    }
                }
                LanguageChooser(
                    chosen = chosen,
                    packs = state.packs,
                    onAdd = { viewModel.onAction(RecognitionAction.AddLanguage(it)) },
                )
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_document_impl_packs_title)) {
                Text(
                    text = stringResource(R.string.os_feature_document_impl_packs_intro),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
                state.packs.forEach { status ->
                    PackRow(
                        status = status,
                        highlightEntryId = highlightEntryId,
                        onInstall = {
                            askForNotice()
                            viewModel.onAction(RecognitionAction.InstallPack(status.pack.id))
                        },
                        onCancel = { viewModel.onAction(RecognitionAction.CancelPack(status.pack.id)) },
                        onRemove = {
                            val id = status.pack.id
                            removalScope.launch {
                                viewModel.holdRemove(id)
                                removal.offer(
                                    message = removedMessage,
                                    undoLabel = undoLabel,
                                    onCommit = { viewModel.commitRemove(id) },
                                    onUndo = { viewModel.undoRemove(id) },
                                )
                            }
                        },
                    )
                    state.confirming?.takeIf { it.id == status.pack.id }?.let { pack ->
                        Confirm(
                            pack = pack,
                            onYes = { viewModel.onAction(RecognitionAction.ConfirmInstall) },
                            onNo = { viewModel.onAction(RecognitionAction.CancelConfirm) },
                        )
                    }
                    OsDivider()
                }
                // A build with no INTERNET permission (`fossOffline`, M7 7.6) cannot download: packs come from storage only, and
                // the row that would choose mobile data is not offered.
                if (EgressPermissions.isDeclared) {
                    OsListRow(
                        title = stringResource(R.string.os_feature_document_impl_network_row),
                        subtitle = stringResource(
                            if (state.mobileData) {
                                R.string.os_feature_document_impl_network_row_on
                            } else {
                                R.string.os_feature_document_impl_network_row_off
                            },
                        ),
                        onClick = onOpenNetwork,
                        modifier = Modifier.settingsRowHighlight("document.network", highlightEntryId),
                    )
                }
            }
        }
    }

    /** The install rows (M1 1.9-06): the packs a person brings from files or a folder, which needs no connection. */
    @Composable
    override fun AdvancedContent(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<RecognitionViewModel>(key = "recognition")
        val state by viewModel.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        // Reading a ZIP's entries, or listing a folder through a cloud provider, can take a while: the view model does the
        // reading and the install on the IO dispatcher, so the screen does not freeze on the pick.
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) viewModel.sideload { offeredFrom(context, uris) }
        }
        // A folder of packs copied from a computer or a card (M1 1.9-06): every file under it is offered, at any depth.
        val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null) viewModel.sideload { offeredFromTree(context, tree) }
        }

        Column(modifier.fillMaxWidth()) {
            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_document_impl_packs_title)) {
                OsListRow(
                    title = stringResource(R.string.os_feature_document_impl_packs_sideload_title),
                    subtitle = stringResource(R.string.os_feature_document_impl_packs_sideload_subtitle),
                    onClick = { picker.launch(arrayOf("*/*")) },
                    modifier = Modifier.settingsRowHighlight("document.install_files", highlightEntryId),
                )
                OsListRow(
                    title = stringResource(R.string.os_feature_document_impl_packs_sideload_folder_title),
                    subtitle = stringResource(R.string.os_feature_document_impl_packs_sideload_folder_subtitle),
                    onClick = { folderPicker.launch(null) },
                    modifier = Modifier.settingsRowHighlight("document.install_folder", highlightEntryId),
                )
                if (state.consentNotSaved) {
                    Text(
                        text = stringResource(R.string.os_feature_document_impl_consent_not_saved),
                        color = OsTheme.colors.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
                state.sideload?.let { report ->
                    Text(
                        text = sideloadSummary(report),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                    OsTextButton(
                        text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                        onClick = { viewModel.onAction(RecognitionAction.DismissSideloadResult) },
                    )
                }
            }
        }
    }
}

/** One pack: what it reads, what it costs, where it stands, and the one thing that can be done with it. */
@Composable
private fun PackRow(
    status: LanguagePackStatus,
    /** The row a search result named, when it is a language pack row (R.13b). */
    highlightEntryId: String?,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val pack = status.pack
    OsListRow(
        title = scriptLabel(pack.script),
        subtitle = when {
            pack.bundled -> stringResource(R.string.os_feature_document_impl_pack_included)

            status.state == PackState.DOWNLOADING -> stringResource(
                R.string.os_feature_document_impl_pack_downloading,
                (status.progress * PERCENT).toInt(),
            )

            status.state == PackState.FAILED -> stringResource(R.string.os_feature_document_impl_pack_failed)

            else -> stringResource(
                R.string.os_feature_document_impl_pack_size,
                Formatter.formatShortFileSize(context, pack.downloadBytes),
                // The languages by name ("Russian, Ukrainian"), not by code ("ru, uk").
                pack.languageTags.take(SHOWN_LANGUAGES).joinToString(", ") { tag ->
                    java.util.Locale.forLanguageTag(tag).getDisplayLanguage(java.util.Locale.getDefault()).ifBlank { tag }
                },
            )
        },
        modifier = Modifier.settingsRowHighlight("recognition.packs", highlightEntryId),
        trailing = {
            when {
                pack.bundled -> Unit

                status.state == PackState.DOWNLOADING -> OsTextButton(
                    text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                    onClick = onCancel,
                )

                status.state == PackState.INSTALLED || status.state == PackState.UNSUPPORTED -> OsTextButton(
                    text = stringResource(R.string.os_feature_document_impl_pack_remove),
                    onClick = onRemove,
                    color = OsTheme.colors.error,
                )

                !EgressPermissions.isDeclared -> Unit

                else -> OsTextButton(
                    text = stringResource(
                        if (status.state == PackState.FAILED) {
                            R.string.os_feature_document_impl_pack_retry
                        } else {
                            R.string.os_feature_document_impl_pack_install
                        },
                    ),
                    onClick = onInstall,
                )
            }
        },
    )
}

/** What is about to happen, said before it does: the size, where from, and that this is the one thing sent. */
@Composable
private fun Confirm(pack: LanguagePack, onYes: () -> Unit, onNo: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            text = stringResource(
                R.string.os_feature_document_impl_pack_confirm,
                Formatter.formatShortFileSize(context, pack.downloadBytes),
                hostsOf(pack),
            ),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OsTextButton(text = stringResource(R.string.os_feature_document_impl_pack_confirm_yes), onClick = onYes)
            OsTextButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
                onClick = onNo,
                color = OsTheme.colors.inkMuted,
            )
        }
    }
}

/**
 * Every host a pack is fetched from, in the order the pack names them, so what the person agrees to is every name they
 * could recognise. A pack with a mirror or a second file names the mirror too; a first-host-only line would say less
 * than the download will reach.
 */
private fun hostsOf(pack: LanguagePack): String = pack.files
    .flatMap { file -> file.urls }
    .map { url -> url.substringAfter("://").substringBefore('/') }
    .distinct()
    .joinToString(", ")

/** The language a tag names, in the phone's language, as the platform spells it; the tag itself when no name is known. */
private fun languageNameOf(tag: String): String = Locale.forLanguageTag(tag).displayLanguage.ifEmpty { tag }

/**
 * The choice of languages (1.9-07): a row to add one, which opens the languages the packs read, and a note where the bound
 * ([RecognitionSettings.MAX_LANGUAGES]) stops a fourth. Adding is the only way in; a language is taken out from its own row.
 */
@Composable
private fun LanguageChooser(
    chosen: List<String>,
    packs: List<LanguagePackStatus>,
    onAdd: (String) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    if (chosen.size >= RecognitionSettings.MAX_LANGUAGES) {
        Text(
            text = pluralStringResource(
                R.plurals.os_feature_document_impl_languages_full,
                RecognitionSettings.MAX_LANGUAGES,
                RecognitionSettings.MAX_LANGUAGES,
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 6.dp),
        )
        return
    }
    if (!choosing) {
        OsListRow(
            title = stringResource(R.string.os_feature_document_impl_languages_add),
            onClick = { choosing = true },
        )
        return
    }
    val candidates = packs.flatMap { it.pack.languageTags }.distinct().filter { it !in chosen }.sortedBy { languageNameOf(it) }
    if (candidates.isEmpty()) {
        Text(
            text = stringResource(R.string.os_feature_document_impl_languages_none_left),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
    candidates.forEach { tag ->
        OsListRow(
            title = languageNameOf(tag),
            onClick = {
                onAdd(tag)
                choosing = false
            },
        )
    }
    OsTextButton(
        text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_cancel),
        onClick = { choosing = false },
        color = OsTheme.colors.inkMuted,
    )
}

@Composable
private fun sideloadSummary(report: SideloadReport): String = when {
    report.installed.isNotEmpty() -> pluralStringResource(
        R.plurals.os_feature_document_impl_sideload_installed,
        report.installed.size,
        report.installed.size,
    )

    report.incomplete.isNotEmpty() -> stringResource(R.string.os_feature_document_impl_sideload_incomplete)

    else -> stringResource(R.string.os_feature_document_impl_sideload_nothing)
}

/**
 * The files the person picked, as the sideloader wants them: loose files as they are, and a ZIP as the files inside it.
 *
 * A ZIP entry cannot be reopened on its own, so each is opened by reading the archive again up to that entry; a pack is two
 * files, so the cost is small and nothing is held in memory.
 */
private fun offeredFrom(context: Context, uris: List<Uri>): List<PackSideloader.Offered> = uris.flatMap { uri ->
    val name = nameOf(context, uri)
    if (name.endsWith(".zip", ignoreCase = true) || context.contentResolver.getType(uri) == ZIP_MIME) {
        val entries = runCatching {
            context.contentResolver.openInputStream(uri)?.use { raw ->
                val zip = ZipInputStream(raw)
                generateSequence { zip.nextEntry }.filter { !it.isDirectory }.map { it.name }.toList()
            }
        }.getOrNull().orEmpty()
        entries.map { entry -> PackSideloader.Offered(entry) { zipEntryStream(context, uri, entry) } }
    } else {
        listOf(PackSideloader.Offered(name) { openOrFail(context, uri) })
    }
}

/**
 * The stream of one ZIP entry, read up to where it is. An entry that is no longer in the archive (it changed since it was
 * listed) fails the open: the sideloader counts the file as not opened, rather than the read going on for ever at the end.
 */
private fun zipEntryStream(context: Context, uri: Uri, name: String): InputStream {
    val stream = ZipInputStream(openOrFail(context, uri))
    var entry = stream.nextEntry
    while (entry != null && entry.name != name) entry = stream.nextEntry
    if (entry == null) {
        stream.close()
        throw IOException("The archive has no entry $name")
    }
    return stream
}

/** The file's stream; a provider that gives none fails the open, the same way a file that cannot be read does. */
private fun openOrFail(context: Context, uri: Uri): InputStream =
    context.contentResolver.openInputStream(uri) ?: throw IOException("The provider gave no stream for the file")

/**
 * The name the provider gives the file, which is what its type is judged by. The path of a document URI is often an
 * opaque id with no extension, so the provider's name is asked for first, and the path is only the fallback.
 */
private fun nameOf(context: Context, uri: Uri): String {
    val named = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
    return named ?: uri.lastPathSegment.orEmpty()
}

/** The type a ZIP file is given by the platform, so a ZIP that was renamed is still read as one. */
private const val ZIP_MIME = "application/zip"

/**
 * Every file under the folder the person picked, at any depth, by its name; a ZIP inside it is opened like a picked one. The walk
 * goes through the document provider, so it needs no storage permission and no persisted grant: it happens while the pick is fresh.
 */
private fun offeredFromTree(context: Context, tree: Uri): List<PackSideloader.Offered> {
    val resolver = context.contentResolver
    val files = ArrayList<Uri>()
    val pending = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree)))
    val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE)
    while (pending.isNotEmpty() && files.size < MAX_FOLDER_FILES) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, pending.removeFirst())
        runCatching {
            resolver.query(children, columns, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    if (cursor.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        pending.addLast(id)
                    } else {
                        files += DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    }
                }
            }
        }
    }
    return offeredFrom(context, files)
}

/** Enough for every pack this build knows several times over; a folder with more is not a folder of packs. */
private const val MAX_FOLDER_FILES = 500

/**
 * The device's OCR language, named by the platform rather than hard-coded.
 *
 * `Locale.getDefault().displayLanguage` is resolved by Android in the person's own locale, so a German phone says
 * "Englisch" and the app carries no language-name table.
 */
@Composable
private fun deviceLanguageLabel(): String {
    val locale = LocalConfiguration.current.locales[0]
    return locale.displayLanguage
}

/** The script's name. */
@Composable
private fun scriptLabel(script: Script): String = stringResource(
    when (script) {
        Script.LATIN -> R.string.os_feature_document_impl_script_latin
        Script.CYRILLIC -> R.string.os_feature_document_impl_script_cyrillic
        Script.GREEK -> R.string.os_feature_document_impl_script_greek
        Script.ARABIC -> R.string.os_feature_document_impl_script_arabic
        Script.DEVANAGARI -> R.string.os_feature_document_impl_script_devanagari
        Script.TAMIL -> R.string.os_feature_document_impl_script_tamil
        Script.TELUGU -> R.string.os_feature_document_impl_script_telugu
        Script.THAI -> R.string.os_feature_document_impl_script_thai
        Script.KOREAN -> R.string.os_feature_document_impl_script_korean
        Script.CJK -> R.string.os_feature_document_impl_script_cjk
    },
)

private const val PERCENT = 100
private const val SHOWN_LANGUAGES = 4

/** The entry id of the reading languages row, which a link into this page names to bring the Languages card into view. */
private const val LANGUAGES_HIGHLIGHT = "recognition.languages"
