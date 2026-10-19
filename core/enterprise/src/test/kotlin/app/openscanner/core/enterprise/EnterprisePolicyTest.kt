// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EnterprisePolicyTest {
    private fun policy(config: ManagedConfig = ManagedConfig.NONE, offline: Boolean = false) = EnterprisePolicy(config, offline)

    private val localIds = listOf("folder", "obsidian", "email", "email-self")
    private val cloudIds = listOf("drive", "onedrive", "dropbox", "slack")

    @Test
    fun `an unmanaged networked build allows every destination and enforces nothing`() {
        val policy = policy()

        (localIds + cloudIds).forEach { assertThat(policy.allowsDestination(it)).isTrue() }
        assertThat(policy.cloudAllowed).isTrue()
        assertThat(policy.wifiTransferAllowed).isTrue()
        assertThat(policy.aiAllowed).isTrue()
        assertThat(policy.enforced).isEmpty()
    }

    @Test
    fun `the offline build allows only the local destinations`() {
        val policy = policy(offline = true)

        localIds.forEach { assertThat(policy.allowsDestination(it)).isTrue() }
        cloudIds.forEach { assertThat(policy.allowsDestination(it)).isFalse() }
        assertThat(policy.cloudAllowed).isFalse()
        assertThat(policy.enforced).contains(EnforcedRule.OFFLINE)
    }

    @Test
    fun `the offline build has no Wi-Fi transfer and keeps AI, since AI makes no request`() {
        val policy = policy(offline = true)

        assertThat(policy.wifiTransferAllowed).isFalse()
        assertThat(policy.aiAllowed).isTrue()
        assertThat(policy.enforced).contains(EnforcedRule.WIFI_TRANSFER_OFF)
        assertThat(policy.enforced).doesNotContain(EnforcedRule.AI_OFF)
    }

    @Test
    fun `disabling cloud leaves only the local destinations in a networked build`() {
        val policy = policy(ManagedConfig(disableCloud = true))

        localIds.forEach { assertThat(policy.allowsDestination(it)).isTrue() }
        cloudIds.forEach { assertThat(policy.allowsDestination(it)).isFalse() }
        assertThat(policy.wifiTransferAllowed).isTrue()
        assertThat(policy.enforced).contains(EnforcedRule.CLOUD_OFF)
        assertThat(policy.enforced).doesNotContain(EnforcedRule.OFFLINE)
    }

    @Test
    fun `an allowlist narrows a networked build to the named destinations`() {
        val policy = policy(ManagedConfig(allowedDestinations = setOf("folder", "drive")))

        assertThat(policy.allowsDestination("folder")).isTrue()
        assertThat(policy.allowsDestination("drive")).isTrue()
        assertThat(policy.allowsDestination("email")).isFalse()
        assertThat(policy.allowsDestination("dropbox")).isFalse()
        assertThat(policy.enforced).contains(EnforcedRule.DESTINATIONS_LIMITED)
    }

    @Test
    fun `an allowlist with cloud off keeps only the allowed local destinations`() {
        val policy = policy(ManagedConfig(allowedDestinations = setOf("folder", "drive"), disableCloud = true))

        assertThat(policy.allowsDestination("folder")).isTrue()
        assertThat(policy.allowsDestination("drive")).isFalse()
        assertThat(policy.allowsDestination("email")).isFalse()
    }

    @Test
    fun `an allowlist of cloud destinations with cloud off allows nothing`() {
        val policy = policy(ManagedConfig(allowedDestinations = setOf("drive"), disableCloud = true))

        localIds.forEach { assertThat(policy.allowsDestination(it)).isFalse() }
        assertThat(policy.allowsDestination("drive")).isFalse()
    }

    @Test
    fun `an allowlist in the offline build keeps only the allowed local destinations`() {
        val policy = policy(ManagedConfig(allowedDestinations = setOf("folder", "drive")), offline = true)

        assertThat(policy.allowsDestination("folder")).isTrue()
        assertThat(policy.allowsDestination("drive")).isFalse()
        assertThat(policy.allowsDestination("email")).isFalse()
    }

    @Test
    fun `an allowlist of only the mail app allows the mail app in a networked build`() {
        val policy = policy(ManagedConfig(allowedDestinations = setOf("email")))

        assertThat(policy.allowsDestination("email")).isTrue()
        assertThat(policy.allowsDestination("folder")).isFalse()
    }

    @Test
    fun `the organisation can turn Wi-Fi transfer off without touching cloud`() {
        val policy = policy(ManagedConfig(disableWifiTransfer = true))

        assertThat(policy.wifiTransferAllowed).isFalse()
        assertThat(policy.cloudAllowed).isTrue()
        assertThat(policy.enforced).contains(EnforcedRule.WIFI_TRANSFER_OFF)
    }

    @Test
    fun `the organisation can turn AI off, and the offline build still keeps it`() {
        assertThat(policy(ManagedConfig(disableAi = true)).aiAllowed).isFalse()
        assertThat(policy(ManagedConfig(disableAi = true)).enforced).contains(EnforcedRule.AI_OFF)
        assertThat(policy(ManagedConfig.NONE, offline = true).aiAllowed).isTrue()
    }

    @Test
    fun `a forced app lock and a forced secure screen are reported`() {
        val policy = policy(ManagedConfig(forceAppLock = true, forceSecureScreen = true))

        assertThat(policy.appLockRequired).isTrue()
        assertThat(policy.secureScreenRequired).isTrue()
        assertThat(policy.enforced).containsAtLeast(EnforcedRule.APP_LOCK_REQUIRED, EnforcedRule.SECURE_SCREEN_REQUIRED)
    }

    @Test
    fun `a default email address is reported and named as enforced`() {
        val policy = policy(ManagedConfig(defaultEmailRecipient = "it@example.org"))

        assertThat(policy.defaultEmailRecipient).isEqualTo("it@example.org")
        assertThat(policy.enforced).contains(EnforcedRule.DEFAULT_EMAIL_SET)
    }

    @Test
    fun `the audit export follows its own switch, offline or not`() {
        assertThat(policy(ManagedConfig.NONE, offline = true).auditExportAllowed).isFalse()
        assertThat(policy(ManagedConfig(allowAuditExport = true), offline = true).auditExportAllowed).isTrue()
        assertThat(policy(ManagedConfig(allowAuditExport = true)).auditExportAllowed).isTrue()
    }

    @Test
    fun `a combined configuration enforces exactly the rules it sets`() {
        val policy = policy(
            ManagedConfig(
                allowedDestinations = setOf("folder", "drive"),
                disableCloud = true,
                disableAi = true,
                forceAppLock = true,
                disableWifiTransfer = true,
            ),
            offline = true,
        )

        assertThat(policy.enforced).containsExactly(
            EnforcedRule.OFFLINE,
            EnforcedRule.DESTINATIONS_LIMITED,
            EnforcedRule.WIFI_TRANSFER_OFF,
            EnforcedRule.AI_OFF,
            EnforcedRule.APP_LOCK_REQUIRED,
        )
        assertThat(policy.allowsDestination("folder")).isTrue()
        assertThat(policy.allowsDestination("drive")).isFalse()
        assertThat(policy.allowsDestination("email")).isFalse()
    }

    @Test
    fun `the local destination set is the one the policy documents`() {
        // The same ids are written in feature:sendto:api (DestinationPolicy.LOCAL_ONLY_IDS). The app test that compares them is in the phase document.
        assertThat(EnterprisePolicy.LOCAL_DESTINATION_IDS).containsExactly("folder", "obsidian", "email", "email-self")
    }
}
