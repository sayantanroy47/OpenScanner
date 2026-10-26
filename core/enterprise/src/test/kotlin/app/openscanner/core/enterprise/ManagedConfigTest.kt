// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.enterprise

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ManagedConfigTest {
    private fun parse(values: Map<String, Any?>): ManagedConfig = ManagedConfig.parse { key -> values[key] }

    @Test
    fun `no keys set gives the unrestricted default`() {
        val config = parse(emptyMap())

        assertThat(config).isEqualTo(ManagedConfig.NONE)
        assertThat(config.isAnySet).isFalse()
    }

    @Test
    fun `every key is read into its property`() {
        val config = parse(
            mapOf(
                ManagedConfig.Keys.ALLOWED_DESTINATIONS to arrayOf("folder", "drive"),
                ManagedConfig.Keys.DISABLE_CLOUD to true,
                ManagedConfig.Keys.DISABLE_AI to true,
                ManagedConfig.Keys.FORCE_APP_LOCK to true,
                ManagedConfig.Keys.FORCE_SECURE_SCREEN to true,
                ManagedConfig.Keys.DISABLE_WIFI_TRANSFER to true,
                ManagedConfig.Keys.DEFAULT_EMAIL_RECIPIENT to "  it@example.org ",
                ManagedConfig.Keys.ALLOW_AUDIT_EXPORT to true,
            ),
        )

        assertThat(config).isEqualTo(
            ManagedConfig(
                allowedDestinations = setOf("folder", "drive"),
                disableCloud = true,
                disableAi = true,
                forceAppLock = true,
                forceSecureScreen = true,
                disableWifiTransfer = true,
                defaultEmailRecipient = "it@example.org",
                allowAuditExport = true,
            ),
        )
        assertThat(config.isAnySet).isTrue()
    }

    @Test
    fun `a switch written as text is read, and anything else is off`() {
        listOf("true", "TRUE", " true ").forEach { text ->
            assertThat(parse(mapOf(ManagedConfig.Keys.DISABLE_CLOUD to text)).disableCloud).isTrue()
        }
        assertThat(parse(mapOf(ManagedConfig.Keys.DISABLE_CLOUD to "false")).disableCloud).isFalse()
        assertThat(parse(mapOf(ManagedConfig.Keys.DISABLE_CLOUD to "yes")).disableCloud).isFalse()
        assertThat(parse(mapOf(ManagedConfig.Keys.DISABLE_CLOUD to 1)).disableCloud).isFalse()
        assertThat(parse(mapOf(ManagedConfig.Keys.DISABLE_CLOUD to false)).disableCloud).isFalse()
    }

    @Test
    fun `a destination list is trimmed, and blank entries are dropped`() {
        val config = parse(mapOf(ManagedConfig.Keys.ALLOWED_DESTINATIONS to arrayOf(" folder ", "", "drive")))

        assertThat(config.allowedDestinations).containsExactly("folder", "drive")
    }

    @Test
    fun `a destination list given as a collection or as commas is read`() {
        assertThat(ManagedConfig.parseDestinations(listOf("email"))).containsExactly("email")
        assertThat(ManagedConfig.parseDestinations("folder, email ,")).containsExactly("folder", "email")
    }

    @Test
    fun `an empty destination selection is absent, so every destination is allowed`() {
        assertThat(ManagedConfig.parseDestinations(arrayOf<String>())).isNull()
        assertThat(ManagedConfig.parseDestinations(emptyList<String>())).isNull()
        assertThat(parse(emptyMap()).allowedDestinations).isNull()
    }

    @Test
    fun `a blank destination value allows nothing rather than everything`() {
        // A blank string is not a multi-select with nothing ticked, so it must not widen the allowlist to every destination.
        assertThat(ManagedConfig.parseDestinations("  ")).isEmpty()
        assertThat(ManagedConfig.parseDestinations(listOf(" ", ""))).isEmpty()
    }

    @Test
    fun `a destination list of the wrong type allows nothing`() {
        // An allowlist that cannot be read must not widen what the organisation allowed.
        val parsed = ManagedConfig.parseDestinations(42)

        assertThat(parsed).isNotNull()
        assertThat(parsed).isEmpty()
    }

    @Test
    fun `an address is kept when it looks like one, and dropped otherwise`() {
        assertThat(ManagedConfig.parseAddress("it@example.org")).isEqualTo("it@example.org")
        assertThat(ManagedConfig.parseAddress("not an address")).isNull()
        assertThat(ManagedConfig.parseAddress("a@b@c.d")).isNull()
        assertThat(ManagedConfig.parseAddress("x@y")).isNull()
        assertThat(ManagedConfig.parseAddress(5)).isNull()
        assertThat(ManagedConfig.parseAddress(null)).isNull()
    }

    @Test
    fun `an audit export allowance alone counts as managed`() {
        // Allowing the export is a setting the organisation made, so the section shows even with no restriction.
        val config = ManagedConfig(allowAuditExport = true)

        assertThat(config.isAnySet).isTrue()
    }
}
