// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

/**
 * One rule the organisation enforces, which the Settings section names in words (`os_core_enterprise_rule_*`).
 */
enum class EnforcedRule {
    OFFLINE,
    CLOUD_OFF,
    DESTINATIONS_LIMITED,
    WIFI_TRANSFER_OFF,
    AI_OFF,
    APP_LOCK_REQUIRED,
    SECURE_SCREEN_REQUIRED,
    DEFAULT_EMAIL_SET,
}

/**
 * What the app may do, given the organisation's configuration and whether this build is the offline one (FR-INT-004, FR-INT-005, D6, D12).
 *
 * Every answer is derived here, so the rule for a case is written once and tested once. The app asks this class; it does not combine
 * [ManagedConfig] and the build flag itself.
 *
 * @property config what the organisation set.
 * @property offline true in the `fossOffline` build (BuildConfig.OFFLINE), which has no network permission at all.
 */
class EnterprisePolicy(
    val config: ManagedConfig,
    val offline: Boolean,
) {
    /** True when a cloud service may be used: the build has a network, and the organisation has not turned cloud off. */
    val cloudAllowed: Boolean get() = !offline && !config.disableCloud

    /**
     * True when a file may be sent to another device over Wi-Fi (FR-SND-016). A socket needs the `INTERNET` permission, which an offline
     * build does not have, so the transfer is off there whatever the organisation says.
     */
    val wifiTransferAllowed: Boolean get() = !offline && !config.disableWifiTransfer

    /** True when on-device AI features may run. They make no network request, so an offline build keeps them. */
    val aiAllowed: Boolean get() = !config.disableAi

    /** True when the app must have an app lock before it is used. */
    val appLockRequired: Boolean get() = config.forceAppLock

    /** True when screenshots and screen recording are blocked on every screen, whatever the person's own setting says. */
    val secureScreenRequired: Boolean get() = config.forceSecureScreen

    /** True when the person may export the network log (FR-INT-004). Exporting writes a file on the device, so an offline build may do it. */
    val auditExportAllowed: Boolean get() = config.allowAuditExport

    /** The address "email to yourself" uses when the person has not set one, or null. */
    val defaultEmailRecipient: String? get() = config.defaultEmailRecipient

    /**
     * True when the destination [destinationId] may be used at all.
     *
     * [destinationId] names a destination (`DestinationIds`), not a profile: a profile is resolved to its destination first, so a
     * restriction on Drive also stops a Drive profile. Without cloud, only [LOCAL_DESTINATION_IDS] are left; an allowlist then
     * narrows whatever is left. A destination the allowlist does not name is refused in every case.
     */
    fun allowsDestination(destinationId: String): Boolean {
        if (!cloudAllowed && destinationId !in LOCAL_DESTINATION_IDS) return false
        val allowlist = config.allowedDestinations ?: return true
        return destinationId in allowlist
    }

    /** The rules this policy enforces, for the Settings section to name. Empty on an unmanaged device in a networked build. */
    val enforced: Set<EnforcedRule>
        get() = buildSet {
            if (offline) add(EnforcedRule.OFFLINE)
            if (!offline && config.disableCloud) add(EnforcedRule.CLOUD_OFF)
            if (config.allowedDestinations != null) add(EnforcedRule.DESTINATIONS_LIMITED)
            if (!wifiTransferAllowed) add(EnforcedRule.WIFI_TRANSFER_OFF)
            if (!aiAllowed) add(EnforcedRule.AI_OFF)
            if (appLockRequired) add(EnforcedRule.APP_LOCK_REQUIRED)
            if (secureScreenRequired) add(EnforcedRule.SECURE_SCREEN_REQUIRED)
            if (defaultEmailRecipient != null) add(EnforcedRule.DEFAULT_EMAIL_SET)
        }

    companion object {
        /**
         * The destinations that never reach the network: a folder the person chose, Obsidian's vault folder, and the mail app.
         *
         * `DestinationPolicy.LOCAL_ONLY_IDS` in `feature:sendto:api` holds the same ids. Core may not depend on a feature API, so they are
         * written twice. The app's `EnterprisePolicyDriftTest` (see the phase document) fails if the two sets differ.
         */
        val LOCAL_DESTINATION_IDS: Set<String> = setOf("folder", "obsidian", "email", "email-self")
    }
}
