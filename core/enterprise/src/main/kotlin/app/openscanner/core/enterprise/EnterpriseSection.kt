// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.security.EgressAuditLog
import app.openscanner.core.ui.OsSettingsSectionFrame
import app.openscanner.core.ui.SettingEntry
import app.openscanner.core.ui.SettingKind
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import app.openscanner.core.ui.settingsRowHighlight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Settings section that says what the organisation manages on this device (FR-INT-004, FR-INT-005).
 *
 * It names every rule in force, in plain words, so the person can see what the app will not do and why. It offers the network-log export
 * only when the organisation allows it. It is shown only when [isShown] is true: on a device with no managed configuration, in a networked
 * build, and outside a managed work profile, the section does not exist.
 *
 * @property policy the policy in force. It changes when the managed configuration changes.
 * @property workProfile whether the app runs in a managed work profile ([WorkProfile.isManaged]), read once when the app starts.
 * @property auditLog the ledger the export reads.
 */
class EnterpriseSection(
    private val policy: StateFlow<EnterprisePolicy>,
    private val workProfile: Boolean,
    private val auditLog: EgressAuditLog,
) : SettingsSection {
    override val id: String = "enterprise"

    /** Near the top: a person who is managed should see that before the privacy details below it. */
    override val order: Int = 205

    override val searchKeywords: List<String> = listOf("managed", "organisation", "organization", "work profile", "network log", "policy")

    /** The Privacy and security room (R.13): what the organisation enforces on a managed phone, shown only when it does. */
    override val group: SettingsGroup = SettingsGroup.PRIVACY

    @Composable
    override fun title(): String = stringResource(R.string.os_core_enterprise_section_title)

    @Composable
    override fun subtitle(): String = stringResource(R.string.os_core_enterprise_section_subtitle)

    /**
     * The one row a person can search for: the network-log export. It is offered only while it is drawn (the organisation allows it),
     * so a search never opens the section to a row that is not there to highlight.
     */
    @Composable
    override fun entries(): List<SettingEntry> {
        val current by policy.collectAsState()
        return if (current.auditExportAllowed) {
            listOf(
                SettingEntry(
                    id = "enterprise.export",
                    title = stringResource(R.string.os_core_enterprise_export_title),
                    kind = SettingKind.LINK,
                    keywords = listOf("network log", "export", "audit", "log", "managed", "organisation"),
                ),
            )
        } else {
            emptyList()
        }
    }

    @Composable
    override fun Content(modifier: Modifier, highlightEntryId: String?) {
        val current by policy.collectAsState()
        EnterpriseContent(
            policy = current,
            workProfile = workProfile,
            auditLog = auditLog,
            modifier = modifier,
            highlightEntryId = highlightEntryId,
        )
    }

    companion object {
        /**
         * True when the section belongs in Settings: an organisation set a restriction, or the app runs in a managed work profile.
         * The settings list calls this before it adds the section.
         */
        fun isShown(policy: EnterprisePolicy, workProfile: Boolean): Boolean = policy.config.isAnySet || workProfile
    }
}

@Composable
private fun EnterpriseContent(
    policy: EnterprisePolicy,
    workProfile: Boolean,
    auditLog: EgressAuditLog,
    modifier: Modifier,
    highlightEntryId: String?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exporter = remember(auditLog) { EgressLogExporter(auditLog) }
    // null until the person saves something; then whether the file was written.
    var saved by remember { mutableStateOf<Boolean?>(null) }
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(EgressLogExporter.MIME_TYPE),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                saved = withContext(Dispatchers.IO) {
                    runCatching {
                        // "wt" truncates: a provider may hand back an existing document, and its old bytes must not trail the new log.
                        val stream = context.contentResolver.openOutputStream(uri, "wt") ?: error("No output stream for $uri")
                        stream.use { exporter.writeTo(it) }
                    }.isSuccess
                }
            }
        }
    }

    Column(modifier.fillMaxWidth()) {
        if (workProfile) {
            Text(
                text = stringResource(R.string.os_core_enterprise_work_profile_note),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 22.dp, vertical = 4.dp),
            )
        }

        val rules = policy.enforced.toList().sortedBy { it.ordinal }
        if (rules.isNotEmpty()) {
            OsSettingsSectionFrame(title = stringResource(R.string.os_core_enterprise_enforced_heading)) {
                rules.forEachIndexed { index, rule ->
                    if (index > 0) OsDivider()
                    OsListRow(
                        title = ruleText(rule, policy.defaultEmailRecipient),
                        modifier = Modifier.settingsRowHighlight("enterprise.rule.${rule.name.lowercase()}", highlightEntryId),
                    )
                }
            }
        }

        if (policy.auditExportAllowed) {
            OsSettingsSectionFrame(title = stringResource(R.string.os_core_enterprise_export_heading)) {
                OsListRow(
                    title = stringResource(R.string.os_core_enterprise_export_title),
                    subtitle = stringResource(R.string.os_core_enterprise_export_subtitle),
                    onClick = { saveLauncher.launch(EgressLogExporter.FILE_NAME) },
                    modifier = Modifier.settingsRowHighlight("enterprise.export", highlightEntryId),
                )
            }
            saved?.let { ok ->
                Text(
                    text = stringResource(
                        if (ok) R.string.os_core_enterprise_export_saved else R.string.os_core_enterprise_export_failed,
                    ),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** The plain-words sentence for one enforced rule. [defaultEmail] fills the one sentence that names an address. */
@Composable
private fun ruleText(rule: EnforcedRule, defaultEmail: String?): String = when (rule) {
    EnforcedRule.OFFLINE -> stringResource(R.string.os_core_enterprise_rule_offline)
    EnforcedRule.CLOUD_OFF -> stringResource(R.string.os_core_enterprise_rule_cloud_off)
    EnforcedRule.DESTINATIONS_LIMITED -> stringResource(R.string.os_core_enterprise_rule_destinations)
    EnforcedRule.WIFI_TRANSFER_OFF -> stringResource(R.string.os_core_enterprise_rule_wifi_transfer_off)
    EnforcedRule.AI_OFF -> stringResource(R.string.os_core_enterprise_rule_ai_off)
    EnforcedRule.APP_LOCK_REQUIRED -> stringResource(R.string.os_core_enterprise_rule_app_lock)
    EnforcedRule.SECURE_SCREEN_REQUIRED -> stringResource(R.string.os_core_enterprise_rule_secure_screen)
    EnforcedRule.DEFAULT_EMAIL_SET -> stringResource(R.string.os_core_enterprise_rule_default_email, defaultEmail.orEmpty())
}
