// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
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
import app.openscanner.core.common.OsDates
import app.openscanner.core.common.launchSafely
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.designsystem.component.ConfirmSheet
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.PaperCutArt
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressConsentWriter
import app.openscanner.core.security.EgressEntry
import app.openscanner.core.security.EgressOutcome
import app.openscanner.core.security.EgressPermissions
import app.openscanner.core.security.EgressPurpose
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.osViewModel
import app.openscanner.core.ui.settingsRowHighlight
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The privacy section (NFR-PRIV-001, ARD 14).
 *
 * It has one job: make the app's network behaviour *readable*. A claim that an app does not talk to the
 * network is worth nothing if the user has to take it on faith, so this section shows three things a
 * person can check rather than a promise they have to believe:
 *
 * - **what the build can do** - whether it holds the `INTERNET` permission, read from the platform rather
 *   than asserted. Every flavour does, for language packs the person chooses to download, and nothing is
 *   sent without that choice.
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
class PrivacySection(
    /** Opens the Network page (R.13b), where every consent is kept. */
    private val onOpenNetwork: () -> Unit = {},
    /** Opens the crash report (R.13b), read, shared or deleted there. */
    private val onOpenCrashReports: () -> Unit = {},
) : SettingsSection {
    override val id: String = "privacy"

    /** After Appearance, which is what a user looks for first. */
    override val order: Int = 210

    override val searchKeywords: List<String> = listOf("privacy", "network", "egress", "offline", "language")

    /** The Privacy and security room (R.13): the network choices, the activity log and the crash-report switch. */
    override val group: SettingsGroup = SettingsGroup.PRIVACY

    @Composable
    override fun title(): String = stringResource(R.string.os_feature_settings_impl_privacy_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_feature_settings_impl_privacy_subtitle)

    @Composable
    override fun entries(): List<SettingEntry> {
        val viewModel = osViewModel<PrivacyViewModel>(key = "privacy")
        val state by viewModel.state.collectAsStateWithLifecycle()
        // The clear button is drawn only while the ledger has rows (see PrivacyContent), so search offers it only then.
        val clearLog = if (state.entries.isNotEmpty()) {
            listOf(
                SettingEntry(
                    id = "privacy.clear_activity",
                    title = stringResource(R.string.os_feature_settings_impl_privacy_clear_log),
                    kind = SettingKind.LINK,
                    keywords = listOf("clear", "delete", "log", "activity"),
                ),
            )
        } else {
            emptyList<SettingEntry>()
        }
        // The consent itself is a row of the Network page (see PrivacyNetworkSlice); this row opens that page.
        return listOf(
            SettingEntry(
                id = "privacy.network",
                title = stringResource(R.string.os_feature_settings_impl_network_title),
                kind = SettingKind.LINK,
                keywords = listOf("network", "internet", "wifi", "mobile data", "download", "offline", "cloud", "consent", "permission"),
            ),
            SettingEntry(
                id = "privacy.crash_reports",
                title = stringResource(R.string.os_feature_settings_impl_crash_allow_title),
                keywords = listOf("crash", "report", "closes", "unexpectedly"),
            ),
            SettingEntry(
                id = "privacy.crash_report",
                title = stringResource(R.string.os_feature_settings_impl_crash_row),
                kind = SettingKind.LINK,
                keywords = listOf("crash", "report", "share", "delete", "read", "closes", "unexpectedly"),
            ),
            SettingEntry(
                id = "privacy.activity",
                title = stringResource(R.string.os_feature_settings_impl_privacy_ledger_title),
                kind = SettingKind.LINK,
                keywords = listOf("activity", "log", "network log", "sent", "ledger", "blocked"),
            ),
        ) + clearLog
    }

    /** The one sentence the room leads with: what has left this phone, from the ledger (never a cached count). */
    @Composable
    override fun summary(): String? {
        val viewModel = osViewModel<PrivacyViewModel>(key = "privacy")
        val state by viewModel.state.collectAsStateWithLifecycle()
        return privacyStatusLine(state)
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val viewModel = osViewModel<PrivacyViewModel>(key = "privacy")
        val state by viewModel.state.collectAsStateWithLifecycle()
        PrivacyContent(
            state = state,
            onAction = viewModel::onAction,
            modifier = modifier,
            highlightEntryId = highlightEntryId,
            onOpenNetwork = onOpenNetwork,
            onOpenCrashReports = onOpenCrashReports,
        )
    }
}

/**
 * The status sentence for the Privacy room, from the activity ledger: nothing has left the phone (since the oldest entry the ledger
 * shows), or a count of what has.
 */
@Composable
private fun privacyStatusLine(state: PrivacyUiState): String {
    val since = state.since
    return when {
        !state.canReachNetwork || (state.allowedCount == 0 && since == null) -> {
            stringResource(R.string.os_feature_settings_impl_privacy_status_quiet)
        }

        state.allowedCount == 0 -> {
            stringResource(
                R.string.os_feature_settings_impl_privacy_status_since,
                OsDates.date(OsDates.at(since ?: 0L).toLocalDate()),
            )
        }

        else -> {
            pluralStringResource(
                R.plurals.os_feature_settings_impl_privacy_status_sent,
                state.allowedCount,
                state.allowedCount,
            )
        }
    }
}

/** The section's state. */
data class PrivacyUiState(
    /** True when the last change to the consent could not be saved (X7-010); the switch shows the choice that was kept. */
    val consentNotSaved: Boolean = false,
    val entries: List<EgressEntry> = emptyList(),
    val blockedCount: Int = 0,
    val allowedCount: Int = 0,
    /** When the oldest kept entry was written, or null when the ledger is empty. The status line dates from it. */
    val since: Long? = null,
    /** True when this build holds the INTERNET permission (every flavour does, for consented pack downloads). */
    val canReachNetwork: Boolean = false,
    val consent: EgressConsent = EgressConsent.None,
) {
    /** The sentence the section leads with, which is the whole point of the screen. */
    val summaryIsStrong: Boolean get() = !canReachNetwork || allowedCount == 0
}

sealed interface PrivacyAction {
    data object Refresh : PrivacyAction
    data object ClearLog : PrivacyAction
    data class SetConsent(val consent: EgressConsent) : PrivacyAction
}

@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class PrivacyViewModel(
    private val auditLog: EgressAuditLog,
    /** Writes the consent; false when the write was refused, and the switch then stays where it was (X7-010). */
    private val consentWriter: EgressConsentWriter,
    /** The stored consent. The switches show this, so a restart shows what was chosen rather than the refusing default. */
    private val privacySettings: TypedSettingsStore<PrivacySettings>,
) : ViewModel() {
    private val mutableState = MutableStateFlow(PrivacyUiState())
    val state: StateFlow<PrivacyUiState> = mutableState.asStateFlow()

    init {
        viewModelScope.launchSafely("PrivacySection.init") { refresh() }
        viewModelScope.launchSafely("PrivacySection.init") {
            privacySettings.flow.collect { stored ->
                val consent = EgressConsent.entries.firstOrNull { it.name == stored.consent } ?: EgressConsent.None
                mutableState.value = mutableState.value.copy(consent = consent)
            }
        }
    }

    fun onAction(action: PrivacyAction) {
        // Every entry is braced because most of them need a block; see `CameraViewModel.onAction` for
        // why the consistency is worth having.
        when (action) {
            PrivacyAction.Refresh -> {
                viewModelScope.launchSafely("PrivacySection.onAction") { refresh() }
            }

            PrivacyAction.ClearLog -> {
                viewModelScope.launchSafely("PrivacySection.onAction") {
                    auditLog.clear()
                    refresh()
                }
            }

            is PrivacyAction.SetConsent -> {
                viewModelScope.launchSafely("PrivacySection.onAction") {
                    // The switch moves only once the choice is kept. A refused write says so, and the switch stays where it was.
                    if (consentWriter.write(action.consent)) {
                        mutableState.value = mutableState.value.copy(consent = action.consent, consentNotSaved = false)
                    } else {
                        mutableState.value = mutableState.value.copy(consentNotSaved = true)
                    }
                }
            }
        }
    }

    private suspend fun refresh() {
        mutableState.value = mutableState.value.copy(
            entries = auditLog.entries(limit = LEDGER_LIMIT),
            blockedCount = auditLog.blockedCount(),
            allowedCount = auditLog.allowedCount(),
            since = auditLog.oldestAt(),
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
    highlightEntryId: String?,
    onOpenNetwork: () -> Unit,
    onOpenCrashReports: () -> Unit,
) {
    // The activity log is the proof of what the app sent, so deleting it asks first, and says what goes (D5).
    var confirmingDeleteLog by remember { mutableStateOf(false) }
    // The headline, and the only sentence most users will read: the same sentence the room's status line shows.
    val headline = privacyStatusLine(state)
    OsSettingsSectionFrame(
        title = stringResource(R.string.os_feature_settings_impl_privacy_title),
        art = PaperCutArt.PRIVACY,
        subtitle = headline,
        modifier = modifier,
    ) {
        // Every consent is kept on the Network page (R.13b, composed from the modules' slices); this room shows one read-only line
        // with a link to it, so the consent has one home.
        OsListRow(
            title = stringResource(R.string.os_feature_settings_impl_network_title),
            subtitle = stringResource(
                if (state.consent.allows(EgressPurpose.LANGUAGE_PACK_DOWNLOAD)) {
                    R.string.os_feature_settings_impl_network_row_on
                } else {
                    R.string.os_feature_settings_impl_network_row_off
                },
            ),
            trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = onOpenNetwork,
            modifier = Modifier.fillMaxWidth().settingsRowHighlight("privacy.network", highlightEntryId),
        )
        OsDivider()
        NetworkFeatureLines()
        OsDivider()
        // The crash report: the switch that keeps one, and the way into the saved report (Read, Share and Delete live there).
        CrashReportsSwitch(highlightEntryId = highlightEntryId)
        OsListRow(
            title = stringResource(R.string.os_feature_settings_impl_crash_row),
            subtitle = stringResource(R.string.os_feature_settings_impl_crash_row_subtitle),
            trailing = { Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp)) },
            onClick = onOpenCrashReports,
            modifier = Modifier.fillMaxWidth().settingsRowHighlight("privacy.crash_report", highlightEntryId),
        )
        OsDivider()

        // What the app has tried to send, newest first; empty is the normal case and says so.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .settingsRowHighlight("privacy.activity", highlightEntryId),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.os_feature_settings_impl_privacy_ledger_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            if (state.entries.isNotEmpty()) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_settings_impl_privacy_clear_log),
                    onClick = { confirmingDeleteLog = true },
                    modifier = Modifier.settingsRowHighlight("privacy.clear_activity", highlightEntryId),
                )
            }
            OsTextButton(
                text = stringResource(R.string.os_feature_settings_impl_privacy_refresh),
                onClick = { onAction(PrivacyAction.Refresh) },
            )
        }
        if (state.entries.isEmpty()) {
            Text(
                text = stringResource(R.string.os_feature_settings_impl_privacy_ledger_empty),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = 14.dp),
            )
        } else {
            state.entries.take(LEDGER_PREVIEW).forEach { entry ->
                OsDivider()
                LedgerRow(entry)
            }
        }

        // The installed language packs are listed once, under Scanning and text (R.13): this room links to them rather than
        // repeating the list with its own Remove.
    }

    if (confirmingDeleteLog) {
        val count = maxOf(state.entries.size, state.blockedCount + state.allowedCount)
        ConfirmSheet(
            title = stringResource(R.string.os_feature_settings_impl_privacy_delete_log_title),
            consequence = pluralStringResource(R.plurals.os_feature_settings_impl_privacy_delete_log_body, count, count),
            confirmLabel = stringResource(R.string.os_feature_settings_impl_privacy_clear_log),
            onConfirm = {
                confirmingDeleteLog = false
                onAction(PrivacyAction.ClearLog)
            },
            onDismiss = { confirmingDeleteLog = false },
        )
    }
}

/**
 * Which features can reach the network, one plain line each, so the person can check the claim on this screen (G-006). The lines come
 * from [LedgerLabels.networkLineRes], which covers every [EgressPurpose].
 */
@Composable
private fun NetworkFeatureLines() {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Text(
            text = stringResource(R.string.os_feature_settings_impl_network_features_title),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        EgressPurpose.entries.map { LedgerLabels.networkLineRes(it) }.distinct().forEach { line ->
            Text(
                text = stringResource(line),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/** Whether a crash leaves a scrubbed report on this phone (M1 1.25-03). Off until turned on; there is no sending anywhere. */
@Composable
private fun CrashReportsSwitch(highlightEntryId: String?) {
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
        modifier = Modifier.settingsRowHighlight("privacy.crash_reports", highlightEntryId),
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
    // The row says what it was for and where it went, in plain words; the address is one tap away in its details (R.13 fix).
    var details by remember { mutableStateOf(false) }
    val place = LedgerLabels.placeOf(entry.destination)
    Column(Modifier.fillMaxWidth()) {
        OsListRow(
            title = stringResource(LedgerLabels.purposeLabelRes(entry.purpose)),
            subtitle = stringResource(
                R.string.os_feature_settings_impl_ledger_line,
                stringResource(LedgerLabels.placeLabelRes(place)),
                label,
            ),
            onClick = { details = !details },
            modifier = Modifier.fillMaxWidth(),
        )
        if (details) {
            Text(
                text = stringResource(
                    if (LedgerLabels.isBlocked(entry.destination)) {
                        R.string.os_feature_settings_impl_ledger_digest
                    } else {
                        R.string.os_feature_settings_impl_ledger_address
                    },
                    LedgerLabels.addressOf(entry.destination),
                ),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall.tabular(),
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }
    }
}

/** How many ledger rows the section shows before the list would push the switches off screen. */
private const val LEDGER_PREVIEW = 8
