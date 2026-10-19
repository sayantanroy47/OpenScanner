// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel

/**
 * Back up now, and Restore (FR-SND-013): one screen, two flows.
 *
 * Backing up: a passphrase typed twice, then the system's save dialog for `OpenScanner-YYYY-MM-DD.osbackup`, then progress and
 * the result. Restoring: the system's file picker, the passphrase, then decrypting and checking every file (with progress), then
 * what the backup holds, a warning that it replaces this library, and a confirmation that restarts the app into it.
 */
@Composable
fun BackupScreen(
    restore: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<BackupViewModel>(key = if (restore) "backup-restore" else "backup-now")
    val stage by viewModel.stage.collectAsStateWithLifecycle()
    LaunchedEffect(restore) { if (restore) viewModel.startRestore() }

    OsScreen(
        title = stringResource(if (restore) R.string.os_feature_backup_impl_restore_title else R.string.os_feature_backup_impl_backup_title),
        subtitle = stringResource(if (restore) R.string.os_feature_backup_impl_restore_screen_subtitle else R.string.os_feature_backup_impl_backup_subtitle),
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = OsIcons.Back,
                contentDescription = stringResource(R.string.os_feature_backup_impl_back),
                onClick = onBack,
            )
        },
    ) { contentModifier ->
        Column(
            contentModifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp),
        ) {
            when (val current = stage) {
                // The restore screen's first frame, before startRestore has run, is already the restore form.
                BackupStage.Ready -> if (restore) {
                    RestoreForm(chosen = false, onChoose = viewModel::chooseFile, onOpen = viewModel::open)
                } else {
                    BackUpForm(onSave = viewModel::backUp)
                }
                is BackupStage.Choose -> RestoreForm(
                    chosen = current.file != null,
                    onChoose = viewModel::chooseFile,
                    onOpen = viewModel::open,
                )

                is BackupStage.Working -> Working(current)
                is BackupStage.Saved -> Saved(current, onDone = onBack)
                is BackupStage.Preview -> Preview(
                    manifest = current.manifest,
                    onConfirm = viewModel::confirmRestore,
                    onCancel = { viewModel.reset(restoring = true) },
                )

                BackupStage.Restarting -> Line(stringResource(R.string.os_feature_backup_impl_restore_restarting))
                is BackupStage.Failed -> Failed(current, onRetry = { viewModel.reset(current.restoring) })
            }
        }
    }
}

@Composable
private fun BackUpForm(onSave: (android.net.Uri, String) -> Unit) {
    var passphrase by remember { mutableStateOf<String?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(SafBackupFolder.MIME)) { uri ->
        val chosen = passphrase
        if (uri != null && chosen != null) onSave(uri, chosen)
    }
    Paragraph(stringResource(R.string.os_feature_backup_impl_backup_intro))
    Spacer(Modifier.height(16.dp))
    NewPassphrase(onValid = { passphrase = it })
    Spacer(Modifier.height(8.dp))
    Paragraph(stringResource(R.string.os_feature_backup_impl_backup_keep_passphrase))
    Spacer(Modifier.height(20.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_backup_impl_backup_choose),
        enabled = passphrase != null,
        onClick = { saver.launch(BackupRetention.fileName(System.currentTimeMillis())) },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun RestoreForm(
    chosen: Boolean,
    onChoose: (android.net.Uri) -> Unit,
    onOpen: (String) -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    // Any type: a provider may not know `.osbackup`, and reports it as a plain binary or as nothing at all.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) onChoose(uri) }
    Paragraph(stringResource(R.string.os_feature_backup_impl_restore_intro))
    Spacer(Modifier.height(16.dp))
    OsSecondaryButton(
        text = stringResource(if (chosen) R.string.os_feature_backup_impl_restore_chosen else R.string.os_feature_backup_impl_restore_choose),
        onClick = { picker.launch(arrayOf("*/*")) },
        modifier = Modifier.fillMaxWidth(),
    )
    if (chosen) {
        Spacer(Modifier.height(16.dp))
        PassphraseField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = stringResource(R.string.os_feature_backup_impl_passphrase_field),
        )
        Spacer(Modifier.height(20.dp))
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_backup_impl_restore_open),
            enabled = passphrase.isNotEmpty(),
            onClick = { onOpen(passphrase) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Working(stage: BackupStage.Working) {
    val percent = stage.percent
    val text = if (percent == null) {
        stringResource(
            if (stage.restoring) R.string.os_feature_backup_impl_restore_working_start else R.string.os_feature_backup_impl_backup_working_start,
        )
    } else {
        stringResource(
            if (stage.restoring) R.string.os_feature_backup_impl_restore_working else R.string.os_feature_backup_impl_backup_working,
            percent,
        )
    }
    Line(text)
    Spacer(Modifier.height(12.dp))
    if (percent == null) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    } else {
        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Saved(stage: BackupStage.Saved, onDone: () -> Unit) {
    val context = LocalContext.current
    Line(stringResource(R.string.os_feature_backup_impl_backup_done))
    Paragraph(
        stringResource(
            R.string.os_feature_backup_impl_backup_done_detail,
            documentsText(stage.documents),
            Formatter.formatShortFileSize(context, stage.bytes),
        ),
    )
    Spacer(Modifier.height(20.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_backup_impl_done),
        onClick = onDone,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Preview(manifest: BackupManifest, onConfirm: () -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    var confirming by remember { mutableStateOf(false) }
    Line(stringResource(R.string.os_feature_backup_impl_preview_title))
    Paragraph(
        stringResource(
            R.string.os_feature_backup_impl_preview_counts,
            documentsText(manifest.documents),
            pluralStringResource(R.plurals.os_feature_backup_impl_pages, manifest.pages.toQuantity(), manifest.pages),
        ),
    )
    Paragraph(
        stringResource(
            R.string.os_feature_backup_impl_preview_made,
            DateUtils.formatDateTime(context, manifest.createdAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME),
            manifest.appVersionName,
        ),
    )
    Spacer(Modifier.height(16.dp))
    Text(
        text = stringResource(R.string.os_feature_backup_impl_preview_warning),
        style = MaterialTheme.typography.bodyMedium,
        color = OsTheme.colors.error,
    )
    Spacer(Modifier.height(8.dp))
    Paragraph(stringResource(R.string.os_feature_backup_impl_preview_secrets))
    Spacer(Modifier.height(20.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_backup_impl_preview_confirm),
        onClick = { confirming = true },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    OsSecondaryButton(
        text = stringResource(R.string.os_feature_backup_impl_cancel),
        onClick = onCancel,
        modifier = Modifier.fillMaxWidth(),
    )

    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.os_feature_backup_impl_confirm_title)) },
            text = { Text(stringResource(R.string.os_feature_backup_impl_confirm_text)) },
            confirmButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_backup_impl_preview_confirm),
                    color = OsTheme.colors.error,
                    onClick = {
                        confirming = false
                        onConfirm()
                    },
                )
            },
            dismissButton = {
                OsTextButton(text = stringResource(R.string.os_feature_backup_impl_cancel), onClick = { confirming = false })
            },
        )
    }
}

@Composable
private fun Failed(stage: BackupStage.Failed, onRetry: () -> Unit) {
    Line(
        stringResource(if (stage.restoring) R.string.os_feature_backup_impl_restore_failed else R.string.os_feature_backup_impl_backup_failed),
    )
    Text(
        text = stringResource(BackupWords.error(stage.error)),
        style = MaterialTheme.typography.bodyMedium,
        color = OsTheme.colors.error,
        modifier = Modifier.padding(top = 4.dp),
    )
    Spacer(Modifier.height(20.dp))
    OsPrimaryButton(
        text = stringResource(R.string.os_feature_backup_impl_try_again),
        onClick = onRetry,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun documentsText(documents: Long): String =
    pluralStringResource(R.plurals.os_feature_backup_impl_documents, documents.toQuantity(), documents)

/** A plural's quantity: the count itself, capped, because a quantity is an `Int`. */
private fun Long.toQuantity(): Int = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

@Composable
private fun Line(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = OsTheme.colors.ink,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun Paragraph(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = OsTheme.colors.inkMuted,
        modifier = Modifier.padding(top = 4.dp),
    )
}
