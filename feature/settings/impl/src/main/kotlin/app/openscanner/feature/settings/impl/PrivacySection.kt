// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressEntry
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPermissions
import app.openscanner.core.security.LanguagePackManager
import app.openscanner.core.security.LanguagePackStatus
import app.openscanner.core.security.PackState
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The privacy section (NFR-PRIV-001, ARD 14).
 *
 * It has one job: make the app's network behaviour *readable*. A claim that an app does not talk to the
 * network is worth nothing if the user has to take it on faith, so this section shows three things a
 * person can check rather than a promise they have to believe:
 *
 * - **what the build can do** - whether this flavour holds the `INTERNET` permission at all, read from
 *   the platform rather than asserted. The `foss` flavour does not, which is a stronger statement than
 *   any setting, because there is no code path that could be wrong.
 * - **what it has done** - the ledger, every request with its outcome. A blocked request appears as a
 *   blocked request, so a user can see that something *tried*, not merely that nothing happened.
 * - **what is installed** - the language packs and their sizes, because a model file is the one thing
 *   this app ever downloads and a user should be able to see what it cost.
 *
 * The ledger shows a digest rather than a host for blocked requests, which is why the section does not
 * offer to "open" one: there is nothing to open, by design.
 *
 * **It takes nothing (1.1-19 step 5).** It used to receive the audit log, the pack manager and a consent
 * callback and pass all three to `PrivacyViewModel`; the ViewModel is injected now and the graph supplies
 * them. `languagePacks` also stopped being nullable: the `null` case existed so a test could construct the
 * section without a pack manager, and a graph binding has no such case — the app either has one or the
 * build does not compile.
 */
class PrivacySection : SettingsSection {
    override val id: String = "privacy"

    /** After Appearance, which is what a user looks for first. */
    override val order: Int = 210

    override val searchKeywords: List<String> = listOf("privacy", "network", "egress", "offline", "language")

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_privacy_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_settings_impl_privacy_subtitle)

    @Composable
    override fun Content(modifier: Modifier) {
        val viewModel = osViewModel<PrivacyViewModel>(key = "privacy")
        val state by viewModel.state.collectAsStateWithLifecycle()
        PrivacyContent(state = state, onAction = viewModel::onAction, modifier = modifier)
    }
}

/** The section's state. */
data class PrivacyUiState(
    val entries: List<EgressEntry> = emptyList(),
    val blockedCount: Int = 0,
    val allowedCount: Int = 0,
    /** True when this build holds the INTERNET permission (every flavour does, for consented pack downloads). */
    val canReachNetwork: Boolean = false,
    val consent: EgressConsent = EgressConsent.None,
    val packs: List<LanguagePackStatus> = emptyList(),
    val installedBytes: Long = 0,
) {
    /** The sentence the section leads with, which is the whole point of the screen. */
    val summaryIsStrong: Boolean get() = !canReachNetwork || allowedCount == 0
}

sealed interface PrivacyAction {
    data object Refresh : PrivacyAction
    data object ClearLog : PrivacyAction
    data class SetConsent(val consent: EgressConsent) : PrivacyAction
    data class RemovePack(val packId: String) : PrivacyAction
}

@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class PrivacyViewModel(
    private val auditLog: EgressAuditLog,
    private val languagePacks: LanguagePackManager,
    @Named("egressConsentSink") private val onConsentChange: (EgressConsent) -> Unit,
) : ViewModel() {
    private val mutableState = MutableStateFlow(PrivacyUiState())
    val state: StateFlow<PrivacyUiState> = mutableState.asStateFlow()

    init {
        viewModelScope.launch { refresh() }
        languagePacks.let { manager ->
            viewModelScope.launch {
                manager.registry.collect { registry ->
                    mutableState.value = mutableState.value.copy(
                        packs = registry.statuses(),
                        installedBytes = registry.installedBytes(),
                    )
                }
            }
        }
    }

    fun onAction(action: PrivacyAction) {
        // Every entry is braced because most of them need a block; see `CameraViewModel.onAction` for
        // why the consistency is worth having.
        when (action) {
            PrivacyAction.Refresh -> {
                viewModelScope.launch { refresh() }
            }

            PrivacyAction.ClearLog -> {
                viewModelScope.launch {
                    auditLog.clear()
                    refresh()
                }
            }

            is PrivacyAction.SetConsent -> {
                onConsentChange(action.consent)
                mutableState.value = mutableState.value.copy(consent = action.consent)
            }

            is PrivacyAction.RemovePack -> {
                viewModelScope.launch {
                    languagePacks.remove(action.packId)
                }
            }
        }
    }

    private suspend fun refresh() {
        mutableState.value = mutableState.value.copy(
            entries = auditLog.entries(limit = LEDGER_LIMIT),
            blockedCount = auditLog.blockedCount(),
            allowedCount = auditLog.allowedCount(),
            canReachNetwork = EgressPermissions.isDeclared,
        )
    }

    private companion object {
        const val LEDGER_LIMIT = 50
    }
}

@Composable
private fun PrivacyContent(
    state: PrivacyUiState,
    onAction: (PrivacyAction) -> Unit,
    modifier: Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        // The headline, and the only sentence most users will read. The two counted sentences are
        // plurals rather than strings, because "1 requests have left this device" is not a sentence.
        Text(
            text = when {
                !state.canReachNetwork -> {
                    stringResource(R.string.os_feature_settings_impl_privacy_status_no_network)
                }

                state.allowedCount == 0 -> {
                    pluralStringResource(
                        R.plurals.os_feature_settings_impl_privacy_status_nothing_sent,
                        state.allowedCount,
                        state.allowedCount,
                    )
                }

                else -> {
                    pluralStringResource(
                        R.plurals.os_feature_settings_impl_privacy_status_sent,
                        state.allowedCount,
                        state.allowedCount,
                    )
                }
            },
            color = if (state.summaryIsStrong) OsTheme.colors.success else OsTheme.colors.warning,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )

        Text(
            text = stringResource(R.string.os_feature_settings_impl_privacy_ledger_title),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        if (state.entries.isEmpty()) {
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_privacy_ledger_empty),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            state.entries.take(LEDGER_PREVIEW).forEach { entry ->
                LedgerRow(entry)
                OsDivider()
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsTextButton(
                text = stringResource(R.string.os_feature_settings_impl_privacy_clear_log),
                enabled = state.entries.isNotEmpty(),
                onClick = { onAction(PrivacyAction.ClearLog) },
            )
            Spacer(Modifier.width(8.dp))
            OsTextButton(
                text = stringResource(R.string.os_feature_settings_impl_privacy_refresh),
                onClick = { onAction(PrivacyAction.Refresh) },
            )
        }

        // The consent switches. Downloading is the only purpose a user can have a reason to allow in
        // v1.0, because the only thing the app ever fetches is a model.
        OsSwitchRow(
            title = stringResource(R.string.os_feature_settings_impl_privacy_allow_downloads),
            subtitle = stringResource(R.string.os_feature_settings_impl_privacy_allow_downloads_subtitle),
            checked = state.consent != EgressConsent.None,
            // The switch is meaningless in a build that cannot reach the network, and offering it would
            // suggest it could do something.
            enabled = state.canReachNetwork,
            onCheckedChange = { allowed ->
                onAction(
                    PrivacyAction.SetConsent(
                        if (allowed) EgressConsent.DownloadsOnly else EgressConsent.None,
                    ),
                )
            },
        )

        OsDivider()
        CrashReportsSwitch()

        Spacer(Modifier.height(8.dp))

        Text(
            text = stringResource(R.string.os_feature_settings_impl_privacy_packs_title),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        val installed = state.packs.filter { it.state == PackState.INSTALLED }
        if (installed.isEmpty()) {
            OsListRow(
                title = stringResource(R.string.os_feature_settings_impl_privacy_packs_empty),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            installed.forEach { status ->
                PackRow(status) { onAction(PrivacyAction.RemovePack(status.pack.id)) }
                OsDivider()
            }
        }
    }
}

/** Whether a crash leaves a scrubbed report on this phone (M1 1.25-03). Off until turned on; there is no sending anywhere. */
@Composable
private fun CrashReportsSwitch() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var on by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(app.openscanner.core.common.CrashConsent.isOn(context))
    }
    OsSwitchRow(
        title = stringResource(R.string.os_feature_settings_impl_crash_allow_title),
        subtitle = stringResource(R.string.os_feature_settings_impl_crash_allow_subtitle),
        checked = on,
        onCheckedChange = {
            on = it
            app.openscanner.core.common.CrashConsent.set(context, it)
        },
    )
}

/** One ledger row: what was attempted, where, and what happened. */
@Composable
private fun LedgerRow(entry: EgressEntry) {
    val (label, colour) = when (entry.outcome) {
        // A blocked request is shown, not hidden: "it tried and was stopped" is a different and more
        // useful fact than "nothing appears here".
        EgressOutcome.BLOCKED -> {
            stringResource(R.string.os_feature_settings_impl_privacy_outcome_blocked) to
                OsTheme.colors.inkMuted
        }

        EgressOutcome.ALLOWED -> {
            stringResource(R.string.os_feature_settings_impl_privacy_outcome_allowed) to
                OsTheme.colors.warning
        }

        EgressOutcome.FAILED -> {
            stringResource(R.string.os_feature_settings_impl_privacy_outcome_failed) to
                OsTheme.colors.inkFaint
        }
    }
    OsListRow(
        title = entry.purpose.name.replace('_', ' ').lowercase()
            .replaceFirstChar { it.uppercase() },
        subtitle = "${entry.destination} · $label",
        modifier = Modifier.fillMaxWidth(),
    )
}

/** One installed language pack, with its size and a way to remove it. */
@Composable
private fun PackRow(status: LanguagePackStatus, onRemove: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = status.pack.id,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = formatBytes(status.pack.downloadBytes),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_settings_impl_privacy_pack_remove),
            onClick = onRemove,
        )
    }
}

/** Sizes in the units a person reads, which the design system does not provide. */
private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0)
    bytes >= 1024L * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

/** How many ledger rows the section shows before the list would push the switches off screen. */
private const val LEDGER_PREVIEW = 8
