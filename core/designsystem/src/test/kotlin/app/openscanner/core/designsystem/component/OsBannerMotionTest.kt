// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** A banner under reduce motion arrives and leaves at once: no fade and no slide (FR-UX-001). */
class OsBannerMotionTest {
    @Test
    fun `a banner neither fades nor slides when motion is off`() {
        assertEquals(EnterTransition.None, osBannerEnter(animate = false))
        assertEquals(ExitTransition.None, osBannerExit(animate = false))
    }

    @Test
    fun `a banner fades and slides when motion is on`() {
        assertNotEquals(EnterTransition.None, osBannerEnter(animate = true))
        assertNotEquals(ExitTransition.None, osBannerExit(animate = true))
    }
}
