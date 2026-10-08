// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ShutterSoundPolicyTest {
    @Test
    fun the_user_choice_decides_where_nothing_is_required() {
        assertThat(ShutterSoundPolicy.shouldPlay(userWants = true, country = "DE", platformSaysMust = false)).isTrue()
        assertThat(ShutterSoundPolicy.shouldPlay(userWants = false, country = "DE", platformSaysMust = false)).isFalse()
    }

    @Test
    fun a_region_that_requires_the_sound_overrides_a_switch_that_is_off() {
        assertThat(ShutterSoundPolicy.shouldPlay(userWants = false, country = "JP", platformSaysMust = false)).isTrue()
        assertThat(ShutterSoundPolicy.shouldPlay(userWants = false, country = "kr", platformSaysMust = false)).isTrue()
    }

    @Test
    fun the_platform_can_require_it_anywhere() {
        assertThat(ShutterSoundPolicy.shouldPlay(userWants = false, country = null, platformSaysMust = true)).isTrue()
        assertThat(ShutterSoundPolicy.forced(country = null, platformSaysMust = false)).isFalse()
    }
}
