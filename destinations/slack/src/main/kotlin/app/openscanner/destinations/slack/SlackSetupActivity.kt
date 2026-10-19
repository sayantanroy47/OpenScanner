// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.slack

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
 * Where the person connects Slack (FR-SND-014): the bot token and the channel.
 *
 * It keeps what it was given in the vault as a pending set-up and finishes. The check with Slack runs when the destinations settings
 * are back in front of the person ([SlackDestination.finishConnect]), through the egress ledger.
 */
class SlackSetupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val vault = KeystoreSecretVault(applicationContext)
        setContent {
            OpenScannerTheme {
                // The paper the app's own screens stand on: this activity is outside the shell that draws it, and the window
                // behind it is the dark launch colour.
                PaperSurface {
                    SlackSetupScreen(vault = vault, onDone = { finish() })
                }
            }
        }
    }
}

@Composable
internal fun SlackSetupScreen(vault: SecretVault, onDone: () -> Unit) {
    var token by rememberSaveable { mutableStateOf("") }
    var channel by rememberSaveable { mutableStateOf("") }
    var channelRejected by rememberSaveable { mutableStateOf(false) }
    val lastError = remember { vault.read(SlackVaultNames.LAST_ERROR) }
    val connected = remember { vault.read(SlackVaultNames.TOKEN) != null }

    OsScreen(
        title = stringResource(R.string.os_destinations_slack_setup_title),
        subtitle = stringResource(R.string.os_destinations_slack_setup_subtitle),
    ) { modifier ->
        Column(
            modifier = modifier.padding(horizontal = OsSpacing.md),
            verticalArrangement = Arrangement.spacedBy(OsSpacing.xs),
        ) {
            slackErrorText(lastError)?.let { text ->
                Text(
                    text = stringResource(text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }
            OsTextField(
                value = token,
                onValueChange = { token = it },
                label = stringResource(R.string.os_destinations_slack_token_label),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                secret = true,
            )
            OsTextField(
                value = channel,
                onValueChange = {
                    channel = it
                    channelRejected = false
                },
                label = stringResource(R.string.os_destinations_slack_channel_label),
            )
            if (channelRejected) {
                Text(
                    text = stringResource(R.string.os_destinations_slack_channel_invalid),
                    style = MaterialTheme.typography.bodyMedium,
                    color = OsTheme.colors.inkMuted,
                )
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_destinations_slack_save),
                enabled = token.isNotBlank() && channel.isNotBlank(),
                onClick = {
                    val id = channel.trim()
                    if (!ChannelId.isValid(id)) {
                        channelRejected = true
                    } else {
                        SlackVault.stage(vault, token.trim(), id.uppercase())
                        onDone()
                    }
                },
            )
            if (connected) {
                OsTextButton(
                    text = stringResource(R.string.os_destinations_slack_forget),
                    onClick = {
                        SlackVault.forget(vault)
                        onDone()
                    },
                )
            }
        }
    }
}

/** Slack's channel ids: a letter for the kind of conversation (C public, G private, D direct) and then letters and digits. */
internal object ChannelId {
    private val SHAPE = Regex("[CGDcgd][A-Za-z0-9]{8,}")

    fun isValid(text: String): Boolean = SHAPE.matches(text.trim())
}

/** The words for the last check's failure, or null when it did not fail. */
internal fun slackErrorText(reason: String?): Int? = when (reason) {
    null -> null
    SlackReasons.TOKEN_REJECTED -> R.string.os_destinations_slack_error_rejected
    SlackReasons.CHANNEL_NOT_FOUND -> R.string.os_destinations_slack_error_channel
    ReasonKeys.EGRESS_BLOCKED -> R.string.os_destinations_slack_error_egress
    else -> R.string.os_destinations_slack_error_network
}
