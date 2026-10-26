// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.component.PaperSurface
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.KeystoreSecretVault
import app.openscanner.core.security.SecretVault
import app.openscanner.core.ui.OsScreen

/**
 * Where the person picks the vault folder and names the vault (FR-SND-015).
 *
 * The folder is taken with the system's folder picker and its grant is persisted, so the notes can be written after this screen is
 * gone. Nothing here touches the network: an Obsidian vault is a folder on the phone.
 */
class ObsidianSetupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val vault = KeystoreSecretVault(applicationContext)
        setContent {
            OpenScannerTheme {
                // The paper the app's own screens stand on: this activity is outside the shell that draws it, and the window
                // behind it is the dark launch colour.
                PaperSurface {
                    ObsidianSetupScreen(vault = vault, onDone = { finish() })
                }
            }
        }
    }
}

@Composable
internal fun ObsidianSetupScreen(vault: SecretVault, onDone: () -> Unit) {
    val context = LocalContext.current
    // The vault as it is saved. A folder picked here is only the choice until Save: backing out keeps the saved vault.
    val saved = remember { vault.read(ObsidianVaultNames.FOLDER_URI) }
    var folder by rememberSaveable { mutableStateOf(saved) }
    var name by rememberSaveable { mutableStateOf(vault.read(ObsidianVaultNames.VAULT_NAME).orEmpty()) }
    var kept by remember { mutableStateOf(false) }
    val installed = remember { ObsidianOpen.installed(context) }
    val pickedFolder by rememberUpdatedState(folder)

    // A folder picked and then left without Save gives its grant back, so the app does not keep access to a folder it does not use. A
    // configuration change is not leaving the screen, so the pick survives it.
    DisposableEffect(Unit) {
        onDispose {
            val unsaved = pickedFolder
            if (!kept && unsaved != null && unsaved != saved && (context as? Activity)?.isFinishing == true) {
                releaseFolderGrant(context, unsaved)
            }
        }
    }

    /** Saves the chosen folder and name. The folder the vault had before is no longer used, so its grant goes back. */
    fun saveChoice() {
        val chosen = folder ?: return
        if (saved != null && saved != chosen) releaseFolderGrant(context, saved)
        vault.write(ObsidianVaultNames.FOLDER_URI, chosen)
        vault.write(ObsidianVaultNames.VAULT_NAME, name.trim())
        kept = true
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        if (tree != null) {
            // The grant outlives this screen only when it is persisted; a refusal here means it works until the app restarts.
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val displayName = runCatching { SafObsidianStore.displayNameOf(context.contentResolver, tree) }.getOrNull()
            folder = tree.toString()
            name = displayName.orEmpty()
        }
    }

    OsScreen(
        title = stringResource(R.string.os_destinations_obsidian_setup_title),
        subtitle = stringResource(R.string.os_destinations_obsidian_setup_subtitle),
    ) { modifier ->
        Column(
            modifier = modifier.padding(horizontal = OsSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
        ) {
            Text(
                text = if (folder == null) {
                    stringResource(R.string.os_destinations_obsidian_folder_none)
                } else {
                    stringResource(R.string.os_destinations_obsidian_folder_chosen, name)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = OsTheme.colors.inkMuted,
            )
            OsSecondaryButton(
                text = stringResource(R.string.os_destinations_obsidian_choose),
                onClick = { picker.launch(null) },
            )
            OsTextField(
                value = name,
                onValueChange = { name = it },
                label = stringResource(R.string.os_destinations_obsidian_name_label),
                enabled = folder != null,
            )
            Text(
                text = stringResource(R.string.os_destinations_obsidian_name_hint),
                style = MaterialTheme.typography.bodySmall,
                color = OsTheme.colors.inkMuted,
            )
            OsPrimaryButton(
                text = stringResource(R.string.os_destinations_obsidian_save),
                enabled = folder != null && name.isNotBlank(),
                onClick = {
                    saveChoice()
                    onDone()
                },
            )
            if (installed && folder != null && name.isNotBlank()) {
                OsTextButton(
                    text = stringResource(R.string.os_destinations_obsidian_open),
                    onClick = {
                        saveChoice()
                        ObsidianOpen.intent(context, vault, relativePath = null)?.let { intent -> context.startActivity(intent) }
                    },
                )
            }
            if (folder != null) {
                OsTextButton(
                    text = stringResource(R.string.os_destinations_obsidian_forget),
                    onClick = {
                        // The folder's grant goes back with the vault, as Disconnect in Settings gives it back.
                        vault.read(ObsidianVaultNames.FOLDER_URI)?.let { uri -> releaseFolderGrant(context, uri) }
                        vault.delete(ObsidianVaultNames.FOLDER_URI)
                        vault.delete(ObsidianVaultNames.VAULT_NAME)
                        onDone()
                    },
                )
            }
        }
    }
}
