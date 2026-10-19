// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.obsidian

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
    var folder by rememberSaveable { mutableStateOf(vault.read(ObsidianVaultNames.FOLDER_URI)) }
    var name by rememberSaveable { mutableStateOf(vault.read(ObsidianVaultNames.VAULT_NAME).orEmpty()) }
    val installed = remember { ObsidianOpen.installed(context) }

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
            vault.write(ObsidianVaultNames.FOLDER_URI, tree.toString())
            vault.write(ObsidianVaultNames.VAULT_NAME, name)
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
                    vault.write(ObsidianVaultNames.VAULT_NAME, name.trim())
                    onDone()
                },
            )
            if (installed && folder != null && name.isNotBlank()) {
                OsTextButton(
                    text = stringResource(R.string.os_destinations_obsidian_open),
                    onClick = {
                        vault.write(ObsidianVaultNames.VAULT_NAME, name.trim())
                        ObsidianOpen.intent(context, vault, relativePath = null)?.let { intent -> context.startActivity(intent) }
                    },
                )
            }
            if (folder != null) {
                OsTextButton(
                    text = stringResource(R.string.os_destinations_obsidian_forget),
                    onClick = {
                        vault.delete(ObsidianVaultNames.FOLDER_URI)
                        vault.delete(ObsidianVaultNames.VAULT_NAME)
                        onDone()
                    },
                )
            }
        }
    }
}
