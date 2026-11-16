// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.notion

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.OsTextField
import app.openscanner.core.designsystem.component.PaperSurface
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.OsSpacing
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.KeystoreSecretVault
import app.openscanner.core.security.SecretVault
import app.openscanner.core.ui.OsScreen
import app.openscanner.feature.sendto.api.ReasonKeys

/**
 * Where the person connects Notion (FR-SND-014): the integration token and the parent page.
 *
 * It keeps what it was given in the vault as a pending set-up and finishes. The check with Notion runs when the destinations
 * settings are back in front of the person ([NotionDestination.finishConnect]), so the network call is made by the destination,
 * through the egress ledger, and never by a screen.
 */
class NotionSetupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val vault = KeystoreSecretVault(applicationContext)
        setContent {
            OpenScannerTheme {
                // The paper the app's own screens stand on: this activity is outside the shell that draws it, and the window
                // behind it is the dark launch colour.
                PaperSurface {
                    NotionSetupScreen(vault = vault, onDone = { finish() })
                }
            }
        }
    }
}

@Composable
internal fun NotionSetupScreen(vault: SecretVault, onDone: () -> Unit) {
    // The token is a secret: it is held in plain remember, not in the saved-state bundle, so a rotation or a reclaimed process
    // does not leave it in the activity's saved state. The person types it again if the screen is recreated.
    var token by remember { mutableStateOf("") }
    var page by rememberSaveable { mutableStateOf("") }
    var pageRejected by rememberSaveable { mutableStateOf(false) }
    val lastError = remember { vault.read(NotionVaultNames.LAST_ERROR) }
    val connected = remember { vault.read(NotionVaultNames.TOKEN) != null }

    OsScreen(
        title = stringResource(R.string.os_destinations_notion_setup_title),
        subtitle = stringResource(R.string.os_destinations_notion_setup_subtitle),
    ) { modifier ->
        Column(
            modifier = modifier.padding(horizontal = OsSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
        ) {
            notionErrorText(lastError)?.let { text ->
                Text(
                    text = stringResource(text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }
            OsTextField(
                value = token,
                onValueChange = { token = it },
                label = stringResource(R.string.os_destinations_notion_token_label),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                secret = true,
            )
            OsTextField(
                value = page,
                onValueChange = {
                    page = it
                    pageRejected = false
                },
                label = stringResource(R.string.os_destinations_notion_page_label),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            if (pageRejected) {
                Text(
                    text = stringResource(R.string.os_destinations_notion_page_invalid),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_destinations_notion_save),
                enabled = token.isNotBlank() && page.isNotBlank(),
                onClick = {
                    val pageId = NotionIds.pageIdOf(page)
                    if (pageId == null) {
                        pageRejected = true
                    } else {
                        NotionVault.stage(vault, token.trim(), pageId)
                        onDone()
                    }
                },
            )
            if (connected) {
                OsTextButton(
                    text = stringResource(R.string.os_destinations_notion_forget),
                    onClick = {
                        NotionVault.forget(vault)
                        onDone()
                    },
                )
            }
        }
    }
}

/** The words for the last check's failure, or null when it did not fail. */
internal fun notionErrorText(reason: String?): Int? = when (reason) {
    null -> null

    NotionReasons.TOKEN_REJECTED -> R.string.os_destinations_notion_error_rejected

    NotionReasons.PAGE_NOT_SHARED -> R.string.os_destinations_notion_error_page

    ReasonKeys.EGRESS_BLOCKED -> R.string.os_destinations_notion_error_egress

    NotionReasons.NETWORK -> R.string.os_destinations_notion_error_network

    // Notion answered, but is busy or throttling: the check can simply be made again later.
    NotionReasons.RATE_LIMITED, NotionReasons.UNAVAILABLE -> R.string.os_destinations_notion_error_busy

    // Notion answered and refused the check, or answered in a form the app could not read.
    NotionReasons.REFUSED, NotionReasons.BAD_REPLY, NotionReasons.REJECTED -> R.string.os_destinations_notion_error_other

    else -> R.string.os_destinations_notion_error_other
}
