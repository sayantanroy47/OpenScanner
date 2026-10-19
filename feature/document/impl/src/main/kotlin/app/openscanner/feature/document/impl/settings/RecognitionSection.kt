// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.settings

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.LanguagePack
import app.openscanner.core.security.LanguagePackStatus
import app.openscanner.core.security.PackSideloader
import app.openscanner.core.security.PackState
import app.openscanner.core.security.Script
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.feature.document.impl.R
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
 * (see [RecognitionViewModel]), and a person who would rather not use the network can bring the files themselves and
 * install them from storage, with no connection at all.
 */
class RecognitionSection : SettingsSection {
    override val id: String = "recognition"

    /** After Scanning (100): the board puts it third, after Appearance and Scanning. */
    override val order: Int = 150

    override val searchKeywords: List<String> = listOf(
        "text", "recognition", "ocr", "language", "languages", "script", "cyrillic", "arabic", "read", "download",
        "pack", "offline",
    )

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_document_impl_recognition_title)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = osViewModel<RecognitionViewModel>(key = "recognition")
        val state by viewModel.state.collectAsStateWithLifecycle()
        val context = LocalContext.current
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) viewModel.sideload(offeredFrom(context, uris))
        }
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
        // A folder of packs copied from a computer or a card (M1 1.9-06): every file under it is offered, at any depth.
        val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null) viewModel.sideload(offeredFromTree(context, tree))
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
                )
                if (state.settings.backfill) {
                    OsSwitchRow(
                        title = stringResource(R.string.os_feature_document_impl_backfill_charging_title),
                        subtitle = stringResource(R.string.os_feature_document_impl_backfill_charging_subtitle),
                        checked = state.settings.backfillWhileCharging,
                        onCheckedChange = { viewModel.onAction(RecognitionAction.SetBackfillWhileCharging(it)) },
                    )
                }
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_document_impl_languages_label)) {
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
                    )
                } else {
                    chosen.forEach { tag ->
                        val status = state.packFor(tag)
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

                                // Chosen but not on the device, or no model reads it at all. **Said plainly rather than
                                // shown as ready**: a language the recogniser cannot load produces no text, and a person
                                // who was told it was set would have no way to find out why.
                                else -> stringResource(R.string.os_feature_document_impl_language_missing)
                            },
                        )
                    }
                }
            }

            OsSettingsSectionFrame(title = stringResource(R.string.os_feature_document_impl_packs_title)) {
                Text(
                    text = stringResource(R.string.os_feature_document_impl_packs_intro),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
                state.packs.forEach { status ->
                    PackRow(
                        status = status,
                        onInstall = {
                            askForNotice()
                            viewModel.onAction(RecognitionAction.InstallPack(status.pack.id))
                        },
                        onCancel = { viewModel.onAction(RecognitionAction.CancelPack(status.pack.id)) },
                        onRemove = { viewModel.onAction(RecognitionAction.RemovePack(status.pack.id)) },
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
                // A build with no INTERNET permission (`fossOffline`, M7 7.6) cannot download: packs come from storage only.
                if (app.openscanner.core.security.EgressPermissions.isDeclared) {
                    OsSwitchRow(
                        title = stringResource(R.string.os_feature_document_impl_packs_mobile_title),
                        subtitle = stringResource(R.string.os_feature_document_impl_packs_mobile_subtitle),
                        checked = state.mobileData,
                        onCheckedChange = { viewModel.onAction(RecognitionAction.SetMobileData(it)) },
                    )
                }
                OsListRow(
                    title = stringResource(R.string.os_feature_document_impl_packs_sideload_title),
                    subtitle = stringResource(R.string.os_feature_document_impl_packs_sideload_subtitle),
                    onClick = { picker.launch(arrayOf("*/*")) },
                )
                OsListRow(
                    title = stringResource(R.string.os_feature_document_impl_packs_sideload_folder_title),
                    subtitle = stringResource(R.string.os_feature_document_impl_packs_sideload_folder_subtitle),
                    onClick = { folderPicker.launch(null) },
                )
                state.sideload?.let { report ->
                    Text(
                        text = sideloadSummary(report),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                    OsTextButton(
                        text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_close),
                        onClick = { viewModel.onAction(RecognitionAction.DismissSideloadResult) },
                        modifier = Modifier.padding(horizontal = 12.dp),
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
                pack.languageTags.take(SHOWN_LANGUAGES).joinToString(", "),
            )
        },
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

                !app.openscanner.core.security.EgressPermissions.isDeclared -> Unit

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
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(
                R.string.os_feature_document_impl_pack_confirm,
                Formatter.formatShortFileSize(context, pack.downloadBytes),
                hostOf(pack),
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

/** The host a pack is fetched from first, so what the person agrees to is a name they can recognise. */
private fun hostOf(pack: LanguagePack): String =
    pack.files.firstOrNull()?.urls?.firstOrNull()?.substringAfter("://")?.substringBefore('/').orEmpty()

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
    val name = uri.lastPathSegment.orEmpty()
    if (name.endsWith(".zip", ignoreCase = true)) {
        val entries = runCatching {
            context.contentResolver.openInputStream(uri)?.use { raw ->
                val zip = ZipInputStream(raw)
                generateSequence { zip.nextEntry }.filter { !it.isDirectory }.map { it.name }.toList()
            }
        }.getOrNull().orEmpty()
        entries.map { entry ->
            PackSideloader.Offered(entry) {
                val stream = ZipInputStream(context.contentResolver.openInputStream(uri)!!)
                while (stream.nextEntry?.name != entry) Unit
                stream
            }
        }
    } else {
        listOf(PackSideloader.Offered(name) { context.contentResolver.openInputStream(uri)!! })
    }
}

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
