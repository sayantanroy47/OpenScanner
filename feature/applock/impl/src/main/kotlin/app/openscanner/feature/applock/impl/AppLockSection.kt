// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.secrets.PinPolicy
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight
import app.openscanner.feature.applock.api.LockTimeout

/**
 * The "Privacy & security" section: the app lock, its timeout, the biometric unlock, and screenshot blocking (FR-SEC-004,
 * FR-SEC-006).
 *
 * It sits after the network privacy section. The two are different questions: that one is what leaves the phone, this one is
 * who may open the app and what the screen shows to others.
 */
class AppLockSection : SettingsSection {
    override val id: String = "app_lock"

    /** After Privacy (210), so the two privacy sections sit together. */
    override val order: Int = 220

    override val searchKeywords: List<String> = listOf("lock", "PIN", "biometric", "fingerprint", "face", "screenshot", "recents", "security")

    /** The Privacy and security room (R.13): who can open the app, and what the task switcher shows. */
    override val group: SettingsGroup = SettingsGroup.PRIVACY

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_applock_impl_section_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_applock_impl_section_subtitle)

    /**
     * The rows search finds. A password is a PIN here, so a search for "password" reaches the PIN row (see SettingsSearch).
     *
     * The timeout, biometric and change-PIN rows are drawn only while a lock is set (see [SettingsRows]), so search offers them only
     * then: a result for a row that is not drawn would open the section and highlight nothing.
     */
    @Composable
    override fun entries(): List<SettingEntry> {
        val viewModel = osViewModel<AppLockSettingsViewModel>(key = "app_lock_settings")
        val state by viewModel.state.collectAsStateWithLifecycle()
        val lockOnly = if (state.lockEnabled) {
            listOf(
                SettingEntry(
                    id = "applock.timeout",
                    title = stringResource(R.string.os_feature_applock_impl_timeout_label),
                    kind = SettingKind.CHOICE,
                    keywords = listOf("lock after", "timeout", "minutes", "idle", "away"),
                ),
                SettingEntry(
                    id = "applock.biometric",
                    title = stringResource(R.string.os_feature_applock_impl_biometric_title),
                    keywords = listOf("fingerprint", "face", "biometric", "unlock", "biometrics"),
                ),
                SettingEntry(
                    id = "applock.change_pin",
                    title = stringResource(R.string.os_feature_applock_impl_change_pin),
                    kind = SettingKind.LINK,
                    keywords = listOf("pin", "password", "passphrase", "passcode", "change", "code"),
                ),
            )
        } else {
            emptyList<SettingEntry>()
        }
        return listOf(
            SettingEntry(
                id = "applock.lock",
                title = stringResource(R.string.os_feature_applock_impl_switch_title),
                keywords = listOf("lock", "pin", "passphrase", "password", "security", "privacy"),
            ),
        ) + lockOnly + listOf(
            SettingEntry(
                id = "applock.screenshots",
                title = stringResource(R.string.os_feature_applock_impl_screenshots_title),
                keywords = listOf("screenshot", "recents", "recent apps", "blank", "block", "task switcher"),
            ),
        )
    }

    /** Whether the lock is on, from the same store the switch writes. */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<AppLockSettingsViewModel>(key = "app_lock_settings")
        val state by viewModel.state.collectAsStateWithLifecycle()
        return stringResource(
            if (state.lockEnabled) R.string.os_feature_applock_impl_summary_on else R.string.os_feature_applock_impl_summary_off,
        )
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<AppLockSettingsViewModel>(key = "app_lock_settings")
        val state by viewModel.state.collectAsStateWithLifecycle()
        val onBiometric = rememberBiometricPrompt { viewModel.onAction(AppLockSettingsAction.BiometricSucceeded) }
        AppLockSettingsContent(
            state = state,
            onAction = viewModel::onAction,
            onBiometric = onBiometric,
            modifier = modifier,
            highlightEntryId = highlightEntryId,
        )
    }
}

/** The section as a function of its state, so every panel can be photographed without a ViewModel. */
@Composable
internal fun AppLockSettingsContent(
    state: AppLockSettingsUiState,
    onAction: (AppLockSettingsAction) -> Unit,
    onBiometric: () -> Unit,
    modifier: Modifier = Modifier,
    highlightEntryId: String? = null,
) {
    val headline = stringResource(
        if (state.lockEnabled) R.string.os_feature_applock_impl_status_on else R.string.os_feature_applock_impl_status_off,
    )
    OsSettingsSectionFrame(
        title = stringResource(R.string.os_feature_applock_impl_section_title),
        art = PaperCutArt.PRIVACY,
        subtitle = headline,
        modifier = modifier,
    ) {
        when (val panel = state.panel) {
            is SettingsPanel.Verify -> VerifyPanel(
                panel = panel,
                biometricAvailable = state.biometricAvailable,
                onAction = onAction,
                onBiometric = onBiometric,
            )

            is SettingsPanel.ChoosePin -> ChoosePinPanel(panel = panel, onAction = onAction)
            SettingsPanel.None -> SettingsRows(state = state, onAction = onAction, highlightEntryId = highlightEntryId)
        }
    }
}

@Composable
private fun SettingsRows(
    state: AppLockSettingsUiState,
    onAction: (AppLockSettingsAction) -> Unit,
    highlightEntryId: String?,
) {
    OsSwitchRow(
        title = stringResource(R.string.os_feature_applock_impl_switch_title),
        subtitle = stringResource(R.string.os_feature_applock_impl_switch_subtitle),
        checked = state.lockEnabled,
        onCheckedChange = { onAction(AppLockSettingsAction.SetLockEnabled(it)) },
        modifier = Modifier.settingsRowHighlight("applock.lock", highlightEntryId),
    )
    if (state.lockEnabled) {
        OsDivider()
        Text(
            text = stringResource(R.string.os_feature_applock_impl_timeout_label),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .settingsRowHighlight("applock.timeout", highlightEntryId)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LockTimeout.entries.forEach { timeout ->
                OsChip(
                    text = timeoutLabel(timeout),
                    selected = timeout == state.timeout,
                    onClick = { onAction(AppLockSettingsAction.PickTimeout(timeout)) },
                )
            }
        }
        OsDivider()
        OsSwitchRow(
            title = stringResource(R.string.os_feature_applock_impl_biometric_title),
            subtitle = stringResource(
                if (state.biometricAvailable) {
                    R.string.os_feature_applock_impl_biometric_subtitle
                } else {
                    R.string.os_feature_applock_impl_biometric_unavailable
                },
            ),
            checked = state.biometricOn,
            enabled = state.biometricAvailable,
            onCheckedChange = { onAction(AppLockSettingsAction.SetBiometric(it)) },
            modifier = Modifier.settingsRowHighlight("applock.biometric", highlightEntryId),
        )
        OsDivider()
        OsListRow(
            title = stringResource(R.string.os_feature_applock_impl_change_pin),
            onClick = { onAction(AppLockSettingsAction.ChangePin) },
            modifier = Modifier.settingsRowHighlight("applock.change_pin", highlightEntryId),
        )
    }
    OsDivider()
    OsSwitchRow(
        title = stringResource(R.string.os_feature_applock_impl_screenshots_title),
        subtitle = stringResource(R.string.os_feature_applock_impl_screenshots_subtitle),
        checked = state.blockScreenshots,
        onCheckedChange = { onAction(AppLockSettingsAction.SetBlockScreenshots(it)) },
        modifier = Modifier.settingsRowHighlight("applock.screenshots", highlightEntryId),
    )
    if (state.lockEnabled) {
        Text(
            text = stringResource(R.string.os_feature_applock_impl_recents_note),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp),
        )
    }
}

/** The "confirm it's you" panel, shown before any change to the lock. */
@Composable
private fun VerifyPanel(
    panel: SettingsPanel.Verify,
    biometricAvailable: Boolean,
    onAction: (AppLockSettingsAction) -> Unit,
    onBiometric: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(R.string.os_feature_applock_impl_verify_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(verifyBody(panel.change)),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
        PinDots(entered = panel.entry.length)
        Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
            PinMessageText(panel.message)
        }
        PinPad(
            onDigit = { onAction(AppLockSettingsAction.Digit(it)) },
            onDelete = { onAction(AppLockSettingsAction.Delete) },
            enabled = !panel.busy && panel.message !is PinMessage.Waiting,
        )
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_applock_impl_confirm),
            onClick = { onAction(AppLockSettingsAction.Submit) },
            enabled = !panel.busy && PinPolicy.isValid(panel.entry),
            modifier = Modifier.fillMaxWidth(),
        )
        if (biometricAvailable) {
            OsSecondaryButton(
                text = stringResource(R.string.os_feature_applock_impl_use_biometric),
                onClick = onBiometric,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_applock_impl_cancel),
            onClick = { onAction(AppLockSettingsAction.CancelPanel) },
        )
    }
}

/** The panel that takes a new PIN twice, to turn the lock on or to change it. */
@Composable
private fun ChoosePinPanel(
    panel: SettingsPanel.ChoosePin,
    onAction: (AppLockSettingsAction) -> Unit,
) {
    val again = panel.first != null
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(
                when {
                    again -> R.string.os_feature_applock_impl_choose_again_title
                    panel.forChange -> R.string.os_feature_applock_impl_choose_new_title
                    else -> R.string.os_feature_applock_impl_choose_title
                },
            ),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(
                if (again) R.string.os_feature_applock_impl_choose_again_body else R.string.os_feature_applock_impl_choose_body,
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodyMedium,
        )
        PinDots(entered = panel.entry.length)
        Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
            PinMessageText(panel.message)
        }
        PinPad(
            onDigit = { onAction(AppLockSettingsAction.Digit(it)) },
            onDelete = { onAction(AppLockSettingsAction.Delete) },
        )
        OsPrimaryButton(
            text = stringResource(
                if (again) R.string.os_feature_applock_impl_choose_save else R.string.os_feature_applock_impl_choose_next,
            ),
            onClick = { onAction(AppLockSettingsAction.Submit) },
            enabled = PinPolicy.isValid(panel.entry),
            modifier = Modifier.fillMaxWidth(),
        )
        OsTextButton(
            text = stringResource(R.string.os_feature_applock_impl_cancel),
            onClick = { onAction(AppLockSettingsAction.CancelPanel) },
        )
    }
}

private fun verifyBody(change: SensitiveChange): Int = when (change) {
    SensitiveChange.TurnOff -> R.string.os_feature_applock_impl_verify_body_turn_off
    SensitiveChange.ChangePin -> R.string.os_feature_applock_impl_verify_body_change_pin
    is SensitiveChange.SetTimeout -> R.string.os_feature_applock_impl_verify_body_timeout
    is SensitiveChange.SetBiometric -> R.string.os_feature_applock_impl_verify_body_biometric
}

@Composable
private fun timeoutLabel(timeout: LockTimeout): String = stringResource(
    when (timeout) {
        LockTimeout.IMMEDIATELY -> R.string.os_feature_applock_impl_timeout_immediately
        LockTimeout.ONE_MINUTE -> R.string.os_feature_applock_impl_timeout_one_minute
        LockTimeout.FIVE_MINUTES -> R.string.os_feature_applock_impl_timeout_five_minutes
        LockTimeout.FIFTEEN_MINUTES -> R.string.os_feature_applock_impl_timeout_fifteen_minutes
        LockTimeout.ONE_HOUR -> R.string.os_feature_applock_impl_timeout_one_hour
    },
)
