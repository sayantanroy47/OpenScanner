// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import org.junit.Test
import kotlin.test.assertEquals

/**
 * The glass tier the app draws: the device sets a ceiling, and the person's setting can only lower it. The tiers are
 * ordered best first, so a setting above the ceiling must come back as the ceiling itself.
 */
class GlassPolicyTest {
    private fun policy(
        apiLevel: Int,
        preference: GlassTierPreference = GlassTierPreference.AUTO,
        batterySaver: Boolean = false,
        reducedTransparency: Boolean = false,
        lowRam: Boolean = false,
    ) = GlassPolicy(
        apiLevel = apiLevel,
        batterySaver = batterySaver,
        reducedTransparency = reducedTransparency,
        lowRamDevice = lowRam,
        userPreference = preference,
    )

    @Test
    fun auto_on_a_modern_device_gets_the_full_tier() {
        assertEquals(GlassTier.FULL, policy(apiLevel = 34).resolve())
    }

    @Test
    fun auto_on_android_12_gets_the_reduced_tier() {
        assertEquals(GlassTier.REDUCED, policy(apiLevel = 31).resolve())
    }

    @Test
    fun below_android_12_the_ceiling_is_frosted_so_no_blur_is_drawn() {
        assertEquals(GlassTier.FROSTED, policy(apiLevel = 30).resolve())
    }

    @Test
    fun asking_for_full_on_a_device_capped_at_frosted_gives_frosted() {
        assertEquals(GlassTier.FROSTED, policy(apiLevel = 30, preference = GlassTierPreference.FULL).resolve())
    }

    @Test
    fun asking_for_full_on_android_12_gives_reduced_not_full() {
        assertEquals(GlassTier.REDUCED, policy(apiLevel = 31, preference = GlassTierPreference.FULL).resolve())
    }

    @Test
    fun a_setting_lower_than_the_ceiling_is_honoured() {
        assertEquals(GlassTier.FROSTED, policy(apiLevel = 34, preference = GlassTierPreference.FROSTED).resolve())
        assertEquals(GlassTier.REDUCED, policy(apiLevel = 34, preference = GlassTierPreference.REDUCED).resolve())
    }

    @Test
    fun a_full_request_is_honoured_on_a_modern_device() {
        assertEquals(GlassTier.FULL, policy(apiLevel = 34, preference = GlassTierPreference.FULL).resolve())
    }

    @Test
    fun battery_saver_caps_every_request_at_frosted() {
        assertEquals(GlassTier.FROSTED, policy(apiLevel = 34, batterySaver = true).resolve())
        assertEquals(
            GlassTier.FROSTED,
            policy(apiLevel = 34, preference = GlassTierPreference.FULL, batterySaver = true).resolve(),
        )
    }

    @Test
    fun reduced_transparency_and_low_ram_cap_the_tier_at_frosted() {
        assertEquals(GlassTier.FROSTED, policy(apiLevel = 34, reducedTransparency = true).resolve())
        assertEquals(GlassTier.FROSTED, policy(apiLevel = 34, lowRam = true).resolve())
    }
}
