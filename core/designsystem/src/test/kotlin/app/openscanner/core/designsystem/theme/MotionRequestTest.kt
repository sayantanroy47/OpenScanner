// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Reduce motion is asked for by the app's own switch or by the system's "Remove animations" (an animator duration scale of zero),
 * and by neither otherwise. A scale of one or more is ordinary motion; the system's own slower or faster settings do not turn motion off.
 */
class MotionRequestTest {
    @Test
    fun the_app_switch_alone_asks_for_reduced_motion() {
        assertTrue(MotionTokens.reduceMotionRequested(appSetting = true, systemAnimatorScale = 1f))
    }

    @Test
    fun the_system_remove_animations_setting_asks_for_reduced_motion_without_the_app_switch() {
        assertTrue(MotionTokens.reduceMotionRequested(appSetting = false, systemAnimatorScale = 0f))
    }

    @Test
    fun neither_setting_leaves_motion_on() {
        assertFalse(MotionTokens.reduceMotionRequested(appSetting = false, systemAnimatorScale = 1f))
    }

    @Test
    fun a_slower_or_faster_system_scale_does_not_turn_motion_off() {
        assertFalse(MotionTokens.reduceMotionRequested(appSetting = false, systemAnimatorScale = 0.5f))
        assertFalse(MotionTokens.reduceMotionRequested(appSetting = false, systemAnimatorScale = 2f))
    }
}
